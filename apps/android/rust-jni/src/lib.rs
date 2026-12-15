use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JFloatArray, JString};
use jni::sys::{jint, jlong, jstring};
use serde::Serialize;
use std::sync::{Arc, mpsc};
use std::thread::JoinHandle;
use std::time::Instant;
use tinyasr::{Event, Files, Models, Options, Session, Transcription, Word};

#[derive(Serialize)]
struct WordJson {
    text: String,
    start: f32,
    end: f32,
    join: bool,
}

impl From<&Word> for WordJson {
    fn from(w: &Word) -> Self {
        Self {
            text: w.text.clone(),
            start: w.start,
            end: w.end,
            join: w.join,
        }
    }
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum EventJson {
    Commit { words: Vec<WordJson> },
    Replace { words: Vec<WordJson> },
    Partial { open: Vec<WordJson>, tail: Vec<WordJson> },
    Language { lang: String },
    Eou { at: f32, p: f32 },
}

impl From<Event> for EventJson {
    fn from(ev: Event) -> Self {
        match ev {
            Event::Commit(w) => Self::Commit {
                words: w.iter().map(WordJson::from).collect(),
            },
            Event::Replace(w) => Self::Replace {
                words: w.iter().map(WordJson::from).collect(),
            },
            Event::Partial { open, tail } => Self::Partial {
                open: open.iter().map(WordJson::from).collect(),
                tail: tail.iter().map(WordJson::from).collect(),
            },
            Event::Language(lang) => Self::Language { lang },
            Event::Eou { at, p } => Self::Eou { at, p },
        }
    }
}

#[derive(Serialize)]
struct FileResultJson {
    text: String,
    lang: String,
    duration_sec: f32,
    words: Vec<WordJson>,
}

struct LoadedModel {
    models: Arc<Models>,
}

enum SessionCmd {
    Push(Vec<f32>, mpsc::Sender<Vec<EventJson>>),
    Finish(mpsc::Sender<Vec<EventJson>>),
}

struct LiveHandle {
    tx: Option<mpsc::Sender<SessionCmd>>,
    worker: Option<JoinHandle<()>>,
}

fn throw_state(env: &mut JNIEnv, msg: &str) {
    let _ = env.throw_new("java/lang/IllegalStateException", msg);
}

fn format_words(words: &[WordJson]) -> String {
    let mut out = String::new();
    for w in words {
        if w.text.is_empty() {
            continue;
        }
        if w.text == "\n" || w.text == "\n\n" {
            out.push_str(&w.text);
            continue;
        }
        if !w.join && !out.is_empty() && !out.ends_with('\n') {
            out.push(' ');
        }
        out.push_str(&w.text);
    }
    out.trim().to_string()
}

fn read_floats(env: &mut JNIEnv, arr: &JFloatArray) -> Result<Vec<f32>, String> {
    let len = env
        .get_array_length(arr)
        .map_err(|e| format!("get_array_length failed: {e}"))?;
    if len <= 0 {
        return Ok(Vec::new());
    }
    let mut buf = vec![0.0f32; len as usize];
    env.get_float_array_region(arr, 0, &mut buf)
        .map_err(|e| format!("get_float_array_region failed: {e}"))?;
    Ok(buf)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeVersion(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    tinyasr::version() as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeLoadModel(
    mut env: JNIEnv,
    _cls: JClass,
    asr_arr: JByteArray,
    vad_arr: JByteArray,
    para_arr: JByteArray,
    threads: jint,
) -> jlong {
    let asr = match env.convert_byte_array(&asr_arr) {
        Ok(b) => b,
        Err(e) => {
            throw_state(&mut env, &format!("ASR read error: {e}"));
            return 0;
        }
    };
    let vad = match env.convert_byte_array(&vad_arr) {
        Ok(b) => b,
        Err(e) => {
            throw_state(&mut env, &format!("VAD read error: {e}"));
            return 0;
        }
    };
    let para = if !para_arr.is_null() {
        env.convert_byte_array(&para_arr).ok()
    } else {
        None
    };

    let mut models = match Models::load(Files {
        asr: &asr,
        vad: &vad,
    }) {
        Ok(m) => m,
        Err(e) => {
            throw_state(&mut env, e);
            return 0;
        }
    };

    if let Some(p) = para
        && !p.is_empty()
    {
        if let Err(e) = models.set_para(Some(&p)) {
            throw_state(&mut env, e);
            return 0;
        }
    }

    let n_threads = if threads <= 0 { 2 } else { threads.clamp(1, 6) as usize };
    models.set_threads(n_threads);

    let boxed = Box::new(LoadedModel {
        models: Arc::new(models),
    });
    Box::into_raw(boxed) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeFreeModel(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut LoadedModel));
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeStartSession(
    mut env: JNIEnv,
    _cls: JClass,
    model_handle: jlong,
    langs_jstr: JString,
    beam: jint,
) -> jlong {
    if model_handle == 0 {
        throw_state(&mut env, "Model handle is null");
        return 0;
    }
    let models = unsafe { Arc::clone(&(*(model_handle as *const LoadedModel)).models) };
    let langs_str: String = if !langs_jstr.is_null() {
        env.get_string(&langs_jstr)
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default()
    } else {
        String::new()
    };
    let langs: Vec<String> = langs_str
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .collect();

    let (tx, rx) = mpsc::channel::<SessionCmd>();
    let worker = std::thread::spawn(move || {
        let lang_refs: Vec<&str> = langs.iter().map(String::as_str).collect();
        let t0 = Instant::now();
        let mut opts = Options::default();
        if let Some(first) = langs.first() {
            opts.start_lang = first.clone();
        }
        opts.beam = if beam <= 0 { 1 } else { beam as usize };
        opts.low_cpu = true;
        opts.clock = Some(Box::new(move || t0.elapsed().as_secs_f64()));

        let mut session = Session::new(&models, &lang_refs, opts);
        while let Ok(cmd) = rx.recv() {
            match cmd {
                SessionCmd::Push(pcm, reply) => {
                    let events = session.push(&pcm).into_iter().map(EventJson::from).collect();
                    let _ = reply.send(events);
                }
                SessionCmd::Finish(reply) => {
                    let events = session.finish().into_iter().map(EventJson::from).collect();
                    let _ = reply.send(events);
                    break;
                }
            }
        }
    });

    Box::into_raw(Box::new(LiveHandle {
        tx: Some(tx),
        worker: Some(worker),
    })) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativePushAudio(
    mut env: JNIEnv,
    _cls: JClass,
    session_handle: jlong,
    pcm_arr: JFloatArray,
) -> jstring {
    if session_handle == 0 {
        return std::ptr::null_mut();
    }
    let pcm = match read_floats(&mut env, &pcm_arr) {
        Ok(v) => v,
        Err(e) => {
            throw_state(&mut env, &e);
            return std::ptr::null_mut();
        }
    };
    let handle = unsafe { &*(session_handle as *const LiveHandle) };
    let events = if let Some(tx) = &handle.tx {
        let (rtx, rrx) = mpsc::channel();
        if tx.send(SessionCmd::Push(pcm, rtx)).is_ok() {
            rrx.recv().unwrap_or_default()
        } else {
            Vec::new()
        }
    } else {
        Vec::new()
    };
    let json = serde_json::to_string(&events).unwrap_or_else(|_| "[]".to_string());
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeFinishSession(
    env: JNIEnv,
    _cls: JClass,
    session_handle: jlong,
) -> jstring {
    if session_handle == 0 {
        return std::ptr::null_mut();
    }
    let mut handle = unsafe { Box::from_raw(session_handle as *mut LiveHandle) };
    let events = if let Some(tx) = handle.tx.take() {
        let (rtx, rrx) = mpsc::channel();
        if tx.send(SessionCmd::Finish(rtx)).is_ok() {
            rrx.recv().unwrap_or_default()
        } else {
            Vec::new()
        }
    } else {
        Vec::new()
    };
    if let Some(worker) = handle.worker.take() {
        let _ = worker.join();
    }
    let json = serde_json::to_string(&events).unwrap_or_else(|_| "[]".to_string());
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_meiyou313_minabtranscribe_asr_TinyAsrNative_nativeTranscribeFile(
    mut env: JNIEnv,
    _cls: JClass,
    model_handle: jlong,
    pcm_arr: JFloatArray,
    langs_jstr: JString,
    beam: jint,
) -> jstring {
    if model_handle == 0 {
        throw_state(&mut env, "Model handle is null");
        return std::ptr::null_mut();
    }
    let pcm = match read_floats(&mut env, &pcm_arr) {
        Ok(v) => v,
        Err(e) => {
            throw_state(&mut env, &e);
            return std::ptr::null_mut();
        }
    };
    let models = unsafe { &(*(model_handle as *const LoadedModel)).models };
    let langs_str: String = if !langs_jstr.is_null() {
        env.get_string(&langs_jstr)
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default()
    } else {
        String::new()
    };
    let langs: Vec<&str> = langs_str
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect();
    let beam_w = if beam <= 0 { 4 } else { beam as usize };

    let mut tx = Transcription::new(models, &pcm, &langs, beam_w);
    let duration_sec = tx.duration();
    let mut words = Vec::new();
    while let Some(piece) = tx.next() {
        words.extend(piece.iter().map(WordJson::from));
    }
    let lang = tx.lang().to_string();
    let text = format_words(&words);
    let payload = FileResultJson {
        text,
        lang,
        duration_sec,
        words,
    };
    let json = serde_json::to_string(&payload).unwrap_or_else(|_| "{}".to_string());
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
