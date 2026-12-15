use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

pub fn resolve_app_data_root() -> Result<PathBuf, String> {
    if let Ok(exe) = std::env::current_exe()
        && let Some(exe_dir) = exe.parent()
    {
        let local_data = exe_dir.join("data");
        if fs::create_dir_all(&local_data).is_ok() {
            let probe = local_data.join(".probe");
            if fs::write(&probe, b"1").is_ok() {
                let _ = fs::remove_file(&probe);
                return Ok(local_data);
            }
        }
    }
    let base = dirs::data_local_dir()
        .or_else(dirs::data_dir)
        .ok_or_else(|| "Unable to resolve app data dir".to_string())?;
    let p = base.join("MinabTranscribe").join("data");
    fs::create_dir_all(&p).map_err(|e| format!("Failed to create data dir: {e}"))?;
    Ok(p)
}

fn unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HistoryItem {
    pub id: String,
    pub created_at: u64,
    pub source: String,
    pub title: String,
    pub model_id: String,
    pub lang: String,
    pub duration_sec: f32,
    pub text: String,
    pub srt: String,
    pub vtt: String,
}

pub struct HistoryStore {
    path: PathBuf,
}

impl HistoryStore {
    pub fn open_in(data_dir: &Path) -> Result<Self, String> {
        fs::create_dir_all(data_dir).map_err(|e| e.to_string())?;
        Ok(Self {
            path: data_dir.join("history.json"),
        })
    }

    pub fn list(&self) -> Vec<HistoryItem> {
        let Ok(raw) = fs::read_to_string(&self.path) else {
            return Vec::new();
        };
        serde_json::from_str(&raw).unwrap_or_default()
    }

    pub fn add(&self, mut item: HistoryItem) -> Result<Vec<HistoryItem>, String> {
        let mut items = self.list();
        if item.created_at == 0 {
            item.created_at = unix_secs();
        }
        if item.id.is_empty() {
            item.id = format!("{}-{}", item.created_at, items.len() + 1);
        }
        items.insert(0, item);
        if items.len() > 250 {
            items.truncate(250);
        }
        self.save(&items)?;
        Ok(items)
    }

    pub fn delete(&self, id: &str) -> Result<Vec<HistoryItem>, String> {
        let mut items = self.list();
        items.retain(|i| i.id != id);
        self.save(&items)?;
        Ok(items)
    }

    pub fn clear(&self) -> Result<(), String> {
        self.save(&[])
    }

