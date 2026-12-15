#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio_mic;
mod hotkey_paste;

use audio_mic::{AudioDeviceDto, MicCapture};
use minab_core::catalog::StoreStatus;
use minab_core::{
    AppSettings, BugLogger, HistoryItem, HistoryStore, LidGuess, LiveEventDto, MinabEngine,
    ModelStore, SettingsStore, TinyLidEngine, TranscribeResult, UpdateInfo, check_for_updates,
    engine_version, normalize_persian, resolve_app_data_root,
};
use serde::Serialize;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use tauri::ipc::{InvokeBody, Request};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, State};

const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

struct LoadedModel {
    id: String,
    engine: Arc<MinabEngine>,
}

struct AppState {
    data_dir: PathBuf,
    store: Mutex<ModelStore>,
    loaded: Mutex<Option<LoadedModel>>,
    lid: Mutex<Option<Arc<TinyLidEngine>>>,
    mic: Mutex<Option<MicCapture>>,
    logger: Arc<BugLogger>,
    download_cancel: Arc<AtomicBool>,
    transcribe_cancel: Arc<AtomicBool>,
    hotkey_enabled: Arc<AtomicBool>,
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
    state.download_cancel.store(false, Ordering::Relaxed);
    let cancel = Arc::clone(&state.download_cancel);
    let logger = Arc::clone(&state.logger);
    let models_dir = {
        let store = state.store.lock().map_err(|e| e.to_string())?;
        store.root().to_path_buf()
    };

    logger.log("INFO", "models", &format!("Downloading model '{model_id}'"));
    let status = tauri::async_runtime::spawn_blocking(move || {
        let store = ModelStore::open_in(models_dir)?;
        if model_id == store.catalog().support.lid.id {
            store.ensure_lid(&cancel, |item, downloaded, total| {
                let _ = app.emit(
                    "download-progress",
                    DownloadProgressPayload {
                        item: item.to_string(),
                        downloaded,
                        total,
                    },
                );
            })?;
        } else {
            store.ensure_model_and_support(&model_id, &cancel, |item, downloaded, total| {
                let _ = app.emit(
                    "download-progress",
                    DownloadProgressPayload {
                        item: item.to_string(),
                        downloaded,
                        total,
                    },
                );
            })?;
        }
        Ok::<StoreStatus, String>(store.status())
    })
    .await
    .map_err(|e| e.to_string())?
    .map_err(|e| {
        logger.log("ERROR", "models", &e);
        e
    })?;

    Ok(status)
}

#[tauri::command]
fn cancel_download(state: State<'_, AppState>) {
    state.download_cancel.store(true, Ordering::Relaxed);
}

#[tauri::command]
fn delete_model(state: State<'_, AppState>, model_id: String) -> Result<StoreStatus, String> {
    let store = state.store.lock().map_err(|e| e.to_string())?;
    store.delete_model(&model_id)?;
    state
        .logger
        .log("INFO", "models", &format!("Deleted model '{model_id}'"));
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
    let saved = store.import_bytes(&file_name, raw)?;
    state
        .logger
        .log("INFO", "models", &format!("Imported local model '{saved}'"));
    Ok(saved)
}

#[tauri::command]
async fn load_model(state: State<'_, AppState>, model_id: String) -> Result<LoadResult, String> {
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

    let logger = Arc::clone(&state.logger);
    let engine = tauri::async_runtime::spawn_blocking(move || {
        MinabEngine::load_from_files(&asr_path, &vad_path, para_path.as_deref(), 0)
    })
    .await
    .map_err(|e| e.to_string())?
    .map_err(|e| {
        logger.log("ERROR", "engine", &e);
        e
    })?;

    let languages = engine.languages().to_vec();
    let mut loaded = state.loaded.lock().map_err(|e| e.to_string())?;
    *loaded = Some(LoadedModel {
        id: model_id.clone(),
        engine: Arc::new(engine),
    });
    logger.log("INFO", "engine", &format!("Loaded model '{model_id}'"));

    Ok(LoadResult {
        model_id,
        languages,
        engine_version: engine_version(),
    })
}

