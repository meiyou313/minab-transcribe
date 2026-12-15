let ex = null;
const loadedModels = new Map();
let activeSession = 0;
let activeModel = 0;
let lidHandle = 0;
let fileCancelFlag = false;

function memU8() {
  return new Uint8Array(ex.memory.buffer);
}

function readCString(ptr) {
  if (!ptr) return "";
  const u8 = memU8();
  let end = ptr;
  while (u8[end] !== 0) end++;
  return new TextDecoder().decode(u8.subarray(ptr, end));
}

function allocBytes(bytes) {
  const ptr = ex.tinyasr_alloc(bytes.length);
  memU8().set(bytes, ptr);
  return [ptr, bytes.length];
}

function allocCString(str) {
  return allocBytes(new TextEncoder().encode(str + "\0"));
}

function freeBuf([ptr, len]) {
  if (ptr) ex.tinyasr_dealloc(ptr, len);
}

function withPcm(f32, fn) {
  const ptr = ex.tinyasr_alloc(f32.length * 4);
  new Float32Array(ex.memory.buffer, ptr, f32.length).set(f32);
  try {
    return fn(ptr);
  } finally {
    ex.tinyasr_dealloc(ptr, f32.length * 4);
  }
}

async function initWasm(relaxedBytes, standardBytes) {
  let wasmBytes = standardBytes;
  if (relaxedBytes && WebAssembly.validate(relaxedBytes)) {
    wasmBytes = relaxedBytes;
  }
  const mod = await WebAssembly.compile(wasmBytes);
  const inst = await WebAssembly.instantiate(mod, {
    env: { now: () => performance.now() / 1000 }
  });
  ex = inst.exports;
  const ver = typeof ex.tinyasr_version === "function" ? ex.tinyasr_version() : 9;
  postMessage({ type: "wasm_ready", version: ver });
}

function loadModel(modelId, asrBuf, vadBuf, paraBuf) {
  if (!ex) throw new Error("WASM not initialized");
  if (loadedModels.has(modelId)) {
    activeModel = loadedModels.get(modelId);
    const count = ex.tinyasr_lang_count(activeModel);
    const langs = [];
    for (let i = 0; i < count; i++) langs.push(readCString(ex.tinyasr_lang(activeModel, i)));
    postMessage({ type: "model_loaded", modelId, langs });
    return;
  }

  const a = allocBytes(new Uint8Array(asrBuf));
  const v = allocBytes(new Uint8Array(vadBuf));
  const errPtr = ex.tinyasr_alloc(256);

  const m = ex.tinyasr_load(a[0], a[1], v[0], v[1], errPtr, 256);
  freeBuf(a);
  freeBuf(v);
  const errMsg = readCString(errPtr);
  ex.tinyasr_dealloc(errPtr, 256);

  if (!m) throw new Error(errMsg || `Failed to load ${modelId}`);

  if (paraBuf) {
    const p = allocBytes(new Uint8Array(paraBuf));
    const pe = ex.tinyasr_alloc(256);
    ex.tinyasr_set_para(m, p[0], p[1], pe, 256);
    freeBuf(p);
    ex.tinyasr_dealloc(pe, 256);
  }

  loadedModels.set(modelId, m);
  activeModel = m;

  const langCount = ex.tinyasr_lang_count(m);
  const langs = [];
  for (let i = 0; i < langCount; i++) langs.push(readCString(ex.tinyasr_lang(m, i)));
  postMessage({ type: "model_loaded", modelId, langs });
}

function identifyLanguage(pcm, lidBuf, vadBuf) {
  if (!ex || typeof ex.tinylid_load !== "function") {
    throw new Error("TinyLID export unavailable in WASM");
  }
  if (!lidHandle && lidBuf) {
    const lb = new Uint8Array(lidBuf);
    const p = ex.tinylid_alloc(lb.length);
    memU8().set(lb, p);
    lidHandle = ex.tinylid_load(p, lb.length);
    ex.tinylid_dealloc(p, lb.length);
    if (lidHandle && vadBuf && typeof ex.tinylid_set_vad === "function") {
      const vb = new Uint8Array(vadBuf);
      const vp = ex.tinylid_alloc(vb.length);
      memU8().set(vb, vp);
      ex.tinylid_set_vad(lidHandle, vp, vb.length);
      ex.tinylid_dealloc(vp, vb.length);
    }
  }
  if (!lidHandle) throw new Error("TinyLID model not loaded");

  const n = ex.tinylid_num_languages(lidHandle);
  const aPtr = ex.tinylid_alloc(pcm.length * 4);
  new Float32Array(ex.memory.buffer, aPtr, pcm.length).set(pcm);
  const outPtr = ex.tinylid_alloc(n * 4);
  const rc = ex.tinylid_predict(lidHandle, aPtr, pcm.length, 16000, 0, outPtr);
  const probs = new Float32Array(ex.memory.buffer, outPtr, n).slice();
  ex.tinylid_dealloc(aPtr, pcm.length * 4);
  ex.tinylid_dealloc(outPtr, n * 4);
  if (rc !== 0) throw new Error("Language identification failed");

  const ranked = [];
  for (let i = 0; i < n; i++) {
    ranked.push({ lang: readCString(ex.tinylid_language(lidHandle, i)), probability: probs[i] });
  }
  ranked.sort((a, b) => b.probability - a.probability);
  postMessage({ type: "lid_result", guesses: ranked.slice(0, 3) });
}

