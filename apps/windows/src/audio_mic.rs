use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{Sample, SampleFormat};
use minab_core::{LiveEventDto, LiveSession};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::thread::JoinHandle;
use tauri::{AppHandle, Emitter};

pub struct MicCapture {
    stop_flag: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
    session: Arc<Mutex<Option<LiveSession>>>,
}

impl MicCapture {
    pub fn start(app: AppHandle, mut session: LiveSession) -> Result<Self, String> {
        let host = cpal::default_host();
        let device = host
            .default_input_device()
            .ok_or_else(|| "No default microphone device found".to_string())?;
        let supported = device
            .default_input_config()
            .map_err(|e| format!("Failed to read mic config: {e}"))?;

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
            let err_fn = |err| eprintln!("Mic stream error: {err}");
            let stream_res = match sample_format {
                SampleFormat::F32 => device.build_input_stream(
                    &config,
                    move |data: &[f32], _| {
                        let mono = to_mono_f32(data, channels);
                        let _ = audio_tx.send(mono);
                    },
                    err_fn,
                    None,
                ),
                SampleFormat::I16 => device.build_input_stream(
                    &config,
                    move |data: &[i16], _| {
                        let floats: Vec<f32> = data.iter().map(|s| s.to_sample::<f32>()).collect();
                        let mono = to_mono_f32(&floats, channels);
                        let _ = audio_tx.send(mono);
                    },
                    err_fn,
                    None,
                ),
                SampleFormat::U16 => device.build_input_stream(
                    &config,
                    move |data: &[u16], _| {
                        let floats: Vec<f32> = data.iter().map(|s| s.to_sample::<f32>()).collect();
                        let mono = to_mono_f32(&floats, channels);
                        let _ = audio_tx.send(mono);
                    },
                    err_fn,
                    None,
                ),
                other => {
                    let _ = app.emit(
                        "live-error",
                        format!("Unsupported mic sample format: {other:?}"),
                    );
                    return;
                }
            };

            let stream = match stream_res {
                Ok(s) => s,
                Err(e) => {
                    let _ = app.emit("live-error", format!("Failed to open mic stream: {e}"));
                    return;
                }
            };

            if let Err(e) = stream.play() {
                let _ = app.emit("live-error", format!("Failed to start mic capture: {e}"));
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