#[tauri::command]
async fn identify_language(
    state: State<'_, AppState>,
    request: Request<'_>,
) -> Result<Vec<LidGuess>, String> {
    let raw_bytes = match request.body() {
        InvokeBody::Raw(bytes) => bytes.clone(),
        InvokeBody::Json(_) => return Err("Expected raw PCM payload".into()),
    };
    if raw_bytes.len() < 4 {
        return Err("Audio buffer empty".into());
    }

    let existing_lid = {
        let g = state.lid.lock().map_err(|e| e.to_string())?;
        g.clone()
    };

    let lid_engine = if let Some(e) = existing_lid {
        e
    } else {
        let (lid_path, vad_path) = {
            let store = state.store.lock().map_err(|e| e.to_string())?;
            let lid_f = store.catalog().support.lid.file.clone();
            let vad_f = store.catalog().support.vad.file.clone();
            if !store.is_installed(&lid_f) {
                return Err("TinyLID model is not installed. Download it from Models tab.".into());
            }
            (store.model_path(&lid_f), store.model_path(&vad_f))
        };
        let loaded = tauri::async_runtime::spawn_blocking(move || {
            TinyLidEngine::load_from_files(&lid_path, Some(&vad_path))
        })
        .await
        .map_err(|e| e.to_string())??;
        let arc = Arc::new(loaded);
        let mut g = state.lid.lock().map_err(|e| e.to_string())?;
        *g = Some(Arc::clone(&arc));
        arc
    };

    let guesses = tauri::async_runtime::spawn_blocking(move || {
        let pcm: Vec<f32> = raw_bytes
            .chunks_exact(4)
            .map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]]))
            .collect();
        lid_engine.identify_top(&pcm, 3)
    })
    .await
    .map_err(|e| e.to_string())?;

    Ok(guesses)
}

#[tauri::command]
fn list_audio_devices() -> Vec<AudioDeviceDto> {
    audio_mic::list_audio_devices()
}

#[tauri::command]
fn start_live(
    app: AppHandle,
    state: State<'_, AppState>,
    langs: Vec<String>,
    beam: Option<usize>,
    source_mode: Option<String>,
    device_name: Option<String>,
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

    let mode = source_mode.unwrap_or_else(|| "mic".to_string());
    let session = engine.start_live(langs, beam.unwrap_or(1), false);
    let mic = MicCapture::start(app, session, &mode, device_name.as_deref())?;

    let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
    *mic_guard = Some(mic);
    state
        .logger
        .log("INFO", "live", &format!("Started capture mode='{mode}'"));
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
fn paste_at_cursor(text: String) -> Result<(), String> {
    hotkey_paste::paste_text_at_cursor(&text)
}

#[tauri::command]
async fn transcribe_pcm(
    app: AppHandle,
    state: State<'_, AppState>,
    request: Request<'_>,
) -> Result<TranscribeResult, String> {
    state.transcribe_cancel.store(false, Ordering::Relaxed);
    let cancel = Arc::clone(&state.transcribe_cancel);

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

    let logger = Arc::clone(&state.logger);
    let result = tauri::async_runtime::spawn_blocking(move || {
        let pcm: Vec<f32> = raw_bytes
            .chunks_exact(4)
            .map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]]))
            .collect();
        engine.transcribe_pcm(&pcm, &langs, beam, Some(&cancel), |progress, _words| {
            let _ = app.emit(
                "transcribe-progress",
                TranscribeProgressPayload { progress },
            );
        })
    })
    .await
    .map_err(|e| e.to_string())?;

    logger.log(
        "INFO",
        "file",
        &format!(
            "Transcribed {:.1}s in {:.2}s (beam={}, cancelled={})",
            result.duration_sec, result.elapsed_sec, beam, result.cancelled
        ),
    );
    Ok(result)
}

#[tauri::command]
fn cancel_transcribe(state: State<'_, AppState>) {
    state.transcribe_cancel.store(true, Ordering::Relaxed);
}

#[tauri::command]
fn normalize_persian_text(text: String) -> String {
    normalize_persian(&text)
}

#[tauri::command]
fn get_history(state: State<'_, AppState>) -> Result<Vec<HistoryItem>, String> {
    Ok(HistoryStore::open_in(&state.data_dir)?.list())
}

#[tauri::command]
fn add_history(state: State<'_, AppState>, item: HistoryItem) -> Result<Vec<HistoryItem>, String> {
    HistoryStore::open_in(&state.data_dir)?.add(item)
}

#[tauri::command]
fn delete_history_item(state: State<'_, AppState>, id: String) -> Result<Vec<HistoryItem>, String> {
    HistoryStore::open_in(&state.data_dir)?.delete(&id)
}

