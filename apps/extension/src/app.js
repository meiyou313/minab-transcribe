import {
  downloadModelAndSupport,
  getCatalogStatus,
  importLocalModelFile,
  readModelPayload,
  removeModel
} from "./lib/catalog.js";

const api = globalThis.browser ?? globalThis.chrome;

const state = {
  uiLang: "fa",
  catalog: null,
  loadedModelId: null,
  wasmReady: false,
  isRecording: false,
  committedWords: [],
  fileWords: [],
  micStream: null,
  audioCtx: null,
  worker: null
};

const els = {
  statusLabel: document.getElementById("statusLabel"),
  openFullTabBtn: document.getElementById("openFullTabBtn"),
  langBtn: document.getElementById("langBtn"),
  liveModelSelect: document.getElementById("liveModelSelect"),
  fileModelSelect: document.getElementById("fileModelSelect"),
  liveLangInput: document.getElementById("liveLangInput"),
  fileLangInput: document.getElementById("fileLangInput"),
  beamSelect: document.getElementById("beamSelect"),
  micBtn: document.getElementById("micBtn"),
  liveCommitted: document.getElementById("liveCommitted"),
  livePartial: document.getElementById("livePartial"),
  copyLiveBtn: document.getElementById("copyLiveBtn"),
  insertLiveBtn: document.getElementById("insertLiveBtn"),
  saveLiveTxtBtn: document.getElementById("saveLiveTxtBtn"),
  clearLiveBtn: document.getElementById("clearLiveBtn"),
  dropzone: document.getElementById("dropzone"),
  fileInput: document.getElementById("fileInput"),
  fileProgressWrap: document.getElementById("fileProgressWrap"),
  fileProgressFill: document.getElementById("fileProgressFill"),
  fileProgressPct: document.getElementById("fileProgressPct"),
  fileOutput: document.getElementById("fileOutput"),
  copyFileBtn: document.getElementById("copyFileBtn"),
  insertFileBtn: document.getElementById("insertFileBtn"),
  saveFileTxtBtn: document.getElementById("saveFileTxtBtn"),
  saveFileSrtBtn: document.getElementById("saveFileSrtBtn"),
  importInput: document.getElementById("importInput"),
  dlProgressWrap: document.getElementById("dlProgressWrap"),
  dlLabel: document.getElementById("dlLabel"),
  dlFill: document.getElementById("dlFill"),
  modelsList: document.getElementById("modelsList"),
  toast: document.getElementById("toast")
};

function toast(msg) {
  els.toast.textContent = msg;
  els.toast.classList.remove("hidden");
  clearTimeout(toast._t);
  toast._t = setTimeout(() => els.toast.classList.add("hidden"), 3000);
}

function wordsToText(words) {
  let out = "";
  for (const w of words) {
    if (!w.text) continue;
    if (w.text === "\n" || w.text === "\n\n") {
      out += w.text;
      continue;
    }
    if (!w.join && out && !out.endsWith("\n")) out += " ";
    out += w.text;
  }
  return out.trim();
}

function fmtSrtTime(sec) {
  const msTotal = Math.round(Math.max(0, sec) * 1000);
  const h = String(Math.floor(msTotal / 3600000)).padStart(2, "0");
  const m = String(Math.floor((msTotal % 3600000) / 60000)).padStart(2, "0");
  const s = String(Math.floor((msTotal % 60000) / 1000)).padStart(2, "0");
  const ms = String(msTotal % 1000).padStart(3, "0");
  return `${h}:${m}:${s},${ms}`;
}

function wordsToSrt(words) {
  const cues = [];
  let cur = [];
  let len = 0;
  const flush = () => {
    if (!cur.length) return;
    const start = cur[0].start;
    const end = Math.max(cur[cur.length - 1].end, start + 0.25);
    cues.push([start, end, wordsToText(cur)]);
    cur = [];
    len = 0;
  };
  for (const w of words) {
    if (w.text === "\n" || w.text === "\n\n") {
      flush();
      continue;
    }
    if (cur.length && (w.start - cur[cur.length - 1].end > 1.2 || len >= 54 || cur.length >= 10)) {
      flush();
    }
    len += w.text.length + 1;
    cur.push(w);
    if (/[.؟?!]$/.test(w.text)) flush();
  }
  flush();
  return cues.map((c, i) => `${i + 1}\n${fmtSrtTime(c[0])} --> ${fmtSrtTime(c[1])}\n${c[2]}\n`).join("\n");
}

