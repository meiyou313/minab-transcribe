#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio_mic;
mod hotkey_paste;

use audio_mic::{AudioDeviceDto, MicCapture};
use hotkey_paste::{HotkeyConfig, SystemAudioMuter};
use minab_core::catalog::StoreStatus;
use minab_core::{
    AppSettings, BugLogger, HistoryItem, HistoryStore, LidGuess, LiveEventDto, MinabEngine,
    ModelStore, SettingsStore, TinyLidEngine, TranscribeResult, UpdateInfo, check_for_updates,
    engine_version, post_process_text, resolve_app_data_root, run_llm_post_process,
};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tauri::ipc::{InvokeBody, Request};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder, WindowEvent};

const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

struct LoadedModel {
    id: String,
    engine: Arc<MinabEngine>,
}

struct AppState {
    data_dir: PathBuf,
    store: Mutex<ModelStore>,
    loaded: Arc<Mutex<Option<LoadedModel>>>,
    lid: Arc<Mutex<Option<Arc<TinyLidEngine>>>>,
    mic: Arc<Mutex<Option<MicCapture>>>,
    muter: Mutex<Option<SystemAudioMuter>>,
    logger: Arc<BugLogger>,
    download_cancel: Arc<AtomicBool>,
    transcribe_cancel: Arc<AtomicBool>,
    dictation_active: Arc<AtomicBool>,
    close_to_tray: Arc<AtomicBool>,
    quitting: Arc<AtomicBool>,
    no_tray: bool,
    unload_timeout_min: Arc<AtomicU32>,
    last_activity: Arc<Mutex<Instant>>,
}

