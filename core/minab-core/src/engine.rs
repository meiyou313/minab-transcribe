use crate::format::{format_srt, format_text, format_vtt};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, mpsc};
use std::thread::JoinHandle;
use std::time::Instant;
use tinyasr::lid::{Mode, Model as LidModel};
use tinyasr::{Event, Files, Models, Options, Session, Transcription, Word};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WordDto {
    pub text: String,
    pub start: f32,
    pub end: f32,
    pub join: bool,
}

impl From<&Word> for WordDto {
    fn from(w: &Word) -> Self {
        Self {
            text: w.text.clone(),
            start: w.start,
            end: w.end,
            join: w.join,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum LiveEventDto {
    Commit { words: Vec<WordDto> },
    Replace { words: Vec<WordDto> },
    Partial { open: Vec<WordDto>, tail: Vec<WordDto> },
    Language { lang: String },
    Eou { at: f32, p: f32 },
}

impl From<Event> for LiveEventDto {
    fn from(ev: Event) -> Self {
        match ev {
            Event::Commit(words) => Self::Commit {
                words: words.iter().map(WordDto::from).collect(),
            },
            Event::Replace(words) => Self::Replace {
                words: words.iter().map(WordDto::from).collect(),
            },
            Event::Partial { open, tail } => Self::Partial {
                open: open.iter().map(WordDto::from).collect(),
                tail: tail.iter().map(WordDto::from).collect(),
            },
            Event::Language(lang) => Self::Language { lang },
            Event::Eou { at, p } => Self::Eou { at, p },
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TranscribeResult {
    pub text: String,
    pub srt: String,
    pub vtt: String,
    pub lang: String,
    pub duration_sec: f32,
    pub elapsed_sec: f32,
    pub words: Vec<WordDto>,
    pub cancelled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LidGuess {
    pub lang: String,
    pub probability: f32,
}

pub fn engine_version() -> u32 {
    tinyasr::version()
}

pub struct MinabEngine {
    models: Arc<Models>,
    langs: Vec<String>,
}

impl MinabEngine {
    pub fn load_from_files(
        asr_path: &Path,
        vad_path: &Path,
        para_path: Option<&Path>,
        threads: usize,
    ) -> Result<Self, String> {
        let asr = fs::read(asr_path).map_err(|e| format!("Failed to read ASR model: {e}"))?;
        let vad = fs::read(vad_path).map_err(|e| format!("Failed to read Silero VAD: {e}"))?;
        let para = match para_path {
            Some(p) if p.is_file() => {
                Some(fs::read(p).map_err(|e| format!("Failed to read TinyPar model: {e}"))?)
            }
            _ => None,
        };
        Self::load_from_bytes(&asr, &vad, para.as_deref(), threads)
    }

    pub fn load_from_bytes(
        asr: &[u8],
        vad: &[u8],
        para: Option<&[u8]>,
        threads: usize,
    ) -> Result<Self, String> {
        let mut models = Models::load(Files { asr, vad }).map_err(|e| e.to_string())?;
        if let Some(p) = para
            && !p.is_empty()
        {
            models.set_para(Some(p)).map_err(|e| e.to_string())?;
        }
        let n_threads = if threads == 0 {
            std::thread::available_parallelism()
                .map(|n| n.get().clamp(1, 4))
                .unwrap_or(2)
        } else {
            threads.clamp(1, 8)
        };
        models.set_threads(n_threads);
        let langs = models.langs().into_iter().map(str::to_string).collect();
        Ok(Self {
            models: Arc::new(models),
            langs,
        })
    }

    pub fn languages(&self) -> &[String] {
        &self.langs
    }

    pub fn models(&self) -> Arc<Models> {
        Arc::clone(&self.models)
    }

    pub fn transcribe_pcm<F>(
        &self,
        pcm_16k: &[f32],
        langs: &[String],
        beam: usize,
        cancel: Option<&AtomicBool>,
        mut on_progress: F,
    ) -> TranscribeResult
    where
        F: FnMut(f32, &[WordDto]),
    {
        let start_time = Instant::now();
        let lang_refs: Vec<&str> = langs.iter().map(String::as_str).collect();
        let beam_width = if beam == 0 {
            tinyasr::DEFAULT_BEAM
        } else {
            beam.clamp(1, 12)
        };

        let mut words_all: Vec<WordDto> = Vec::new();
        let mut tx = Transcription::new(&self.models, pcm_16k, &lang_refs, beam_width);
        let duration_sec = tx.duration();
        let mut cancelled = false;

        while let Some(piece) = tx.next() {
            if cancel.is_some_and(|c| c.load(Ordering::Relaxed)) {
                cancelled = true;
                break;
            }
            let chunk: Vec<WordDto> = piece.iter().map(WordDto::from).collect();
            words_all.extend(chunk.iter().cloned());
            let progress = if duration_sec > 0.0 {
                (tx.position() / duration_sec).clamp(0.0, 1.0)
            } else {
                1.0
            };
            on_progress(progress, &chunk);
        }

        let lang = tx.lang().to_string();
        let elapsed_sec = start_time.elapsed().as_secs_f32();
        let text = format_text(&words_all);
        let srt = format_srt(&words_all);
        let vtt = format_vtt(&words_all);

        TranscribeResult {
            text,
            srt,
            vtt,
            lang,
            duration_sec,
            elapsed_sec,
            words: words_all,
            cancelled,
        }
    }

    pub fn start_live(&self, langs: Vec<String>, beam: usize, low_cpu: bool) -> LiveSession {
        LiveSession::start(Arc::clone(&self.models), langs, beam, low_cpu)
    }
}

pub struct TinyLidEngine {
    model: LidModel,
}

impl TinyLidEngine {
    pub fn load_from_files(lid_path: &Path, vad_path: Option<&Path>) -> Result<Self, String> {
        let lid_bytes =
            fs::read(lid_path).map_err(|e| format!("Failed to read TinyLID model: {e}"))?;
        let mut model = LidModel::from_bytes(&lid_bytes).map_err(|e| e.to_string())?;
        if let Some(vp) = vad_path
            && vp.is_file()
        {
            let vad_bytes =
                fs::read(vp).map_err(|e| format!("Failed to read VAD for TinyLID: {e}"))?;
            model.set_vad(&vad_bytes).map_err(|e| e.to_string())?;
        }
        let n_threads = std::thread::available_parallelism()
            .map(|n| n.get().clamp(1, 4))
            .unwrap_or(2);
        model.set_threads(n_threads);
        Ok(Self { model })
    }

    pub fn identify_top(&self, pcm_16k: &[f32], n: usize) -> Vec<LidGuess> {
        let speech_owned;
        let target: &[f32] = if self.model.has_vad() {
            match self.model.speech(pcm_16k) {
                Some(s) if s.len() >= 4000 => {
                    speech_owned = s;
                    &speech_owned
                }
                _ => pcm_16k,
            }
        } else {
            pcm_16k
        };
        let probs = self.model.predict_parallel(target, Mode::Fast);
        self.model
            .top(&probs, n.max(1))
            .into_iter()
            .map(|(lang, probability)| LidGuess {
                lang: lang.to_string(),
                probability,
            })
            .collect()
    }
}

enum SessionCmd {
    Push(Vec<f32>, mpsc::Sender<Vec<LiveEventDto>>),
    Finish(mpsc::Sender<(Vec<LiveEventDto>, String)>),
}

pub struct LiveSession {
    tx: Option<mpsc::Sender<SessionCmd>>,
    handle: Option<JoinHandle<()>>,
}

impl LiveSession {
    pub fn start(models: Arc<Models>, langs: Vec<String>, beam: usize, low_cpu: bool) -> Self {
        let (tx, rx) = mpsc::channel::<SessionCmd>();
        let handle = std::thread::spawn(move || {
            let lang_refs: Vec<&str> = langs.iter().map(String::as_str).collect();
            let t0 = Instant::now();
            let mut opts = Options::default();
            if let Some(first) = langs.first() {
                opts.start_lang = first.clone();
            }
            if beam > 0 {
                opts.beam = beam.clamp(1, 12);
            }
            opts.low_cpu = low_cpu;
            opts.clock = Some(Box::new(move || t0.elapsed().as_secs_f64()));

            let mut session = Session::new(&models, &lang_refs, opts);
            while let Ok(cmd) = rx.recv() {
                match cmd {
                    SessionCmd::Push(pcm, reply) => {
                        let events = session
                            .push(&pcm)
                            .into_iter()
                            .map(LiveEventDto::from)
                            .collect();
                        let _ = reply.send(events);
                    }
                    SessionCmd::Finish(reply) => {
                        let events = session
                            .finish()
                            .into_iter()
                            .map(LiveEventDto::from)
                            .collect();
                        let lang = session.lang().to_string();
                        let _ = reply.send((events, lang));
                        break;
                    }
                }
            }
        });
        Self {
            tx: Some(tx),
            handle: Some(handle),
        }
    }

    pub fn push(&self, pcm_16k: Vec<f32>) -> Vec<LiveEventDto> {
        let Some(tx) = &self.tx else {
            return Vec::new();
        };
        let (rtx, rrx) = mpsc::channel();
        if tx.send(SessionCmd::Push(pcm_16k, rtx)).is_err() {
            return Vec::new();
        }
        rrx.recv().unwrap_or_default()
    }

    pub fn finish(&mut self) -> (Vec<LiveEventDto>, String) {
        let Some(tx) = self.tx.take() else {
            return (Vec::new(), String::new());
        };
        let (rtx, rrx) = mpsc::channel();
        let res = if tx.send(SessionCmd::Finish(rtx)).is_ok() {
            rrx.recv().unwrap_or_default()
        } else {
            (Vec::new(), String::new())
        };
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
        res
    }
}

impl Drop for LiveSession {
    fn drop(&mut self) {
        if self.tx.is_some() {
            let _ = self.finish();
        }
    }
}
