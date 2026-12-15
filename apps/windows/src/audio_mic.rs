use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{Sample, SampleFormat};
use minab_core::{LiveEventDto, LiveSession};
use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::thread::JoinHandle;
use tauri::{AppHandle, Emitter};

#[derive(Clone, Serialize)]
pub struct AudioDeviceDto {
    pub id: String,
    pub name: String,
    pub kind: String,
}

pub fn list_audio_devices() -> Vec<AudioDeviceDto> {
    let mut out = Vec::new();
    let host = cpal::default_host();
    if let Ok(devices) = host.input_devices() {
        for dev in devices {
            if let Ok(name) = dev.name() {
                out.push(AudioDeviceDto {
                    id: format!("mic:{name}"),
                    name,
                    kind: "mic".to_string(),
                });
            }
        }
    }
    if host.default_output_device().is_some() {
        out.push(AudioDeviceDto {
            id: "system:default".to_string(),
            name: "System Audio (WASAPI Loopback)".to_string(),
            kind: "system".to_string(),
        });
    }
    out
}

pub struct MicCapture {
    stop_flag: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
    session: Arc<Mutex<Option<LiveSession>>>,
}

impl MicCapture {
    pub fn start(
        app: AppHandle,
        session: LiveSession,
        source_mode: &str,
        device_name: Option<&str>,
    ) -> Result<Self, String> {
        let host = cpal::default_host();

        let (device, supported) = if source_mode == "system" {
            let out_dev = host
                .default_output_device()
                .ok_or_else(|| "No default audio output device for system loopback".to_string())?;
            let cfg = out_dev
                .default_output_config()
                .map_err(|e| format!("Failed to read output audio config: {e}"))?;
            (out_dev, cfg)
        } else {
            let dev = if let Some(wanted) = device_name.filter(|s| !s.is_empty()) {
                host.input_devices()
                    .ok()
                    .and_then(|mut list| list.find(|d| d.name().ok().as_deref() == Some(wanted)))
                    .or_else(|| host.default_input_device())
            } else {
                host.default_input_device()
            }
            .ok_or_else(|| "No microphone device found".to_string())?;

            let cfg = dev
                .default_input_config()
                .map_err(|e| format!("Failed to read mic config: {e}"))?;
            (dev, cfg)
        };

        let sample_rate = supported.sample_rate().0;
        let channels = supported.channels() as usize;
        let sample_format = supported.sample_format();
        let config: cpal::StreamConfig = supported.into();

        let (audio_tx, audio_rx) = mpsc::channel::<Vec<f32>>();
        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_capture = Arc::clone(&stop_flag);
        let session_holder = Arc::new(Mutex::new(Some(session)));
        let session_for_worker = Arc::clone(&session_holder);

        let worker = std::thread::spawn(move || {
            let err_fn = |err| eprintln!("Audio stream error: {err}");
            let stream_res = match sample_format {
                SampleFormat::F32 => device.build_input_stream(
                    &config,
                    move |data: &[f32], _| {
                        let _ = audio_tx.send(to_mono_f32(data, channels));
                    },
                    err_fn,
                    None,
                ),
                SampleFormat::I16 => device.build_input_stream(
                    &config,
                    move |data: &[i16], _| {
                        let floats: Vec<f32> = data.iter().map(|s| s.to_sample::<f32>()).collect();
                        let _ = audio_tx.send(to_mono_f32(&floats, channels));
                    },
                    err_fn,
                    None,
                ),
                SampleFormat::U16 => device.build_input_stream(
                    &config,
                    move |data: &[u16], _| {
                        let floats: Vec<f32> = data.iter().map(|s| s.to_sample::<f32>()).collect();
                        let _ = audio_tx.send(to_mono_f32(&floats, channels));
                    },
                    err_fn,
                    None,
                ),
                other => {
                    let _ = app.emit(
                        "live-error",
                        format!("Unsupported sample format: {other:?}"),
                    );
                    return;
                }
            };

            let stream = match stream_res {
                Ok(s) => s,
                Err(e) => {
                    let _ = app.emit("live-error", format!("Failed to open audio stream: {e}"));
                    return;
                }
            };

            if let Err(e) = stream.play() {
                let _ = app.emit("live-error", format!("Failed to start audio capture: {e}"));
                return;
            }

            let mut buf_16k: Vec<f32> = Vec::with_capacity(4096);
            let chunk_size = 2560; // 160 ms at 16 kHz

            while !stop_capture.load(Ordering::Relaxed) {
                match audio_rx.recv_timeout(std::time::Duration::from_millis(80)) {
                    Ok(mono) => {
                        let resampled = if sample_rate == 16_000 {
                            mono
                        } else {
                            tinyasr::lid::resample(&mono, sample_rate, 16_000)
                        };
                        let rms = compute_rms(&resampled);
                        let _ = app.emit("audio-level", (rms * 5.0).clamp(0.0, 1.0));

                        buf_16k.extend_from_slice(&resampled);

                        while buf_16k.len() >= chunk_size {
                            let chunk: Vec<f32> = buf_16k.drain(..chunk_size).collect();
                            let events = {
                                let guard = session_for_worker.lock().unwrap();
                                guard.as_ref().map(|s| s.push(chunk)).unwrap_or_default()
                            };
                            emit_events(&app, events);
                        }
                    }
                    Err(mpsc::RecvTimeoutError::Timeout) => continue,
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                }
            }

            drop(stream);
            let _ = app.emit("audio-level", 0.0f32);

            if !buf_16k.is_empty() {
                let remaining = std::mem::take(&mut buf_16k);
                let events = {
                    let guard = session_for_worker.lock().unwrap();
                    guard.as_ref().map(|s| s.push(remaining)).unwrap_or_default()
                };
                emit_events(&app, events);
            }
        });

        Ok(Self {
            stop_flag,
            worker: Some(worker),
            session: session_holder,
        })
    }

    pub fn stop(mut self) -> (Vec<LiveEventDto>, String) {
        self.stop_flag.store(true, Ordering::Relaxed);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
        let mut guard = self.session.lock().unwrap();
        if let Some(mut sess) = guard.take() {
            sess.finish()
        } else {
            (Vec::new(), String::new())
        }
    }
}

fn compute_rms(samples: &[f32]) -> f32 {
    if samples.is_empty() {
        return 0.0;
    }
    let sum: f32 = samples.iter().map(|s| s * s).sum();
    (sum / samples.len() as f32).sqrt()
}

fn to_mono_f32(samples: &[f32], channels: usize) -> Vec<f32> {
    if channels <= 1 {
        return samples.to_vec();
    }
    let inv = 1.0 / channels as f32;
    samples
        .chunks_exact(channels)
        .map(|frame| frame.iter().sum::<f32>() * inv)
        .collect()
}

fn emit_events(app: &AppHandle, events: Vec<LiveEventDto>) {
    if !events.is_empty() {
        let _ = app.emit("live-events", events);
    }
}
