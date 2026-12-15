#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio_mic;

use audio_mic::MicCapture;
use minab_core::catalog::StoreStatus;
use minab_core::{LiveEventDto, MinabEngine, ModelStore, TranscribeResult, engine_version};
use serde::Serialize;
use std::sync::{Arc, Mutex};
use tauri::ipc::{InvokeBody, Request};
use tauri::{AppHandle, Emitter, State};

struct LoadedModel {
    id: String,
    engine: Arc<MinabEngine>,
}

struct AppState {
    store: Mutex<ModelStore>,
    loaded: Mutex<Option<LoadedModel>>,
    mic: Mutex<Option<MicCapture>>,
}

#[derive(Clone, Serialize)]
struct DownloadProgressPayload {
    item: String,
    downloaded: u64,
    total: u64,
}

#[derive(Clone, Serialize)]
struct TranscribeProgressPayload {
    progress: f32,
}

#[derive(Clone, Serialize)]
struct LoadResult {
    model_id: String,
    languages: Vec<String>,
    engine_version: u32,
}

#[derive(Clone, Serialize)]
struct StopLiveResult {
    events: Vec<LiveEventDto>,
    lang: String,
}

#[tauri::command]
fn get_models_status(state: State<'_, AppState>) -> Result<StoreStatus, String> {
    let store = state.store.lock().map_err(|e| e.to_string())?;
    Ok(store.status())
}

#[tauri::command]
async fn download_model(
    app: AppHandle,
    state: State<'_, AppState>,
    model_id: String,
) -> Result<StoreStatus, String> {
    let models_dir = {
        let store = state.store.lock().map_err(|e| e.to_string())?;
        store.root().to_path_buf()
    };

    let status = tauri::async_runtime::spawn_blocking(move || {
        let store = ModelStore::open_in(models_dir)?;
        store.ensure_model_and_support(&model_id, |item, downloaded, total| {
            let _ = app.emit(
                "download-progress",
                DownloadProgressPayload {
                    item: item.to_string(),
                    downloaded,
                    total,
                },
            );
        })?;
        Ok::<StoreStatus, String>(store.status())
    })
    .await
    .map_err(|e| e.to_string())??;

    Ok(status)
}

#[tauri::command]
fn delete_model(state: State<'_, AppState>, model_id: String) -> Result<StoreStatus, String> {
    let store = state.store.lock().map_err(|e| e.to_string())?;
    store.delete_model(&model_id)?;
    Ok(store.status())
}

#[tauri::command]
fn import_local_model(
    state: State<'_, AppState>,
    request: Request<'_>,
) -> Result<String, String> {
    let file_name = request
        .headers()
        .get("x-filename")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("custom.tzf")
        .to_string();

    let raw = match request.body() {
        InvokeBody::Raw(bytes) => bytes.as_slice(),
        InvokeBody::Json(_) => return Err("Expected raw binary model payload".into()),
    };

    let store = state.store.lock().map_err(|e| e.to_string())?;
    store.import_bytes(&file_name, raw)
}

#[tauri::command]
async fn load_model(
    state: State<'_, AppState>,
    model_id: String,
) -> Result<LoadResult, String> {
    let (asr_path, vad_path, para_path) = {
        let store = state.store.lock().map_err(|e| e.to_string())?;
        let model = store
            .find_model(&model_id)
            .ok_or_else(|| format!("Unknown model id: {model_id}"))?
            .clone();
        let vad_file = store.catalog().support.vad.file.clone();
        let para_file = store.catalog().support.para.file.clone();
        if !store.is_installed(&model.file) {
            return Err(format!("Model '{}' is not downloaded yet.", model.file));
        }
        if !store.is_installed(&vad_file) {
            return Err("Silero VAD is not installed yet.".into());
        }
        let para = if store.is_installed(&para_file) {
            Some(store.model_path(&para_file))
        } else {
            None
        };
        (
            store.model_path(&model.file),
            store.model_path(&vad_file),
            para,
        )
    };

    let engine = tauri::async_runtime::spawn_blocking(move || {
        MinabEngine::load_from_files(&asr_path, &vad_path, para_path.as_deref(), 0)
    })
    .await
    .map_err(|e| e.to_string())??;

    let languages = engine.languages().to_vec();
    let mut loaded = state.loaded.lock().map_err(|e| e.to_string())?;
    *loaded = Some(LoadedModel {
        id: model_id.clone(),
        engine: Arc::new(engine),
    });

    Ok(LoadResult {
        model_id,
        languages,
        engine_version: engine_version(),
    })
}