impl AppState {
    fn touch_activity(&self) {
        if let Ok(mut g) = self.last_activity.lock() {
            *g = Instant::now();
        }
    }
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

#[derive(Clone, Serialize, Deserialize)]
struct OverlayPayload {
    style: String,
    position: String,
    status: String,
    text: String,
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
    if let Ok(mut loaded) = state.loaded.lock()
        && loaded.as_ref().is_some_and(|l| l.id == model_id)
    {
        *loaded = None;
    }
    let store = state.store.lock().map_err(|e| e.to_string())?;
    store.delete_model(&model_id)?;
    state
        .logger
        .log("INFO", "models", &format!("Deleted model '{model_id}'"));
    Ok(store.status())
}

#[tauri::command]
fn unload_model(state: State<'_, AppState>) -> Result<(), String> {
    {
        let mut loaded = state.loaded.lock().map_err(|e| e.to_string())?;
        *loaded = None;
    }
    {
        let mut lid = state.lid.lock().map_err(|e| e.to_string())?;
        *lid = None;
    }
    state.logger.log("INFO", "engine", "Unloaded model from RAM");
    Ok(())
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
    state.touch_activity();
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
    state.touch_activity();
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
    state.touch_activity();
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
    state.touch_activity();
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

    let settings = SettingsStore::open_in(&state.data_dir)
        .map(|s| s.load())
        .unwrap_or_default();
    let mode = source_mode.unwrap_or_else(|| "mic".to_string());

    if settings.mute_while_recording && mode == "mic" {
        if let Ok(mut muter_guard) = state.muter.lock() {
            if muter_guard.is_none() {
                *muter_guard = Some(SystemAudioMuter::engage());
            }
        }
    }

    let session = engine.start_live(langs, beam.unwrap_or(1), false);
    let mic = match MicCapture::start(app, session, &mode, device_name.as_deref()) {
        Ok(m) => m,
        Err(e) => {
            if let Ok(mut muter_guard) = state.muter.lock()
                && let Some(mut m) = muter_guard.take()
            {
                m.restore();
            }
            return Err(e);
        }
    };

    let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
    *mic_guard = Some(mic);
    state.touch_activity();
    state
        .logger
        .log("INFO", "live", &format!("Started capture mode='{mode}'"));
    Ok(())
}

#[tauri::command]
async fn stop_live(state: State<'_, AppState>) -> Result<StopLiveResult, String> {
    state.touch_activity();
    state.dictation_active.store(false, Ordering::SeqCst);

    if let Ok(mut muter_guard) = state.muter.lock()
        && let Some(mut m) = muter_guard.take()
    {
        m.restore();
    }

    let mic = {
        let mut mic_guard = state.mic.lock().map_err(|e| e.to_string())?;
        mic_guard.take()
    };

    if let Some(capture) = mic {
        let (events, lang) = tauri::async_runtime::spawn_blocking(move || capture.stop())
            .await
            .map_err(|e| e.to_string())?;
        state.touch_activity();
        Ok(StopLiveResult { events, lang })
    } else {
        Ok(StopLiveResult {
            events: Vec::new(),
            lang: String::new(),
        })
    }
}

#[tauri::command]
fn set_dictation_active(state: State<'_, AppState>, active: bool) {
    state.dictation_active.store(active, Ordering::SeqCst);
    hotkey_paste::set_dictation_active_flag(active);
}

#[tauri::command]
fn paste_at_cursor(state: State<'_, AppState>, text: String) -> Result<(), String> {
    let settings = SettingsStore::open_in(&state.data_dir)
        .map(|s| s.load())
        .unwrap_or_default();
    hotkey_paste::paste_text_configured(
        &text,
        &settings.paste_method,
        settings.append_trailing_space,
        settings.auto_submit,
        settings.clipboard_restore,
    )
}

#[tauri::command]
fn show_overlay(app: AppHandle, payload: OverlayPayload) {
    if payload.style == "none" {
        hide_overlay(app);
        return;
    }
    let _ = app.emit_to("overlay", "overlay-state", &payload);
    if let Some(overlay) = app.get_webview_window("overlay") {
        let _ = overlay.set_ignore_cursor_events(true);
        if let Ok(hwnd) = overlay.hwnd() {
            let sf = overlay.scale_factor().unwrap_or(1.0);
            let pw = (360.0 * sf).round() as i32;
            let ph = (58.0 * sf).round() as i32;
            hotkey_paste::position_and_show_overlay(hwnd.0, &payload.position, pw, ph);
        }
    }
}

#[tauri::command]
fn update_overlay(app: AppHandle, payload: OverlayPayload) {
    let _ = app.emit_to("overlay", "overlay-state", &payload);
}

#[tauri::command]
fn hide_overlay(app: AppHandle) {
    if let Some(overlay) = app.get_webview_window("overlay") {
        let _ = overlay.hide();
    }
}

#[tauri::command]
async fn transcribe_pcm(
    app: AppHandle,
    state: State<'_, AppState>,
    request: Request<'_>,
) -> Result<TranscribeResult, String> {
    state.touch_activity();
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

    state.touch_activity();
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
async fn post_process_transcript(
    state: State<'_, AppState>,
    text: String,
    allow_llm: Option<bool>,
) -> Result<String, String> {
    let settings = SettingsStore::open_in(&state.data_dir)?.load();
    let base = post_process_text(&text, &settings);
    let use_llm = allow_llm.unwrap_or(true) && settings.llm_enabled && !base.trim().is_empty();
    if !use_llm {
        return Ok(base);
    }

    let logger = Arc::clone(&state.logger);
    let fallback = base.clone();
    let res = tauri::async_runtime::spawn_blocking(move || run_llm_post_process(&settings, &base))
        .await
        .map_err(|e| e.to_string())?;

    match res {
        Ok(cleaned) => Ok(cleaned),
        Err(err) => {
            logger.log("WARN", "llm", &format!("LLM fallback to local text: {err}"));
            Ok(fallback)
        }
    }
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
    let cfg = HotkeyConfig::from_settings(
        settings.global_hotkey_enabled,
        &settings.shortcut,
        &settings.shortcut_mode,
    );
    hotkey_paste::update_hotkey_config(cfg);
    state
        .close_to_tray
        .store(settings.close_to_tray, Ordering::Relaxed);
    state
        .unload_timeout_min
        .store(settings.unload_timeout_min, Ordering::Relaxed);

    if let Err(e) = hotkey_paste::set_windows_autostart(settings.autostart) {
        state
            .logger
            .log("WARN", "autostart", &format!("Registry update failed: {e}"));
    }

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

fn try_send_ipc(data_dir: &PathBuf, cmd: &str) -> bool {
    let port_file = data_dir.join("ipc.port");
    let Ok(port_str) = fs::read_to_string(&port_file) else {
        return false;
    };
    let Ok(port) = port_str.trim().parse::<u16>() else {
        return false;
    };
    let addr = format!("127.0.0.1:{port}");
    if let Ok(mut stream) = TcpStream::connect(addr) {
        let _ = writeln!(stream, "{cmd}");
        let _ = stream.flush();
        return true;
    }
    false
}

fn start_ipc_server(app: AppHandle, data_dir: PathBuf) {
    let port_file = data_dir.join("ipc.port");
    let Ok(listener) = TcpListener::bind("127.0.0.1:0") else {
        return;
    };
    if let Ok(addr) = listener.local_addr() {
        let _ = fs::write(&port_file, addr.port().to_string());
    }
    thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let mut reader = BufReader::new(stream);
            let mut line = String::new();
            if reader.read_line(&mut line).is_ok() {
                match line.trim() {
                    "TOGGLE" => {
                        let _ = app.emit("dictation-toggle", ());
                    }
                    "CANCEL" => {
                        let _ = app.emit("dictation-cancel", ());
                    }
                    "SHOW" => {
                        if let Some(w) = app.get_webview_window("main") {
                            let _ = w.show();
                            let _ = w.set_focus();
                        }
                    }
                    _ => {}
                }
            }
        }
    });
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let flag_start_hidden = args.iter().any(|a| a == "--start-hidden");
    let flag_no_tray = args.iter().any(|a| a == "--no-tray");
    let flag_toggle = args.iter().any(|a| a == "--toggle-transcription");
    let flag_cancel = args.iter().any(|a| a == "--cancel");