function downloadTxt(filename, content) {
  const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

async function insertIntoActivePage(text) {
  if (!text) return;
  const res = await api.runtime.sendMessage({ type: "INSERT_TEXT_ACTIVE_TAB", text });
  if (res?.ok) toast(state.uiLang === "fa" ? "در صفحه درج شد" : "Inserted into page");
  else toast(res?.error || "Focus an input field on a webpage first");
}

async function initWorker() {
  state.worker = new Worker(api.runtime.getURL("src/worker/asr-worker.js"));
  const readyPromise = new Promise((resolve, reject) => {
    state.worker.onmessage = (e) => {
      const m = e.data;
      if (m.type === "wasm_ready") {
        state.wasmReady = true;
        els.statusLabel.textContent = `WASM آماده (v${m.version})`;
        resolve();
      } else if (m.type === "model_loaded") {
        state.loadedModelId = m.modelId;
        els.statusLabel.textContent = `مدل آماده: ${m.modelId}`;
        if (m.langs?.length) {
          els.liveLangInput.value = m.langs.join(",");
          els.fileLangInput.value = m.langs.join(",");
        }
        renderCatalog();
        state._loadResolve?.();
      } else if (m.type === "events" || m.type === "session_finished") {
        handleLiveEvents(m.ev || []);
        if (m.type === "session_finished") {
          els.livePartial.textContent = "";
        }
      } else if (m.type === "file_progress") {
        const pct = Math.round((m.progress || 0) * 100);
        els.fileProgressFill.style.width = `${pct}%`;
        els.fileProgressPct.textContent = `${pct}%`;
      } else if (m.type === "file_done") {
        state.fileWords = m.words || [];
        els.fileOutput.value = wordsToText(state.fileWords);
        els.fileProgressFill.style.width = "100%";
        els.fileProgressPct.textContent = `100% (${m.elapsedSec.toFixed(1)}s)`;
        els.statusLabel.textContent = `تبدیل کامل (${m.lang})`;
      } else if (m.type === "error") {
        toast(m.message);
        state._loadReject?.(new Error(m.message));
      }
    };
    state.worker.onerror = (err) => reject(err);
  });

  const [relaxedRes, standardRes] = await Promise.all([
    fetch(api.runtime.getURL("wasm/tinyasr-relaxed.wasm")).catch(() => null),
    fetch(api.runtime.getURL("wasm/tinyasr.wasm"))
  ]);
  const relaxed = relaxedRes?.ok ? await relaxedRes.arrayBuffer() : null;
  const standard = await standardRes.arrayBuffer();
  state.worker.postMessage({ type: "init", relaxed, standard }, [standard, ...(relaxed ? [relaxed] : [])]);
  await readyPromise;
}

function handleLiveEvents(events) {
  let open = [];
  let tail = [];
  let hasPartial = false;
  for (const ev of events) {
    if (ev.type === "commit") state.committedWords.push(...(ev.words || []));
    else if (ev.type === "replace") state.committedWords = (ev.words || []).slice();
    else if (ev.type === "partial") {
      hasPartial = true;
      open = ev.open || [];
      tail = ev.tail || [];
    }
  }
  els.liveCommitted.textContent = wordsToText(state.committedWords);
  if (hasPartial) els.livePartial.textContent = wordsToText([...open, ...tail]);
}

async function ensureModelLoaded(modelId) {
  if (!modelId) throw new Error("ابتدا یک مدل را از تب «مدل‌ها» دانلود کنید");
  if (state.loadedModelId === modelId) return;
  const entry = state.catalog.models.find((m) => m.id === modelId);
  if (!entry) throw new Error("Unknown model");
  els.statusLabel.textContent = `در حال بارگذاری ${modelId}...`;
  const payload = await readModelPayload(entry);
  await new Promise((resolve, reject) => {
    state._loadResolve = resolve;
    state._loadReject = reject;
    const transfers = [payload.asr, payload.vad, ...(payload.para ? [payload.para] : [])];
    state.worker.postMessage({ type: "load_model", modelId, ...payload }, transfers);
  });
}

async function refreshCatalog() {
  state.catalog = await getCatalogStatus();
  renderCatalog();
}

function renderCatalog() {
  if (!state.catalog) return;
  const isFa = state.uiLang === "fa";
  const installed = state.catalog.models.filter((m) => m.installed);

  for (const sel of [els.liveModelSelect, els.fileModelSelect]) {
    const prev = sel.value;
    sel.innerHTML = "";
    if (!installed.length) {
      const opt = document.createElement("option");
      opt.value = "";
      opt.textContent = isFa ? "ابتدا مدل دانلود کنید" : "Download a model first";
      sel.appendChild(opt);
    } else {
      for (const m of installed) {
        const opt = document.createElement("option");
        opt.value = m.id;
        opt.textContent = `${m.id} — ${isFa ? m.nameFa : m.nameEn}`;
        sel.appendChild(opt);
      }
      if (prev && installed.some((m) => m.id === prev)) sel.value = prev;
    }
  }

  els.modelsList.innerHTML = "";
  for (const m of state.catalog.models) {
    const row = document.createElement("div");
    row.className = "model-row";
    row.innerHTML = `
      <div>
        <div class="model-title">${isFa ? m.nameFa : m.nameEn}</div>
        <div class="model-meta">${m.id} • ${m.sizeMb} MB • [${m.languages.join(", ")}]</div>
      </div>
      <div class="row-actions"></div>
    `;
    const actions = row.querySelector(".row-actions");
    if (m.installed) {
      const loadBtn = document.createElement("button");
      loadBtn.className = "btn primary";
      loadBtn.textContent = state.loadedModelId === m.id ? (isFa ? "فعال" : "Active") : (isFa ? "بارگذاری" : "Load");
      loadBtn.onclick = () => ensureModelLoaded(m.id).catch((e) => toast(e.message));

      const delBtn = document.createElement("button");
      delBtn.className = "btn danger";
      delBtn.textContent = isFa ? "حذف" : "Delete";
      delBtn.onclick = async () => {
        await removeModel(m);
        if (state.loadedModelId === m.id) state.loadedModelId = null;
        await refreshCatalog();
      };
      actions.append(loadBtn, delBtn);
    } else {
      const dlBtn = document.createElement("button");
      dlBtn.className = "btn primary";
      dlBtn.textContent = isFa ? "دانلود" : "Download";
      dlBtn.onclick = async () => {
        dlBtn.disabled = true;
        els.dlProgressWrap.classList.remove("hidden");
        try {
          await downloadModelAndSupport(m, (label, loaded, total) => {
            const pct = total ? Math.round((loaded / total) * 100) : 0;
            els.dlLabel.textContent = `${label}: ${(loaded / 1048576).toFixed(1)} MB`;
            els.dlFill.style.width = `${pct}%`;
          });
          await refreshCatalog();
          await ensureModelLoaded(m.id);
        } catch (err) {
          toast(String(err));
        } finally {
          els.dlProgressWrap.classList.add("hidden");
        }
      };
      actions.appendChild(dlBtn);
    }
    els.modelsList.appendChild(row);
  }
}

async function toggleMic() {
  if (!state.isRecording) {
    try {
      await ensureModelLoaded(els.liveModelSelect.value);
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const ctx = new AudioContext();
      await ctx.audioWorklet.addModule(api.runtime.getURL("src/audio/pcm-worklet.js"));
      const src = ctx.createMediaStreamSource(stream);
      const node = new AudioWorkletNode(ctx, "minab-pcm-worklet");
      node.port.onmessage = (ev) => {
        const pcm = ev.data;
        state.worker.postMessage({ type: "push", pcm }, [pcm.buffer]);
      };
      src.connect(node);

      state.worker.postMessage({
        type: "start_session",
        modelId: els.liveModelSelect.value,
        langs: els.liveLangInput.value.trim(),
        beam: 1
      });
      state.micStream = stream;
      state.audioCtx = ctx;
      state.isRecording = true;
      els.micBtn.textContent = state.uiLang === "fa" ? "توقف ضبط" : "Stop Mic";
      els.micBtn.classList.add("danger");
      els.micBtn.classList.remove("primary");
    } catch (err) {
      toast(String(err?.message || err));
    }
  } else {
    state.micStream?.getTracks().forEach((t) => t.stop());
    await state.audioCtx?.close();
    state.micStream = null;
    state.audioCtx = null;
    state.isRecording = false;
    state.worker.postMessage({ type: "finish_session" });
    els.micBtn.textContent = state.uiLang === "fa" ? "شروع ضبط" : "Start Mic";
    els.micBtn.classList.remove("danger");
    els.micBtn.classList.add("primary");
  }
}

async function decodeFileTo16k(blob) {
  const arr = await blob.arrayBuffer();
  const ctx = new AudioContext();
  try {
    const dec = await ctx.decodeAudioData(arr);
    const len = Math.max(1, Math.ceil(dec.duration * 16000));
    const off = new OfflineAudioContext(1, len, 16000);
    const src = off.createBufferSource();
    src.buffer = dec;
    src.connect(off.destination);
    src.start(0);
    const rendered = await off.startRendering();
    return rendered.getChannelData(0).slice();
  } finally {
    await ctx.close();
  }
}

async function transcribeBlob(blob) {
  try {
    await ensureModelLoaded(els.fileModelSelect.value);
    els.fileProgressWrap.classList.remove("hidden");
    els.fileProgressFill.style.width = "5%";
    els.fileProgressPct.textContent = "...";
    const pcm = await decodeFileTo16k(blob);
    state.worker.postMessage(
      {
        type: "transcribe_file",
        modelId: els.fileModelSelect.value,
        pcm,
        langs: els.fileLangInput.value.trim(),
        beam: Number(els.beamSelect.value || 4)
      },
      [pcm.buffer]
    );
  } catch (err) {
    toast(String(err?.message || err));
  }
}

// Tabs
document.querySelectorAll(".tab").forEach((btn) => {
  btn.onclick = () => {
    document.querySelectorAll(".tab").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".panel").forEach((p) => p.classList.remove("active"));
    btn.classList.add("active");
    document.getElementById(`tab-${btn.dataset.tab}`).classList.add("active");
  };
});

