use flate2::read::GzDecoder;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

const CATALOG_JSON: &str = include_str!("../../models-catalog.json");

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SupportEntry {
    pub id: String,
    pub file: String,
    pub gz_file: String,
    pub size_bytes: u64,
    pub required: bool,
    pub label: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SupportFiles {
    pub vad: SupportEntry,
    pub para: SupportEntry,
    pub lid: SupportEntry,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CatalogModel {
    pub id: String,
    pub file: String,
    pub gz_file: String,
    pub size_mb: f64,
    pub languages: Vec<String>,
    #[serde(default)]
    pub country_codes: Vec<String>,
    #[serde(default)]
    pub flags: String,
    pub name_fa: String,
    pub name_en: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Catalog {
    pub base_url: String,
    pub support: SupportFiles,
    pub models: Vec<CatalogModel>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ModelStatus {
    pub id: String,
    pub file: String,
    pub size_mb: f64,
    pub languages: Vec<String>,
    pub country_codes: Vec<String>,
    pub flags: String,
    pub name_fa: String,
    pub name_en: String,
    pub installed: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StoreStatus {
    pub models_dir: String,
    pub vad_installed: bool,
    pub para_installed: bool,
    pub lid_installed: bool,
    pub models: Vec<ModelStatus>,
}

fn dir_is_writable(dir: &Path) -> bool {
    if fs::create_dir_all(dir).is_err() {
        return false;
    }
    let probe = dir.join(".minab_write_probe");
    match fs::File::create(&probe) {
        Ok(mut f) => {
            let ok = f.write_all(b"1").is_ok();
            drop(f);
            let _ = fs::remove_file(&probe);
            ok
        }
        Err(_) => false,
    }
}

pub fn resolve_models_root() -> Result<PathBuf, String> {
    if let Ok(exe) = std::env::current_exe()
        && let Some(exe_dir) = exe.parent()
    {
        let local_models = exe_dir.join("models");
        if dir_is_writable(&local_models) {
            return Ok(local_models);
        }
    }
    let base = dirs::data_local_dir()
        .or_else(dirs::data_dir)
        .ok_or_else(|| "Unable to locate local app data directory".to_string())?;
    Ok(base.join("MinabTranscribe").join("models"))
}

pub struct ModelStore {
    root: PathBuf,
    catalog: Catalog,
}

impl ModelStore {
    pub fn open_default() -> Result<Self, String> {
        Self::open_in(resolve_models_root()?)
    }

    pub fn open_in(root: PathBuf) -> Result<Self, String> {
        fs::create_dir_all(&root).map_err(|e| format!("Failed to create models dir: {e}"))?;
        let catalog: Catalog = serde_json::from_str(CATALOG_JSON)
            .map_err(|e| format!("Invalid embedded models catalog: {e}"))?;
        Ok(Self { root, catalog })
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn catalog(&self) -> &Catalog {
        &self.catalog
    }

    pub fn model_path(&self, file_name: &str) -> PathBuf {
        self.root.join(file_name)
    }

    pub fn is_installed(&self, file_name: &str) -> bool {
        let p = self.model_path(file_name);
        p.is_file() && fs::metadata(&p).map(|m| m.len() > 0).unwrap_or(false)
    }

    pub fn status(&self) -> StoreStatus {
        let models = self
            .catalog
            .models
            .iter()
            .map(|m| ModelStatus {
                id: m.id.clone(),
                file: m.file.clone(),
                size_mb: m.size_mb,
                languages: m.languages.clone(),
                country_codes: m.country_codes.clone(),
                flags: m.flags.clone(),
                name_fa: m.name_fa.clone(),
                name_en: m.name_en.clone(),
                installed: self.is_installed(&m.file),
            })
            .collect();

        StoreStatus {
            models_dir: self.root.to_string_lossy().into_owned(),
            vad_installed: self.is_installed(&self.catalog.support.vad.file),
            para_installed: self.is_installed(&self.catalog.support.para.file),
            lid_installed: self.is_installed(&self.catalog.support.lid.file),
            models,
        }
    }

    pub fn find_model(&self, id: &str) -> Option<&CatalogModel> {
        self.catalog.models.iter().find(|m| m.id == id)
    }

    pub fn ensure_model_and_support<F>(
        &self,
        model_id: &str,
        cancel: &AtomicBool,
        mut on_progress: F,
    ) -> Result<(), String>
    where
        F: FnMut(&str, u64, u64),
    {
        let model = self
            .find_model(model_id)
            .ok_or_else(|| format!("Unknown model id: {model_id}"))?
            .clone();

        if !self.is_installed(&self.catalog.support.vad.file) {
            let vad = &self.catalog.support.vad;
            self.download_and_gunzip(&vad.gz_file, &vad.file, cancel, |d, t| {
                on_progress(&vad.id, d, t);
            })?;
        }

        if !self.is_installed(&self.catalog.support.para.file) {
            let para = &self.catalog.support.para;
            let _ = self.download_and_gunzip(&para.gz_file, &para.file, cancel, |d, t| {
                on_progress(&para.id, d, t);
            });
        }

        if !self.is_installed(&model.file) {
            self.download_and_gunzip(&model.gz_file, &model.file, cancel, |d, t| {
                on_progress(&model.id, d, t);
            })?;
        }

        Ok(())
    }

    pub fn ensure_lid<F>(&self, cancel: &AtomicBool, mut on_progress: F) -> Result<(), String>
    where
        F: FnMut(&str, u64, u64),
    {
        if !self.is_installed(&self.catalog.support.vad.file) {
            let vad = &self.catalog.support.vad;
            self.download_and_gunzip(&vad.gz_file, &vad.file, cancel, |d, t| {
                on_progress(&vad.id, d, t);
            })?;
        }
        if !self.is_installed(&self.catalog.support.lid.file) {
            let lid = &self.catalog.support.lid;
            self.download_and_gunzip(&lid.gz_file, &lid.file, cancel, |d, t| {
                on_progress(&lid.id, d, t);
            })?;
        }
        Ok(())
    }

    pub fn download_and_gunzip<F>(
        &self,
        gz_name: &str,
        out_name: &str,
        cancel: &AtomicBool,
        mut on_progress: F,
    ) -> Result<(), String>
    where
        F: FnMut(u64, u64),
    {
        if cancel.load(Ordering::Relaxed) {
            return Err("Download cancelled".to_string());
        }
        let url = format!("{}{}", self.catalog.base_url, gz_name);
        let resp = ureq::get(&url)
            .call()
            .map_err(|e| format!("Failed to download {url}: {e}"))?;

        let total = resp
            .header("Content-Length")
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(0);

        let mut reader = resp.into_reader();
        let mut gz_bytes = Vec::new();
        let mut buf = [0u8; 64 * 1024];
        let mut downloaded: u64 = 0;

        loop {
            if cancel.load(Ordering::Relaxed) {
                return Err("Download cancelled".to_string());
            }
            let n = reader
                .read(&mut buf)
                .map_err(|e| format!("Network read error for {gz_name}: {e}"))?;
            if n == 0 {
                break;
            }
            gz_bytes.extend_from_slice(&buf[..n]);
            downloaded += n as u64;
            on_progress(downloaded, total);
        }

        let mut decoder = GzDecoder::new(&gz_bytes[..]);
        let mut out_bytes = Vec::new();
        decoder
            .read_to_end(&mut out_bytes)
            .map_err(|e| format!("Failed to decompress {gz_name}: {e}"))?;

        self.write_atomic(out_name, &out_bytes)
    }

    pub fn import_bytes(&self, original_name: &str, bytes: &[u8]) -> Result<String, String> {
        let lower = original_name.to_ascii_lowercase();
        let (target_name, raw_bytes): (String, Vec<u8>) = if lower.ends_with(".gz") {
            let trimmed = original_name[..original_name.len() - 3].to_string();
            let mut decoder = GzDecoder::new(bytes);
            let mut decoded = Vec::new();
            decoder
                .read_to_end(&mut decoded)
                .map_err(|e| format!("Invalid gzip file {original_name}: {e}"))?;
            (trimmed, decoded)
        } else {
            (original_name.to_string(), bytes.to_vec())
        };

        let safe_name = Path::new(&target_name)
            .file_name()
            .and_then(|s| s.to_str())
            .ok_or_else(|| "Invalid file name".to_string())?
            .to_string();

        self.write_atomic(&safe_name, &raw_bytes)?;
        Ok(safe_name)
    }

    pub fn delete_model(&self, model_id: &str) -> Result<(), String> {
        let file_name = if model_id == self.catalog.support.lid.id {
            self.catalog.support.lid.file.clone()
        } else if model_id == self.catalog.support.para.id {
            self.catalog.support.para.file.clone()
        } else if model_id == self.catalog.support.vad.id {
            self.catalog.support.vad.file.clone()
        } else {
            self.find_model(model_id)
                .ok_or_else(|| format!("Unknown model id: {model_id}"))?
                .file
                .clone()
        };

        let path = self.model_path(&file_name);
        if path.exists() {
            fs::remove_file(&path).map_err(|e| format!("Failed to remove {file_name}: {e}"))?;
        }
        Ok(())
    }

    fn write_atomic(&self, out_name: &str, data: &[u8]) -> Result<(), String> {
        let final_path = self.model_path(out_name);
        let tmp_path = self.root.join(format!("{out_name}.tmp"));
        {
            let mut f =
                fs::File::create(&tmp_path).map_err(|e| format!("Create temp file failed: {e}"))?;
            f.write_all(data)
                .map_err(|e| format!("Write temp file failed: {e}"))?;
            f.flush()
                .map_err(|e| format!("Flush temp file failed: {e}"))?;
        }
        if final_path.exists() {
            let _ = fs::remove_file(&final_path);
        }
        fs::rename(&tmp_path, &final_path)
            .map_err(|e| format!("Move model file failed: {e}"))?;
        Ok(())
    }
}
