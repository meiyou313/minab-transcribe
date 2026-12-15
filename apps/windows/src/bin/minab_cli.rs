use hound::SampleFormat;
use minab_core::{MinabEngine, ModelStore, resolve_app_data_root};
use std::env;
use std::fs;
use std::io::Write;
use std::net::TcpStream;
use std::path::PathBuf;
use std::process;

fn print_usage() {
    eprintln!(
        "Minab Transcribe CLI (offline, powered by tinyasr)\n\
         Usage:\n\
           minab-cli --wav <input.wav> [--model <id>] [--langs <fa,en>] [--beam <1|4>] [--srt <out.srt>] [--vtt <out.vtt>] [--download]\n\
           minab-cli --toggle-transcription\n\
           minab-cli --cancel\n"
    );
}

fn send_ipc_command(cmd: &str) -> Result<(), String> {
    let data_dir = resolve_app_data_root()?;
    let port_file = data_dir.join("ipc.port");
    let port_str = fs::read_to_string(&port_file)
        .map_err(|_| "Minab Transcribe desktop app is not running.".to_string())?;
    let port: u16 = port_str
        .trim()
        .parse()
        .map_err(|_| "Invalid IPC port file.".to_string())?;
    let mut stream = TcpStream::connect(format!("127.0.0.1:{port}"))
        .map_err(|e| format!("Failed to reach running Minab Transcribe instance: {e}"))?;
    writeln!(stream, "{cmd}").map_err(|e| e.to_string())?;
    stream.flush().map_err(|e| e.to_string())?;
    Ok(())
}

fn read_wav_16k(path: &PathBuf) -> Result<Vec<f32>, String> {
    let mut reader =
        hound::WavReader::open(path).map_err(|e| format!("Failed to open WAV {}: {e}", path.display()))?;
    let spec = reader.spec();
    let channels = spec.channels as usize;
    let mono: Vec<f32> = match (spec.sample_format, spec.bits_per_sample) {
        (SampleFormat::Float, 32) => {
            let all: Vec<f32> = reader
                .samples::<f32>()
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| format!("WAV decode error: {e}"))?;
            downmix(&all, channels)
        }
        (SampleFormat::Int, 16) => {
            let all: Vec<f32> = reader
                .samples::<i16>()
                .map(|r| r.map(|s| s as f32 / 32768.0))
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| format!("WAV decode error: {e}"))?;
            downmix(&all, channels)
        }
        (SampleFormat::Int, 24 | 32) => {
            let scale = (1_i64 << (spec.bits_per_sample - 1)) as f32;
            let all: Vec<f32> = reader
                .samples::<i32>()
                .map(|r| r.map(|s| s as f32 / scale))
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| format!("WAV decode error: {e}"))?;
            downmix(&all, channels)
        }
        other => return Err(format!("Unsupported WAV format: {other:?}")),
    };

    if spec.sample_rate == 16_000 {
        Ok(mono)
    } else {
        Ok(tinyasr::lid::resample(&mono, spec.sample_rate, 16_000))
    }
}

fn downmix(samples: &[f32], channels: usize) -> Vec<f32> {
    if channels <= 1 {
        return samples.to_vec();
    }
    let inv = 1.0 / channels as f32;
    samples
        .chunks_exact(channels)
        .map(|f| f.iter().sum::<f32>() * inv)
        .collect()
}

fn main() {
    let args: Vec<String> = env::args().collect();
    let mut wav_path: Option<PathBuf> = None;
    let mut model_id = String::from("fa");
    let mut langs_arg: Option<String> = None;
    let mut beam: usize = 4;
    let mut srt_out: Option<PathBuf> = None;
    let mut vtt_out: Option<PathBuf> = None;
    let mut auto_download = false;

    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "--wav" | "-w" => {
                i += 1;
                wav_path = args.get(i).map(PathBuf::from);
            }
            "--model" | "-m" => {
                i += 1;
                if let Some(v) = args.get(i) {
                    model_id = v.clone();
                }
            }
            "--langs" | "-l" => {
                i += 1;
                langs_arg = args.get(i).cloned();
            }
            "--beam" | "-b" => {
                i += 1;
                if let Some(v) = args.get(i) {
                    beam = v.parse().unwrap_or(4);
                }
            }
            "--srt" => {
                i += 1;
                srt_out = args.get(i).map(PathBuf::from);
            }
            "--vtt" => {
                i += 1;
                vtt_out = args.get(i).map(PathBuf::from);
            }
            "--download" | "-d" => auto_download = true,
            "--toggle-transcription" => {
                if let Err(e) = send_ipc_command("TOGGLE") {
                    eprintln!("{e}");
                    process::exit(1);
                }
                return;
            }
            "--cancel" => {
                if let Err(e) = send_ipc_command("CANCEL") {
                    eprintln!("{e}");
                    process::exit(1);
                }
                return;
            }
            "--help" | "-h" => {
                print_usage();
                return;
            }
            other => {
                if wav_path.is_none() && !other.starts_with('-') {
                    wav_path = Some(PathBuf::from(other));
                } else {
                    eprintln!("Unknown argument: {other}");
                    print_usage();
                    process::exit(1);
                }
            }
        }
        i += 1;
    }

    let Some(wav) = wav_path else {
        print_usage();
        process::exit(1);
    };

    let store = ModelStore::open_default().unwrap_or_else(|e| {
        eprintln!("Error: {e}");
        process::exit(1);
    });

    if auto_download {
        eprintln!("Ensuring model '{model_id}' is downloaded...");
        let cancel = std::sync::atomic::AtomicBool::new(false);
        if let Err(e) = store.ensure_model_and_support(&model_id, &cancel, |_, _, _| {}) {
            eprintln!("Download failed: {e}");
            process::exit(1);
        }
    }

    let model = store.find_model(&model_id).cloned().unwrap_or_else(|| {
        eprintln!("Unknown model id: {model_id}");
        process::exit(1);
    });

    let vad_file = store.catalog().support.vad.file.clone();
    let para_file = store.catalog().support.para.file.clone();
    if !store.is_installed(&model.file) || !store.is_installed(&vad_file) {
        eprintln!(
            "Model '{}' or Silero VAD not installed in {}. Run with --download first.",
            model.file,
            store.root().display()
        );
        process::exit(1);
    }

    let para_path = store
        .is_installed(&para_file)
        .then(|| store.model_path(&para_file));
    let engine = MinabEngine::load_from_files(
        &store.model_path(&model.file),
        &store.model_path(&vad_file),
        para_path.as_deref(),
        0,
    )
    .unwrap_or_else(|e| {
        eprintln!("Failed to load model: {e}");
        process::exit(1);
    });

    let pcm = read_wav_16k(&wav).unwrap_or_else(|e| {
        eprintln!("{e}");
        process::exit(1);
    });

    let langs: Vec<String> = langs_arg
        .unwrap_or_default()
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .collect();

    let res = engine.transcribe_pcm(&pcm, &langs, beam, None, |p, _| {
        eprint!("\rProgress: {:.0}%", p * 100.0);
    });
    eprintln!("\rDone in {:.2}s (audio {:.2}s, lang: {})", res.elapsed_sec, res.duration_sec, res.lang);
    println!("{}", res.text);

    if let Some(srt_path) = srt_out {
        if let Err(e) = fs::write(&srt_path, &res.srt) {
            eprintln!("Failed to write {}: {e}", srt_path.display());
        }
    }
    if let Some(vtt_path) = vtt_out {
        if let Err(e) = fs::write(&vtt_path, &res.vtt) {
            eprintln!("Failed to write {}: {e}", vtt_path.display());
        }
    }
}