els.openFullTabBtn.onclick = () => api.tabs.create({ url: api.runtime.getURL("src/app.html") });
els.langBtn.onclick = () => {
  state.uiLang = state.uiLang === "fa" ? "en" : "fa";
  const isFa = state.uiLang === "fa";
  document.documentElement.lang = isFa ? "fa" : "en";
  document.documentElement.dir = isFa ? "rtl" : "ltr";
  document.querySelectorAll("[data-fa]").forEach((el) => {
    el.textContent = isFa ? el.dataset.fa : el.dataset.en;
  });
  renderCatalog();
};

els.micBtn.onclick = toggleMic;
els.clearLiveBtn.onclick = () => {
  state.committedWords = [];
  els.liveCommitted.textContent = "";
  els.livePartial.textContent = "";
};
els.copyLiveBtn.onclick = () => navigator.clipboard.writeText(wordsToText(state.committedWords));
els.insertLiveBtn.onclick = () => insertIntoActivePage(wordsToText(state.committedWords));
els.saveLiveTxtBtn.onclick = () => downloadTxt("minab-live.txt", wordsToText(state.committedWords));

els.fileInput.onchange = (e) => {
  if (e.target.files[0]) transcribeBlob(e.target.files[0]);
};
els.dropzone.ondragover = (e) => e.preventDefault();
els.dropzone.ondrop = (e) => {
  e.preventDefault();
  if (e.dataTransfer.files[0]) transcribeBlob(e.dataTransfer.files[0]);
};

els.copyFileBtn.onclick = () => navigator.clipboard.writeText(els.fileOutput.value || "");
els.insertFileBtn.onclick = () => insertIntoActivePage(els.fileOutput.value || "");
els.saveFileTxtBtn.onclick = () => downloadTxt("minab-file.txt", els.fileOutput.value || "");
els.saveFileSrtBtn.onclick = () => downloadTxt("minab-file.srt", wordsToSrt(state.fileWords));

els.importInput.onchange = async (e) => {
  const file = e.target.files[0];
  if (!file) return;
  const saved = await importLocalModelFile(file);
  toast(`Imported ${saved}`);
  await refreshCatalog();
};

Promise.all([initWorker(), refreshCatalog()]).then(() => {
  if (state.catalog?.models.some((m) => m.id === "fa" && m.installed)) {
    ensureModelLoaded("fa").catch(() => {});
  }
  const params = new URLSearchParams(location.search);
  const mediaUrl = params.get("mediaUrl");
  if (mediaUrl) {
    document.querySelector('[data-tab="file"]').click();
    fetch(mediaUrl)
      .then((r) => r.blob())
      .then(transcribeBlob)
      .catch((e) => toast(`Could not fetch media: ${e.message}`));
  }
});