function startSession(modelId, langsStr, beam) {
  if (activeSession) {
    ex.tinyasr_session_free(activeSession);
    activeSession = 0;
  }
  const m = loadedModels.get(modelId) || activeModel;
  if (!m) throw new Error("Load a model first");
  activeModel = m;

  const l = allocCString(langsStr || "");
  const first = (langsStr || "").split(",")[0].trim();
  const s0 = first ? allocCString(first) : [0, 0];
  activeSession = ex.tinyasr_session_new(m, l[0], s0[0], ex.tinyasr_clock(), beam || 1, 1);
  freeBuf(l);
  if (s0[0]) freeBuf(s0);
  if (!activeSession) throw new Error("Failed to start session");
  postMessage({ type: "session_started" });
}

function pushAudio(pcm) {
  if (!activeSession) return;
  const rawJson = withPcm(pcm, (ptr) => readCString(ex.tinyasr_session_push(activeSession, ptr, pcm.length)));
  if (rawJson) {
    const ev = JSON.parse(rawJson);
    if (ev.length) postMessage({ type: "events", ev });
  }
}

function finishSession() {
  if (!activeSession) return;
  const rawJson = readCString(ex.tinyasr_session_finish(activeSession));
  const lang = readCString(ex.tinyasr_session_lang(activeSession));
  ex.tinyasr_session_free(activeSession);
  activeSession = 0;
  const ev = rawJson ? JSON.parse(rawJson) : [];
  postMessage({ type: "session_finished", ev, lang });
}

function transcribeFile(modelId, pcm, langsStr, beam) {
  fileCancelFlag = false;
  const m = loadedModels.get(modelId) || activeModel;
  if (!m) throw new Error("Load a model first");

  const t0 = performance.now();
  const l = allocCString(langsStr || "");
  const f = withPcm(pcm, (ptr) => ex.tinyasr_file_new(m, ptr, pcm.length, l[0], beam || 4));
  freeBuf(l);
  if (!f) throw new Error("Failed to create file transcriber");

  const wordsAll = [];
  for (let r; !fileCancelFlag && (r = ex.tinyasr_file_next(f)); ) {
    const piece = JSON.parse(readCString(r));
    wordsAll.push(...piece);
    const progress = ex.tinyasr_file_progress(f);
    const lang = readCString(ex.tinyasr_file_lang(f));
    postMessage({ type: "file_progress", progress, lang });
  }

  const lang = readCString(ex.tinyasr_file_lang(f));
  ex.tinyasr_file_free(f);
  const elapsed = (performance.now() - t0) / 1000;
  postMessage({
    type: "file_done",
    words: wordsAll,
    lang,
    cancelled: fileCancelFlag,
    durationSec: pcm.length / 16000,
    elapsedSec: elapsed
  });
}

self.onmessage = async (e) => {
  const m = e.data;
  try {
    if (m.type === "init") await initWasm(m.relaxed, m.standard);
    else if (m.type === "load_model") loadModel(m.modelId, m.asr, m.vad, m.para);
    else if (m.type === "identify_lang") identifyLanguage(m.pcm, m.lid, m.vad);
    else if (m.type === "start_session") startSession(m.modelId, m.langs, m.beam);
    else if (m.type === "push") pushAudio(m.pcm);
    else if (m.type === "finish_session") finishSession();
    else if (m.type === "transcribe_file") transcribeFile(m.modelId, m.pcm, m.langs, m.beam);
    else if (m.type === "cancel_file") fileCancelFlag = true;
  } catch (err) {
    postMessage({ type: "error", message: String(err?.message || err) });
  }
};