    let data_dir = resolve_app_data_root().expect("Failed to initialize Minab data directory");

    if flag_toggle {
        if try_send_ipc(&data_dir, "TOGGLE") {
            return;
        }
    }
    if flag_cancel {
        let _ = try_send_ipc(&data_dir, "CANCEL");
        return;
    }
    if try_send_ipc(&data_dir, "SHOW") {
        return;
    }

    let store = ModelStore::open_default().expect("Failed to initialize Minab model store");
    let logger = Arc::new(BugLogger::open_in(&data_dir).expect("Failed to initialize logger"));
    let settings = SettingsStore::open_in(&data_dir)
        .map(|s| s.load())
        .unwrap_or_default();

    let initial_hotkey = HotkeyConfig::from_settings(
        settings.global_hotkey_enabled,
        &settings.shortcut,
        &settings.shortcut_mode,
    );
    let dictation_active = Arc::new(AtomicBool::new(false));
    let close_to_tray = Arc::new(AtomicBool::new(settings.close_to_tray));
    let quitting = Arc::new(AtomicBool::new(false));
    let unload_timeout_min = Arc::new(AtomicU32::new(settings.unload_timeout_min));
    let last_activity = Arc::new(Mutex::new(Instant::now()));

    let loaded_arc: Arc<Mutex<Option<LoadedModel>>> = Arc::new(Mutex::new(None));
    let lid_arc: Arc<Mutex<Option<Arc<TinyLidEngine>>>> = Arc::new(Mutex::new(None));
    let mic_arc: Arc<Mutex<Option<MicCapture>>> = Arc::new(Mutex::new(None));

    let state = AppState {
        data_dir: data_dir.clone(),
        store: Mutex::new(store),
        loaded: Arc::clone(&loaded_arc),
        lid: Arc::clone(&lid_arc),
        mic: Arc::clone(&mic_arc),
        muter: Mutex::new(None),
        logger: Arc::clone(&logger),
        download_cancel: Arc::new(AtomicBool::new(false)),
        transcribe_cancel: Arc::new(AtomicBool::new(false)),
        dictation_active: Arc::clone(&dictation_active),
        close_to_tray: Arc::clone(&close_to_tray),
        quitting: Arc::clone(&quitting),
        no_tray: flag_no_tray,
        unload_timeout_min: Arc::clone(&unload_timeout_min),
        last_activity: Arc::clone(&last_activity),
    };

    let hide_on_boot = (flag_start_hidden || settings.start_hidden) && !flag_no_tray;