    fn save(&self, items: &[HistoryItem]) -> Result<(), String> {
        let json = serde_json::to_string_pretty(items).map_err(|e| e.to_string())?;
        fs::write(&self.path, json).map_err(|e| e.to_string())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct CustomWordRule {
    pub from: String,
    pub to: String,
}

impl Default for CustomWordRule {
    fn default() -> Self {
        Self {
            from: String::new(),
            to: String::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct AppSettings {
    pub ui_lang: String,
    pub theme_mode: String,
    pub accent: String,
    pub font_size: u16,
    pub persian_normalizer: bool,
    pub default_model: String,
    pub default_quality: usize,
    pub global_hotkey_enabled: bool,
    pub auto_paste: bool,
    pub shortcut: String,
    pub shortcut_mode: String,
    pub overlay_style: String,
    pub overlay_position: String,
    pub paste_method: String,
    pub append_trailing_space: bool,
    pub auto_submit: bool,
    pub clipboard_restore: bool,
    pub audio_feedback: bool,
    pub audio_volume: f32,
    pub mute_while_recording: bool,
    pub filler_word_removal: bool,
    pub custom_words: Vec<CustomWordRule>,
    pub unload_timeout_min: u32,
    pub close_to_tray: bool,
    pub start_hidden: bool,
    pub autostart: bool,
    pub llm_enabled: bool,
    pub llm_url: String,
    pub llm_api_key: String,
    pub llm_model: String,
    pub llm_prompt: String,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            ui_lang: "en".to_string(),
            theme_mode: "dark".to_string(),
            accent: "teal".to_string(),
            font_size: 15,
            persian_normalizer: true,
            default_model: "fa".to_string(),
            default_quality: 4,
            global_hotkey_enabled: true,
            auto_paste: true,
            shortcut: "Ctrl+Shift+Space".to_string(),
            shortcut_mode: "hybrid".to_string(),
            overlay_style: "minimal".to_string(),
            overlay_position: "bottom".to_string(),
            paste_method: "ctrl_v".to_string(),
            append_trailing_space: true,
            auto_submit: false,
            clipboard_restore: true,
            audio_feedback: true,
            audio_volume: 0.45,
            mute_while_recording: false,
            filler_word_removal: false,
            custom_words: Vec::new(),
            unload_timeout_min: 15,
            close_to_tray: true,
            start_hidden: false,
            autostart: false,
            llm_enabled: false,
            llm_url: "http://localhost:11434/v1/chat/completions".to_string(),
            llm_api_key: String::new(),
            llm_model: "llama3.2".to_string(),
            llm_prompt: "Clean up punctuation, grammar, and formatting of this speech transcript without changing its meaning or language. Return only the cleaned text.".to_string(),
        }
    }
}

pub struct SettingsStore {
    path: PathBuf,
}

impl SettingsStore {
    pub fn open_in(data_dir: &Path) -> Result<Self, String> {
        fs::create_dir_all(data_dir).map_err(|e| e.to_string())?;
        Ok(Self {
            path: data_dir.join("settings.json"),
        })
    }

    pub fn load(&self) -> AppSettings {
        let Ok(raw) = fs::read_to_string(&self.path) else {
            return AppSettings::default();
        };
        serde_json::from_str(&raw).unwrap_or_default()
    }

    pub fn save(&self, settings: &AppSettings) -> Result<(), String> {
        let json = serde_json::to_string_pretty(settings).map_err(|e| e.to_string())?;
        fs::write(&self.path, json).map_err(|e| e.to_string())
    }
}

pub struct BugLogger {
    path: PathBuf,
    ring: Mutex<VecDeque<String>>,
}

impl BugLogger {
    pub fn open_in(data_dir: &Path) -> Result<Self, String> {
        fs::create_dir_all(data_dir).map_err(|e| e.to_string())?;
        let path = data_dir.join("minab.log");
        let mut ring = VecDeque::with_capacity(400);
        if let Ok(existing) = fs::read_to_string(&path) {
            for line in existing.lines().rev().take(350).collect::<Vec<_>>().into_iter().rev() {
                ring.push_back(line.to_string());
            }
        }
        let logger = Self {
            path,
            ring: Mutex::new(ring),
        };
        logger.log(
            "INFO",
            "core",
            &format!(
                "Session started (os={}, arch={}, tinyasr_v={})",
                std::env::consts::OS,
                std::env::consts::ARCH,
                crate::engine::engine_version()
            ),
        );
        Ok(logger)
    }

    pub fn log(&self, level: &str, component: &str, msg: &str) {
        let line = format!("[{}] [{}] [{}] {}", unix_secs(), level, component, msg);
        if let Ok(mut guard) = self.ring.lock() {
            if guard.len() >= 400 {
                guard.pop_front();
            }
            guard.push_back(line.clone());
        }
        if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(&self.path) {
            let _ = writeln!(f, "{line}");
        }
    }

    pub fn read_all(&self) -> String {
        if let Ok(guard) = self.ring.lock() {
            return guard.iter().cloned().collect::<Vec<_>>().join("\n");
        }
        String::new()
    }

    pub fn clear(&self) -> Result<(), String> {
        if let Ok(mut guard) = self.ring.lock() {
            guard.clear();
        }
        fs::write(&self.path, "").map_err(|e| e.to_string())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateInfo {
    pub current_version: String,
    pub latest_version: String,
    pub has_update: bool,
    pub release_url: String,
    pub notes: String,
}

fn parse_ver(v: &str) -> (u32, u32, u32) {
    let clean = v.trim().trim_start_matches('v');
    let mut parts = clean.split('.').map(|s| s.parse::<u32>().unwrap_or(0));
    (
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
    )
}

pub fn check_for_updates(current_version: &str) -> Result<UpdateInfo, String> {
    let resp = ureq::get("https://api.github.com/repos/meiyou313/minab-transcribe/releases/latest")
        .set("User-Agent", "MinabTranscribe-Updater")
        .set("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| format!("Update check failed: {e}"))?;

    let val: serde_json::Value = serde_json::from_reader(resp.into_reader())
        .map_err(|e| format!("Invalid GitHub API response: {e}"))?;

    let tag = val
        .get("tag_name")
        .and_then(|v| v.as_str())
        .unwrap_or("0.0.0")
        .to_string();
    let release_url = val
        .get("html_url")
        .and_then(|v| v.as_str())
        .unwrap_or("https://github.com/meiyou313/minab-transcribe/releases")
        .to_string();
    let notes = val
        .get("body")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    let has_update = parse_ver(&tag) > parse_ver(current_version);
    Ok(UpdateInfo {
        current_version: current_version.to_string(),
        latest_version: tag.trim_start_matches('v').to_string(),
        has_update,
        release_url,
        notes,
    })
}