#[tauri::command]
fn start_live(
    app: AppHandle,
    state: State<'_, AppState>,
    langs: Vec<String>,
    beam: Option<usize>,
) -> Result<(), String> {
    {
        let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
        if let Some(prev) = mic_guard.take() {
            let _ = prev.stop();
        }
    }

    let engine = {
        let loaded = state.loaded.lock().map_err(|e| e.to_string())?;
        loaded
            .as_ref()
            .map(|l| Arc::clone(&l.engine))
            .ok_or_else(|| "Load a speech model first.".to_string())?
    };

    let session = engine.start_live(langs, beam.unwrap_or(4), false);
    let mic = MicCapture::start(app, session)?;

    let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
    *mic_guard = Some(mic);
    Ok(())
}

#[tauri::command]
async fn stop_live(state: State<'_, AppState>) -> Result<StopLiveResult, String> {
    let mic = {
        let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
        mic_guard.take()
    };

    if let Some(capture) = mic {
        let (events, lang) = tauri::async_runtime::spawn_blocking(move || capture.stop())
            .await
            .map_err(|e| e.to_string())?;
        Ok(StopLiveResult { events, lang })
    } else {
        Ok(StopLiveResult {
            events: Vec::new(),
            lang: String::new(),
        })
    }
}

#[tauri::command]
async fn transcribe_pcm(
    app: AppHandle,
    state: State<'_, AppState>,
    request: Request<'_>,
) -> Result<TranscribeResult, String> {
    let langs_header = request
        .headers()
        .get("x-langs")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    let langs: Vec<String> = langs_header
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .collect();

    let beam: usize = request
        .headers()
        .get("x-beam")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.parse().ok())
        .unwrap_or(4);

    let raw_bytes = match request.body() {
        InvokeBody::Raw(bytes) => bytes.clone(),
        InvokeBody::Json(_) => return Err("Expected raw f32 PCM payload".into()),
    };

    if raw_bytes.len() < 4 {
        return Err("Audio buffer is empty.".into());
    }

    let engine = {
        let loaded = state.loaded.lock().map_err(|e| e.to_string())?;
        loaded
            .as_ref()
            .map(|l| Arc::clone(&l.engine))
            .ok_or_else(|| "Load a speech model first.".to_string())?
    };

    let result = tauri::async_runtime::spawn_blocking(move || {
        let pcm: Vec<f32> = raw_bytes
            .chunks_exact(4)
            .map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]]))
            .collect();
        engine.transcribe_pcm(&pcm, &langs, beam, |progress, _words| {
            let _ = app.emit(
                "transcribe-progress",
                TranscribeProgressPayload { progress },
            );
        })
    })
    .await
    .map_err(|e| e.to_string())?;

    Ok(result)
}

fn main() {
    let store = ModelStore::open_default().expect("Failed to initialize Minab model store");
    let state = AppState {
        store: Mutex::new(store),
        loaded: Mutex::new(None),
        mic: Mutex::new(None),
    };

    tauri::Builder::default()
        .manage(state)
        .invoke_handler(tauri::generate_handler![
            get_models_status,
            download_model,
            delete_model,
            import_local_model,
            load_model,
            start_live,
            stop_live,
            transcribe_pcm
        ])
        .run(tauri::generate_context!())
        .expect("error while running Minab Transcribe");
}