    tauri::Builder::default()
        .manage(state)
        .setup(move |app| {
            start_ipc_server(app.handle().clone(), data_dir.clone());

            let _overlay = WebviewWindowBuilder::new(
                app,
                "overlay",
                WebviewUrl::App("overlay.html".into()),
            )
            .title("Minab Overlay")
            .inner_size(360.0, 58.0)
            .decorations(false)
            .transparent(true)
            .always_on_top(true)
            .skip_taskbar(true)
            .resizable(false)
            .visible(false)
            .focused(false)
            .shadow(false)
            .build()?;

            if hide_on_boot && let Some(main_win) = app.get_webview_window("main") {
                let _ = main_win.hide();
            }

            if !flag_no_tray && let Some(icon) = app.default_window_icon().cloned() {
                let show_item =
                    MenuItem::with_id(app, "show", "Show Minab Transcribe", true, None::<&str>)?;
                let hotkey_item =
                    MenuItem::with_id(app, "dictate", "Toggle Dictation", true, None::<&str>)?;
                let quit_item = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
                let menu = Menu::with_items(app, &[&show_item, &hotkey_item, &quit_item])?;

                let data_for_quit = data_dir.clone();
                let quitting_for_tray = Arc::clone(&quitting);
                let _tray = TrayIconBuilder::new()
                    .icon(icon)
                    .menu(&menu)
                    .on_menu_event(move |app, event| match event.id.as_ref() {
                        "show" => {
                            if let Some(w) = app.get_webview_window("main") {
                                let _ = w.show();
                                let _ = w.set_focus();
                            }
                        }
                        "dictate" => {
                            let _ = app.emit("dictation-toggle", ());
                        }
                        "quit" => {
                            quitting_for_tray.store(true, Ordering::Relaxed);
                            let _ = fs::remove_file(data_for_quit.join("ipc.port"));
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

            // Background RAM unload watchdog
            let watch_app = app.handle().clone();
            let watch_loaded = Arc::clone(&loaded_arc);
            let watch_lid = Arc::clone(&lid_arc);
            let watch_mic = Arc::clone(&mic_arc);
            let watch_timeout = Arc::clone(&unload_timeout_min);
            let watch_last = Arc::clone(&last_activity);
            let watch_log = Arc::clone(&logger);
            thread::spawn(move || loop {
                thread::sleep(Duration::from_secs(25));
                let mins = watch_timeout.load(Ordering::Relaxed);
                if mins == 0 {
                    continue;
                }
                let is_rec = watch_mic.lock().map(|g| g.is_some()).unwrap_or(false);
                if is_rec {
                    continue;
                }
                let has_loaded = watch_loaded.lock().map(|g| g.is_some()).unwrap_or(false);
                if !has_loaded {
                    continue;
                }
                let elapsed = watch_last
                    .lock()
                    .map(|g| g.elapsed())
                    .unwrap_or(Duration::ZERO);
                if elapsed >= Duration::from_secs((mins as u64) * 60) {
                    if let Ok(mut g) = watch_loaded.lock() {
                        *g = None;
                    }
                    if let Ok(mut g) = watch_lid.lock() {
                        *g = None;
                    }
                    watch_log.log(
                        "INFO",
                        "watchdog",
                        &format!("Auto-unloaded model from RAM after {mins} min idle"),
                    );
                    let _ = watch_app.emit("model-unloaded", ());
                }
            });

            hotkey_paste::start_global_hotkey_listener(
                app.handle().clone(),
                initial_hotkey,
                dictation_active,
            );
            Ok(())
        })
        .on_window_event(|window, event| {
            if window.label() == "main"
                && let WindowEvent::CloseRequested { api, .. } = event
            {
                let state = window.state::<AppState>();
                if !state.quitting.load(Ordering::Relaxed)
                    && state.close_to_tray.load(Ordering::Relaxed)
                    && !state.no_tray
                {
                    api.prevent_close();
                    let _ = window.hide();
                } else {
                    let _ = fs::remove_file(state.data_dir.join("ipc.port"));
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            get_models_status,
            download_model,
            cancel_download,
            delete_model,
            unload_model,
            import_local_model,
            load_model,
            identify_language,
            list_audio_devices,
            start_live,
            stop_live,
            set_dictation_active,
            paste_at_cursor,
            show_overlay,
            update_overlay,
            hide_overlay,
            transcribe_pcm,
            cancel_transcribe,
            post_process_transcript,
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