#[tauri::command]
fn clear_history(state: State<'_, AppState>) -> Result<(), String> {
    HistoryStore::open_in(&state.data_dir)?.clear()
}

#[tauri::command]
fn get_settings(state: State<'_, AppState>) -> Result<AppSettings, String> {
    Ok(SettingsStore::open_in(&state.data_dir)?.load())
}

#[tauri::command]
fn save_settings(state: State<'_, AppState>, settings: AppSettings) -> Result<(), String> {
    state
        .hotkey_enabled
        .store(settings.global_hotkey_enabled, Ordering::Relaxed);
    SettingsStore::open_in(&state.data_dir)?.save(&settings)
}

#[tauri::command]
fn get_bugs_log(state: State<'_, AppState>) -> String {
    state.logger.read_all()
}

#[tauri::command]
fn clear_bugs_log(state: State<'_, AppState>) -> Result<(), String> {
    state.logger.clear()
}

#[tauri::command]
fn log_client_event(state: State<'_, AppState>, level: String, component: String, message: String) {
    state.logger.log(&level, &component, &message);
}

#[tauri::command]
async fn check_updates() -> Result<UpdateInfo, String> {
    tauri::async_runtime::spawn_blocking(|| check_for_updates(APP_VERSION))
        .await
        .map_err(|e| e.to_string())?
}

fn main() {
    let store = ModelStore::open_default().expect("Failed to initialize Minab model store");
    let data_dir = resolve_app_data_root().expect("Failed to initialize Minab data directory");
    let logger = Arc::new(BugLogger::open_in(&data_dir).expect("Failed to initialize logger"));
    let settings = SettingsStore::open_in(&data_dir)
        .map(|s| s.load())
        .unwrap_or_default();
    let hotkey_enabled = Arc::new(AtomicBool::new(settings.global_hotkey_enabled));

    let state = AppState {
        data_dir,
        store: Mutex::new(store),
        loaded: Mutex::new(None),
        lid: Mutex::new(None),
        mic: Mutex::new(None),
        logger,
        download_cancel: Arc::new(AtomicBool::new(false)),
        transcribe_cancel: Arc::new(AtomicBool::new(false)),
        hotkey_enabled: Arc::clone(&hotkey_enabled),
    };

    tauri::Builder::default()
        .manage(state)
        .setup(move |app| {
            let show_item = MenuItem::with_id(app, "show", "Show Minab Transcribe", true, None::<&str>)?;
            let hotkey_item = MenuItem::with_id(app, "dictate", "Toggle Dictation (Ctrl+Shift+Space)", true, None::<&str>)?;
            let quit_item = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show_item, &hotkey_item, &quit_item])?;

            if let Some(icon) = app.default_window_icon().cloned() {
                let _tray = TrayIconBuilder::new()
                    .icon(icon)
                    .menu(&menu)
                    .on_menu_event(|app, event| match event.id.as_ref() {
                        "show" => {
                            if let Some(w) = app.get_webview_window("main") {
                                let _ = w.show();
                                let _ = w.set_focus();
                            }
                        }
                        "dictate" => {
                            let _ = app.emit("global-hotkey-triggered", ());
                        }
                        "quit" => {
                            app.exit(0);
                        }
                        _ => {}
                    })
                    .on_tray_icon_event(|tray, event| {
                        if let TrayIconEvent::Click {
                            button: MouseButton::Left,
                            ..
                        } = event
                        {
                            if let Some(w) = tray.app_handle().get_webview_window("main") {
                                let _ = w.show();
                                let _ = w.set_focus();
                            }
                        }
                    })
                    .build(app)?;
            }

            hotkey_paste::start_global_hotkey_listener(app.handle().clone(), hotkey_enabled);
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_models_status,
            download_model,
            cancel_download,
            delete_model,
            import_local_model,
            load_model,
            identify_language,
            list_audio_devices,
            start_live,
            stop_live,
            paste_at_cursor,
            transcribe_pcm,
            cancel_transcribe,
            normalize_persian_text,
            get_history,
            add_history,
            delete_history_item,
            clear_history,
            get_settings,
            save_settings,
            get_bugs_log,
            clear_bugs_log,
            log_client_event,
            check_updates
        ])
        .run(tauri::generate_context!())
        .expect("error while running Minab Transcribe");
}
