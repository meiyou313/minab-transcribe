const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;

const state = {
  uiLang: "fa",
  modelsStatus: null,
  loadedModelId: null,
  isRecording: false,
  committedWords: [],
  liveText: "",
  lastFileResult: null,
};

const els = {
  langToggleBtn: document.getElementById("langToggleBtn"),
  modelStatusPill: document.getElementById("modelStatusPill"),
  modelStatusText: document.getElementById("modelStatusText"),
  liveModelSelect: document.getElementById("liveModelSelect"),
  fileModelSelect: document.getElementById("fileModelSelect"),
  liveLangInput: document.getElementById("liveLangInput"),
  fileLangInput: document.getElementById("fileLangInput"),
  beamSelect: document.getElementById("beamSelect"),
  micBtn: document.getElementById("micBtn"),
  clearLiveBtn: document.getElementById("clearLiveBtn"),
  liveOutput: document.getElementById("liveOutput"),
  livePartial: document.getElementById("livePartial"),
  copyLiveBtn: document.getElementById("copyLiveBtn"),
  saveLiveTxtBtn: document.getElementById("saveLiveTxtBtn"),
  saveLiveSrtBtn: document.getElementById("saveLiveSrtBtn"),
  dropzone: document.getElementById("dropzone"),
  fileInput: document.getElementById("fileInput"),
  fileInfoText: document.getElementById("fileInfoText"),
  fileProgressWrap: document.getElementById("fileProgressWrap"),
  fileProgressFill: document.getElementById("fileProgressFill"),
  fileProgressLabel: document.getElementById("fileProgressLabel"),
  fileOutput: document.getElementById("fileOutput"),
  fileMetaInfo: document.getElementById("fileMetaInfo"),
  copyFileBtn: document.getElementById("copyFileBtn"),
  saveFileTxtBtn: document.getElementById("saveFileTxtBtn"),
  saveFileSrtBtn: document.getElementById("saveFileSrtBtn"),
  saveFileVttBtn: document.getElementById("saveFileVttBtn"),
  modelsDirLabel: document.getElementById("modelsDirLabel"),
  importModelInput: document.getElementById("importModelInput"),
  refreshModelsBtn: document.getElementById("refreshModelsBtn"),
  downloadBanner: document.getElementById("downloadBanner"),
  downloadBannerText: document.getElementById("downloadBannerText"),
  downloadProgressFill: document.getElementById("downloadProgressFill"),
  modelsGrid: document.getElementById("modelsGrid"),
  toast: document.getElementById("toast"),
};

function showToast(msg) {
  els.toast.textContent = msg;
  els.toast.classList.remove("hidden");
  clearTimeout(showToast._timer);
  showToast._timer = setTimeout(() => els.toast.classList.add("hidden"), 3000);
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

function downloadTextFile(filename, content) {
  const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

function applyUiLang() {
  const isFa = state.uiLang === "fa";
  document.documentElement.lang = isFa ? "fa" : "en";
  document.documentElement.dir = isFa ? "rtl" : "ltr";
  document.querySelectorAll("[data-fa]").forEach((el) => {
    el.textContent = isFa ? el.dataset.fa : el.dataset.en;
  });
  renderModels();
}

function updateStatusPill() {
  const dot = els.modelStatusPill.querySelector(".dot");
  dot.className = "dot " + (state.isRecording ? "rec" : state.loadedModelId ? "ready" : "offline");
  if (state.isRecording) {
    els.modelStatusText.textContent = state.uiLang === "fa" ? "در حال ضبط زنده..." : "Recording live...";
  } else if (state.loadedModelId) {
    els.modelStatusText.textContent =
      state.uiLang === "fa" ? `مدل آماده: ${state.loadedModelId}` : `Ready: ${state.loadedModelId}`;
  } else {
    els.modelStatusText.textContent = state.uiLang === "fa" ? "مدلی بارگذاری نشده" : "No model loaded";
  }
}

async function refreshModels() {
  state.modelsStatus = await invoke("get_models_status");
  els.modelsDirLabel.textContent = state.modelsStatus.models_dir;
  renderModels();
}

function renderModels() {
  if (!state.modelsStatus) return;
  const isFa = state.uiLang === "fa";
  const installed = state.modelsStatus.models.filter((m) => m.installed);

  for (const sel of [els.liveModelSelect, els.fileModelSelect]) {
    const prev = sel.value;
    sel.innerHTML = "";
    if (!installed.length) {
      const opt = document.createElement("option");
      opt.value = "";
      opt.textContent = isFa ? "ابتدا از تب مدل‌ها دانلود کنید" : "Download a model first";
      sel.appendChild(opt);
    } else {
      for (const m of installed) {
        const opt = document.createElement("option");
        opt.value = m.id;
        opt.textContent = `${m.id} — ${isFa ? m.name_fa : m.name_en}`;
        sel.appendChild(opt);
      }
      if (prev && installed.some((m) => m.id === prev)) sel.value = prev;
    }
  }

  els.modelsGrid.innerHTML = "";
  for (const m of state.modelsStatus.models) {
    const card = document.createElement("div");
    card.className = "model-card";
    card.innerHTML = `
      <div class="model-head">
        <div>
          <div class="model-title">${isFa ? m.name_fa : m.name_en}</div>
          <div class="model-meta">${m.id} • ${m.size_mb} MB • [${m.languages.join(", ")}]</div>
        </div>
        <span class="badge ${m.installed ? "installed" : ""}">
          ${m.installed ? (isFa ? "نصب شده" : "Installed") : (isFa ? "آفلاین موجود نیست" : "Not downloaded")}
        </span>
      </div>
      <div class="model-actions"></div>
    `;
    const actions = card.querySelector(".model-actions");

    if (m.installed) {
      const useBtn = document.createElement("button");
      useBtn.className = "btn primary";
      useBtn.textContent = state.loadedModelId === m.id ? (isFa ? "فعال" : "Active") : (isFa ? "بارگذاری" : "Load");
      useBtn.onclick = () => loadSelectedModel(m.id);

      const delBtn = document.createElement("button");
      delBtn.className = "btn danger";
      delBtn.textContent = isFa ? "حذف" : "Delete";
      delBtn.onclick = async () => {
        await invoke("delete_model", { modelId: m.id });
        if (state.loadedModelId === m.id) state.loadedModelId = null;
        updateStatusPill();
        await refreshModels();
      };
      actions.append(useBtn, delBtn);
    } else {
      const dlBtn = document.createElement("button");
      dlBtn.className = "btn primary";
      dlBtn.textContent = isFa ? "دانلود آفلاین" : "Download";
      dlBtn.onclick = async () => {
        dlBtn.disabled = true;
        els.downloadBanner.classList.remove("hidden");
        try {
          state.modelsStatus = await invoke("download_model", { modelId: m.id });
          renderModels();
          await loadSelectedModel(m.id);
          showToast(isFa ? `مدل ${m.id} آماده شد` : `Model ${m.id} ready`);
        } catch (err) {
          showToast(String(err));
        } finally {
          els.downloadBanner.classList.add("hidden");
        }
      };
      actions.appendChild(dlBtn);
    }
    els.modelsGrid.appendChild(card);
  }
}

async function loadSelectedModel(modelId) {
  if (!modelId) throw new Error(state.uiLang === "fa" ? "لطفاً یک مدل نصب‌شده انتخاب کنید." : "Please select an installed model.");
  const res = await invoke("load_model", { modelId });
  state.loadedModelId = res.model_id;
  els.liveModelSelect.value = res.model_id;
  els.fileModelSelect.value = res.model_id;
  if (res.languages.length) {
    const joined = res.languages.join(",");
    els.liveLangInput.value = joined;
    els.fileLangInput.value = joined;
  }
  updateStatusPill();
  renderModels();
  return res;
}

async function ensureModelLoaded(selectEl) {
  const wanted = selectEl.value;
  if (!wanted) throw new Error(state.uiLang === "fa" ? "هیچ مدلی نصب نیست. به تب «مدیریت مدل‌ها» بروید." : "No model installed.");
  if (state.loadedModelId !== wanted) {
    await loadSelectedModel(wanted);
  }
}

function handleLiveEvents(events) {
  let partialOpen = [];
  let partialTail = [];
  let hasPartial = false;

  for (const ev of events) {
    if (ev.type === "commit") {
      state.committedWords.push(...ev.words);
    } else if (ev.type === "replace") {
      state.committedWords = ev.words.slice();
    } else if (ev.type === "partial") {
      hasPartial = true;
      partialOpen = ev.open || [];
      partialTail = ev.tail || [];
    }
  }

  state.liveText = wordsToText(state.committedWords);
  els.liveOutput.textContent = state.liveText || "";
  if (hasPartial) {
    els.livePartial.textContent = wordsToText([...partialOpen, ...partialTail]);
  }
}

async function toggleMic() {
  if (!state.isRecording) {
    try {
      await ensureModelLoaded(els.liveModelSelect);
      const langs = els.liveLangInput.value.split(",").map((s) => s.trim()).filter(Boolean);
      await invoke("start_live", { langs, beam: 4 });
      state.isRecording = true;
      els.micBtn.textContent = state.uiLang === "fa" ? "توقف ضبط" : "Stop Mic";
      els.micBtn.classList.add("danger");
      els.micBtn.classList.remove("primary");
      updateStatusPill();
    } catch (err) {
      showToast(String(err));
    }
  } else {
    try {
      const res = await invoke("stop_live");
      handleLiveEvents(res.events || []);
      els.livePartial.textContent = "";
    } catch (err) {
      showToast(String(err));
    } finally {
      state.isRecording = false;
      els.micBtn.textContent = state.uiLang === "fa" ? "شروع ضبط زنده" : "Start Live Mic";
      els.micBtn.classList.remove("danger");
      els.micBtn.classList.add("primary");
      updateStatusPill();
    }
  }
}

async function decodeTo16kMono(file) {
  const arrayBuf = await file.arrayBuffer();
  const ctx = new AudioContext();
  try {
    const audioBuf = await ctx.decodeAudioData(arrayBuf);
    const length = Math.max(1, Math.ceil(audioBuf.duration * 16000));
    const off = new OfflineAudioContext(1, length, 16000);
    const src = off.createBufferSource();
    src.buffer = audioBuf;
    src.connect(off.destination);
    src.start(0);
    const rendered = await off.startRendering();
    return rendered.getChannelData(0).slice();
  } finally {
    await ctx.close();
  }
}

async function processAudioFile(file) {
  if (!file) return;
  try {
    await ensureModelLoaded(els.fileModelSelect);
    els.fileInfoText.textContent = `${file.name} (${(file.size / 1048576).toFixed(2)} MB)`;
    els.fileProgressWrap.classList.remove("hidden");
    els.fileProgressFill.style.width = "5%";
    els.fileProgressLabel.textContent = state.uiLang === "fa" ? "در حال رمزگشایی صوت..." : "Decoding audio...";

    const pcm = await decodeTo16kMono(file);
    const rawBytes = new Uint8Array(pcm.buffer, pcm.byteOffset, pcm.byteLength);
    const langs = els.fileLangInput.value.trim();
    const beam = els.beamSelect.value;

    const result = await invoke("transcribe_pcm", rawBytes, {
      headers: {
        "x-langs": langs,
        "x-beam": beam,
      },
    });
    state.lastFileResult = result;
    els.fileOutput.value = result.text;
    els.fileMetaInfo.textContent = `${result.lang} • ${result.duration_sec.toFixed(1)}s audio • ${result.elapsed_sec.toFixed(2)}s CPU`;
    els.fileProgressFill.style.width = "100%";
    els.fileProgressLabel.textContent = "100%";
  } catch (err) {
    showToast(String(err));
  }
}

// Tabs
document.querySelectorAll(".tab").forEach((btn) => {
  btn.onclick = () => {
    document.querySelectorAll(".tab").forEach((t) => t.classList.remove("active"));
    document.querySelectorAll(".panel").forEach((p) => p.classList.remove("active"));
    btn.classList.add("active");
    document.getElementById(`tab-${btn.dataset.tab}`).classList.add("active");
  };
});

els.langToggleBtn.onclick = () => {
  state.uiLang = state.uiLang === "fa" ? "en" : "fa";
  applyUiLang();
};

els.micBtn.onclick = toggleMic;
els.clearLiveBtn.onclick = () => {
  state.committedWords = [];
  state.liveText = "";
  els.liveOutput.textContent = "";
  els.livePartial.textContent = "";
};

els.copyLiveBtn.onclick = async () => {
  await navigator.clipboard.writeText(state.liveText || "");
  showToast(state.uiLang === "fa" ? "متن کپی شد" : "Copied");
};
els.saveLiveTxtBtn.onclick = () => downloadTextFile("minab-live.txt", state.liveText || "");
els.saveLiveSrtBtn.onclick = () => downloadTextFile("minab-live.srt", wordsToSrt(state.committedWords));

els.dropzone.onclick = () => els.fileInput.click();
els.fileInput.onchange = (e) => processAudioFile(e.target.files[0]);
els.dropzone.ondragover = (e) => {
  e.preventDefault();
  els.dropzone.classList.add("dragover");
};
els.dropzone.ondragleave = () => els.dropzone.classList.remove("dragover");
els.dropzone.ondrop = (e) => {
  e.preventDefault();
  els.dropzone.classList.remove("dragover");
  processAudioFile(e.dataTransfer.files[0]);
};

els.copyFileBtn.onclick = async () => {
  await navigator.clipboard.writeText(els.fileOutput.value || "");
  showToast(state.uiLang === "fa" ? "متن کپی شد" : "Copied");
};
els.saveFileTxtBtn.onclick = () => downloadTextFile("minab-transcript.txt", els.fileOutput.value || "");
els.saveFileSrtBtn.onclick = () =>
  downloadTextFile("minab-transcript.srt", state.lastFileResult ? state.lastFileResult.srt : "");
els.saveFileVttBtn.onclick = () =>
  downloadTextFile("minab-transcript.vtt", state.lastFileResult ? state.lastFileResult.vtt : "");

els.refreshModelsBtn.onclick = refreshModels;
els.importModelInput.onchange = async (e) => {
  const file = e.target.files[0];
  if (!file) return;
  try {
    const buf = new Uint8Array(await file.arrayBuffer());
    const saved = await invoke("import_local_model", buf, {
      headers: { "x-filename": file.name },
    });
    showToast(`Imported: ${saved}`);
    await refreshModels();
  } catch (err) {
    showToast(String(err));
  }
};

// Tauri backend events
listen("live-events", (ev) => handleLiveEvents(ev.payload || []));
listen("live-error", (ev) => showToast(String(ev.payload)));
listen("transcribe-progress", (ev) => {
  const pct = Math.round((ev.payload.progress || 0) * 100);
  els.fileProgressFill.style.width = `${pct}%`;
  els.fileProgressLabel.textContent = `${pct}%`;
});
listen("download-progress", (ev) => {
  const { item, downloaded, total } = ev.payload;
  const pct = total > 0 ? Math.round((downloaded / total) * 100) : 0;
  els.downloadBannerText.textContent = `${item}: ${(downloaded / 1048576).toFixed(1)} MB` + (total ? ` / ${(total / 1048576).toFixed(1)} MB (${pct}%)` : "");
  els.downloadProgressFill.style.width = `${pct}%`;
});

refreshModels().then(() => {
  if (state.modelsStatus && state.modelsStatus.models.some((m) => m.id === "fa" && m.installed)) {
    loadSelectedModel("fa").catch(() => {});
  }
});
