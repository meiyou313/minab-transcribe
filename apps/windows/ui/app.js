const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;

const state = {
  i18n: null,
  settings: {
    ui_lang: "fa",
    theme_mode: "dark",
    accent: "teal",
    font_size: 15,
    persian_normalizer: true,
    default_model: "fa",
    default_quality: 4,
    global_hotkey_enabled: true,
    auto_paste: true,
  },
  modelsStatus: null,
  loadedModelId: null,
  isRecording: false,
  globalTriggeredRecording: false,
  sessionStartText: "",
  sessionCommittedWords: [],
  allLiveWords: [],
  lastFileResult: null,
  history: [],
  fileAudioUrl: null,
};

const $ = (id) => document.getElementById(id);

function toast(msg) {
  const el = $("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(toast._t);
  toast._t = setTimeout(() => el.classList.add("hidden"), 3000);
}

function wordsToText(words) {
  let out = "";
  for (const w of words) {
    if (!w.text) continue;
    if (w.text === "\n" || w.text === "\n\n") { out += w.text; continue; }
    if (!w.join && out && !out.endsWith("\n")) out += " ";
    out += w.text;
  }
  return out.trim();
}

function fmtTime(sec, sep = ",") {
  const msTotal = Math.round(Math.max(0, sec) * 1000);
  const h = String(Math.floor(msTotal / 3600000)).padStart(2, "0");
  const m = String(Math.floor((msTotal % 3600000) / 60000)).padStart(2, "0");
  const s = String(Math.floor((msTotal % 60000) / 1000)).padStart(2, "0");
  const ms = String(msTotal % 1000).padStart(3, "0");
  return `${h}:${m}:${s}${sep}${ms}`;
}

function wordsToCaptions(words, vtt = false) {
  const cues = [];
  let cur = [], len = 0;
  const flush = () => {
    if (!cur.length) return;
    cues.push([cur[0].start, Math.max(cur[cur.length - 1].end, cur[0].start + 0.25), wordsToText(cur)]);
    cur = []; len = 0;
  };
  for (const w of words) {
    if (w.text === "\n" || w.text === "\n\n") { flush(); continue; }
    if (cur.length && (w.start - cur[cur.length - 1].end > 1.2 || len >= 54 || cur.length >= 10)) flush();
    len += w.text.length + 1;
    cur.push(w);
    if (/[.؟?!]$/.test(w.text)) flush();
  }
  flush();
  const sep = vtt ? "." : ",";
  const body = cues.map((c, i) => (vtt ? "" : `${i + 1}\n`) + `${fmtTime(c[0], sep)} --> ${fmtTime(c[1], sep)}\n${c[2]}\n`).join("\n");
  return vtt ? `WEBVTT\n\n${body}` : body;
}

function downloadText(name, text) {
  const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url; a.download = name; a.click();
  URL.revokeObjectURL(url);
}

function getLangEntry(code) {
  const langs = state.i18n?.languages || [];
  return langs.find((l) => l.code === code) || langs.find((l) => l.code === "en") || langs[0];
}

function t(key) {
  const cur = getLangEntry(state.settings.ui_lang);
  const en = getLangEntry("en");
  return cur?.strings?.[key] || en?.strings?.[key] || key;
}

function applyThemeAndI18n() {
  const entry = getLangEntry(state.settings.ui_lang);
  if (entry) {
    document.documentElement.lang = entry.code;
    document.documentElement.dir = entry.dir;
    document.documentElement.style.setProperty("--font-ui", entry.font);
  }
  const sysDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const resolved = state.settings.theme_mode === "system" ? (sysDark ? "dark" : "light") : state.settings.theme_mode;
  document.documentElement.dataset.theme = resolved;
  document.documentElement.dataset.accent = state.settings.accent;
  document.documentElement.style.setProperty("--editor-size", `${state.settings.font_size}px`);

  document.querySelectorAll("[data-i18n]").forEach((el) => {
    el.textContent = t(el.dataset.i18n);
  });

  document.querySelectorAll("#themeModeGroup .seg-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.mode === state.settings.theme_mode);
  });
  document.querySelectorAll("#accentSwatches .swatch").forEach((s) => {
    s.classList.toggle("active", s.dataset.accent === state.settings.accent);
  });
  $("fontSizeRange").value = state.settings.font_size;
  $("persianNormToggle").checked = state.settings.persian_normalizer;
  $("hotkeyToggle").checked = state.settings.global_hotkey_enabled;
  $("autoPasteToggle").checked = state.settings.auto_paste;
  $("quickLangSelect").value = state.settings.ui_lang;

  renderLangGrid();
  renderFaq();
  renderModels();
  updateStatusChip();
}

async function saveSettings() {
  await invoke("save_settings", { settings: state.settings });
}

function updateStatusChip() {
  const dot = $("statusChip").querySelector(".dot");
  dot.className = "dot " + (state.isRecording ? "rec" : state.loadedModelId ? "ready" : "offline");
  $("statusText").textContent = state.isRecording
    ? t("status_rec")
    : state.loadedModelId
      ? `${t("status_ready")}: ${state.loadedModelId}`
      : t("status_offline");
}

function renderLangGrid() {
  const langs = state.i18n?.languages || [];
  const quick = $("quickLangSelect");
  if (!quick.options.length) {
    for (const l of langs) {
      const opt = document.createElement("option");
      opt.value = l.code;
      opt.textContent = `${l.flag} ${l.name}`;
      quick.appendChild(opt);
    }
  }
  quick.value = state.settings.ui_lang;

  const grid = $("uiLangGrid");
  grid.innerHTML = "";
  for (const l of langs) {
    const btn = document.createElement("button");
    btn.className = `lang-pill ${l.code === state.settings.ui_lang ? "active" : ""}`;
    btn.textContent = `${l.flag} ${l.name}`;
    btn.onclick = async () => {
      state.settings.ui_lang = l.code;
      await saveSettings();
      applyThemeAndI18n();
    };
    grid.appendChild(btn);
  }
}

function renderFaq() {
  const q = ($("faqSearch").value || "").trim().toLowerCase();
  const entry = getLangEntry(state.settings.ui_lang);
  const cats = (entry?.faq?.length ? entry.faq : getLangEntry("en")?.faq) || [];
  const root = $("faqContainer");
  root.innerHTML = "";
  for (const cat of cats) {
    const items = cat.items.filter((i) => !q || i.q.toLowerCase().includes(q) || i.a.toLowerCase().includes(q));
    if (!items.length) continue;
    const card = document.createElement("div");
    card.className = "card faq-cat";
    card.innerHTML = `<h3>${cat.category}</h3>`;
    for (const it of items) {
      const det = document.createElement("details");
      det.className = "faq-item";
      det.open = !!q;
      det.innerHTML = `<summary>${it.q}</summary><p>${it.a}</p>`;
      card.appendChild(det);
    }
    root.appendChild(card);
  }
}

async function refreshDevices() {
  const devices = await invoke("list_audio_devices");
  const sel = $("liveDeviceSelect");
  sel.innerHTML = "";
  for (const d of devices) {
    if (d.kind === "mic") {
      const opt = document.createElement("option");
      opt.value = d.name;
      opt.textContent = d.name;
      sel.appendChild(opt);
    }
  }
}

async function refreshModels() {
  state.modelsStatus = await invoke("get_models_status");
  $("modelsDirLabel").textContent = `${t("models_dir")} ${state.modelsStatus.models_dir}`;
  renderModels();
}

function renderModels() {
  if (!state.modelsStatus) return;
  const isFa = state.settings.ui_lang === "fa";
  const installed = state.modelsStatus.models.filter((m) => m.installed);

  for (const sel of [$("liveModelSelect"), $("fileModelSelect")]) {
    const prev = sel.value;
    sel.innerHTML = "";
    if (!installed.length) {
      const opt = document.createElement("option");
      opt.value = "";
      opt.textContent = isFa ? "مدلی دانلود نشده" : "No model downloaded";
      sel.appendChild(opt);
    } else {
      for (const m of installed) {
        const opt = document.createElement("option");
        opt.value = m.id;
        opt.textContent = `${m.flags || ""} ${m.id} — ${isFa ? m.name_fa : m.name_en}`;
        sel.appendChild(opt);
      }
      if (prev && installed.some((m) => m.id === prev)) sel.value = prev;
    }
  }

  // Support strip
  const strip = $("supportStrip");
  strip.innerHTML = `
    <span class="hint-chip">Silero VAD: ${state.modelsStatus.vad_installed ? "✅" : "⬜"}</span>
    <span class="hint-chip">TinyPar: ${state.modelsStatus.para_installed ? "✅" : "⬜"}</span>
    <span class="hint-chip">TinyLID (78 Langs): ${state.modelsStatus.lid_installed ? "✅" : "⬜"}</span>
  `;
  if (!state.modelsStatus.lid_installed) {
    const b = document.createElement("button");
    b.className = "btn";
    b.textContent = `${t("btn_download")} TinyLID (3.7 MB)`;
    b.onclick = () => startModelDownload("tinylid");
    strip.appendChild(b);
  } else {
    const d = document.createElement("button");
    d.className = "btn danger";
    d.textContent = `${t("btn_delete")} TinyLID`;
    d.onclick = async () => { state.modelsStatus = await invoke("delete_model", { modelId: "tinylid" }); renderModels(); };
    strip.appendChild(d);
  }

  const q = ($("modelSearch").value || "").trim().toLowerCase();
  const grid = $("modelsGrid");
  grid.innerHTML = "";
  for (const m of state.modelsStatus.models) {
    const hay = `${m.id} ${m.name_fa} ${m.name_en} ${m.languages.join(" ")}`.toLowerCase();
    if (q && !hay.includes(q)) continue;
    const card = document.createElement("div");
    card.className = "model-card";
    card.innerHTML = `
      <div>
        <div class="model-title">${m.flags || ""} ${isFa ? m.name_fa : m.name_en}</div>
        <div class="muted">${m.id} • ${m.size_mb} MB • [${m.languages.join(", ")}]</div>
      </div>
      <div class="action-bar"></div>
    `;
    const bar = card.querySelector(".action-bar");
    if (m.installed) {
      const loadBtn = document.createElement("button");
      loadBtn.className = "btn primary";
      loadBtn.textContent = state.loadedModelId === m.id ? t("btn_active") : t("btn_load");
      loadBtn.onclick = () => loadSelectedModel(m.id);

      const delBtn = document.createElement("button");
      delBtn.className = "btn danger";
      delBtn.textContent = t("btn_delete");
      delBtn.onclick = async () => {
        state.modelsStatus = await invoke("delete_model", { modelId: m.id });
        if (state.loadedModelId === m.id) state.loadedModelId = null;
        updateStatusChip();
        renderModels();
      };
      bar.append(loadBtn, delBtn);
    } else {
      const dlBtn = document.createElement("button");
      dlBtn.className = "btn primary";
      dlBtn.textContent = t("btn_download");
      dlBtn.onclick = () => startModelDownload(m.id);
      bar.appendChild(dlBtn);
    }
    grid.appendChild(card);
  }
}

async function startModelDownload(modelId) {
  $("dlProgressCard").classList.remove("hidden");
  try {
    state.modelsStatus = await invoke("download_model", { modelId });
    renderModels();
    if (modelId !== "tinylid") await loadSelectedModel(modelId);
    toast(`${modelId} ready`);
  } catch (err) {
    toast(String(err));
  } finally {
    $("dlProgressCard").classList.add("hidden");
  }
}

async function loadSelectedModel(modelId) {
  if (!modelId) throw new Error("Select or download a model first");
  const res = await invoke("load_model", { modelId });
  state.loadedModelId = res.model_id;
  $("liveModelSelect").value = res.model_id;
  $("fileModelSelect").value = res.model_id;
  if (res.languages.length) {
    const joined = res.languages.join(",");
    $("liveLangInput").value = joined;
    $("fileLangInput").value = joined;
  }
  updateStatusChip();
  renderModels();
  return res;
}

async function maybeNormalize(text) {
  if (!state.settings.persian_normalizer || !text) return text;
  return await invoke("normalize_persian_text", { text });
}

async function handleLiveEvents(events) {
  let open = [], tail = [], hasPartial = false;
  for (const ev of events) {
    if (ev.type === "commit") state.sessionCommittedWords.push(...ev.words);
    else if (ev.type === "replace") state.sessionCommittedWords = ev.words.slice();
    else if (ev.type === "partial") { hasPartial = true; open = ev.open || []; tail = ev.tail || []; }
  }
  const sessionText = await maybeNormalize(wordsToText(state.sessionCommittedWords));
  const combined = [state.sessionStartText, sessionText].filter(Boolean).join("\n");
  $("liveEditor").value = combined;
  if (hasPartial) $("livePartial").textContent = wordsToText([...open, ...tail]);
}

async function toggleMic(fromHotkey = false) {
  if (!state.isRecording) {
    try {
      const modelId = $("liveModelSelect").value;
      if (state.loadedModelId !== modelId) await loadSelectedModel(modelId);
      state.sessionStartText = ($("liveEditor").value || "").trim();
      state.sessionCommittedWords = [];
      state.globalTriggeredRecording = fromHotkey;
      const langs = $("liveLangInput").value.split(",").map((s) => s.trim()).filter(Boolean);
      await invoke("start_live", {
        langs,
        beam: Number($("liveQualitySelect").value || 1),
        sourceMode: $("liveSourceSelect").value,
        deviceName: $("liveDeviceSelect").value || null,
      });
      state.isRecording = true;
      $("micBtn").textContent = t("btn_stop_mic");
      $("micBtn").classList.add("danger");
      $("micBtn").classList.remove("primary");
      updateStatusChip();
    } catch (err) {
      toast(String(err));
    }
  } else {
    try {
      const res = await invoke("stop_live");
      await handleLiveEvents(res.events || []);
      state.allLiveWords.push(...state.sessionCommittedWords);
      $("livePartial").textContent = "";
      if (state.globalTriggeredRecording && state.settings.auto_paste) {
        const phrase = await maybeNormalize(wordsToText(state.sessionCommittedWords));
        if (phrase) await invoke("paste_at_cursor", { text: phrase });
      }
    } catch (err) {
      toast(String(err));
    } finally {
      state.isRecording = false;
      state.globalTriggeredRecording = false;
      $("micBtn").textContent = t("btn_start_mic");
      $("micBtn").classList.remove("danger");
      $("micBtn").classList.add("primary");
      updateStatusChip();
    }
  }
}

async function decodeTo16kMono(file) {
  const arr = await file.arrayBuffer();
  const ctx = new AudioContext();
  try {
    const dec = await ctx.decodeAudioData(arr);
    const len = Math.max(1, Math.ceil(dec.duration * 16000));
    const off = new OfflineAudioContext(1, len, 16000);
    const src = off.createBufferSource();
    src.buffer = dec;
    src.connect(off.destination);
    src.start(0);
    return (await off.startRendering()).getChannelData(0).slice();
  } finally {
    await ctx.close();
  }
}

async function processBatchFiles(fileList) {
  const files = Array.from(fileList || []);
  if (!files.length) return;
  try {
    const modelId = $("fileModelSelect").value;
    if (state.loadedModelId !== modelId) await loadSelectedModel(modelId);

    $("fileProgressCard").classList.remove("hidden");
    $("cancelTranscribeBtn").classList.remove("hidden");

    const combinedTexts = [];
    for (let idx = 0; idx < files.length; idx++) {
      const f = files[idx];
      $("fileQueueLabel").textContent = `(${idx + 1}/${files.length}) ${f.name}`;
      if (state.fileAudioUrl) URL.revokeObjectURL(state.fileAudioUrl);
      state.fileAudioUrl = URL.createObjectURL(f);
      $("syncAudioPlayer").src = state.fileAudioUrl;
      $("syncAudioPlayer").classList.remove("hidden");

      const pcm = await decodeTo16kMono(f);
      const raw = new Uint8Array(pcm.buffer, pcm.byteOffset, pcm.byteLength);
      const res = await invoke("transcribe_pcm", raw, {
        headers: {
          "x-langs": $("fileLangInput").value.trim(),
          "x-beam": $("fileQualitySelect").value,
        },
      });
      res.text = await maybeNormalize(res.text);
      state.lastFileResult = res;
      combinedTexts.push(files.length > 1 ? `=== ${f.name} ===\n${res.text}` : res.text);
      $("fileEditor").value = combinedTexts.join("\n\n");
      $("fileMetaLabel").textContent = `${res.lang} • ${res.duration_sec.toFixed(1)}s • ${res.elapsed_sec.toFixed(2)}s`;
      renderWordTimeline(res.words || []);

      await invoke("add_history", {
        item: {
          id: "",
          created_at: 0,
          source: "file",
          title: f.name,
          model_id: state.loadedModelId || "",
          lang: res.lang,
          duration_sec: res.duration_sec,
          text: res.text,
          srt: res.srt,
          vtt: res.vtt,
        },
      });
      if (res.cancelled) break;
    }
    await refreshHistory();
  } catch (err) {
    toast(String(err));
  } finally {
    $("cancelTranscribeBtn").classList.add("hidden");
  }
}

function renderWordTimeline(words) {
  const tl = $("wordTimeline");
  tl.innerHTML = "";
  for (const w of words) {
    if (!w.text || w.text === "\n" || w.text === "\n\n") continue;
    const chip = document.createElement("button");
    chip.className = "word-chip";
    chip.textContent = w.text;
    chip.title = `${w.start.toFixed(2)}s`;
    chip.onclick = () => {
      const player = $("syncAudioPlayer");
      player.currentTime = w.start;
      player.play();
    };
    tl.appendChild(chip);
  }
}

async function refreshHistory() {
  state.history = await invoke("get_history");
  renderHistory();
}

function renderHistory() {
  const q = ($("historySearch").value || "").trim().toLowerCase();
  const list = $("historyList");
  list.innerHTML = "";
  const filtered = state.history.filter((h) => !q || h.title.toLowerCase().includes(q) || h.text.toLowerCase().includes(q));
  if (!filtered.length) {
    list.innerHTML = `<div class="card setting-card muted">${t("no_history")}</div>`;
    return;
  }
  for (const item of filtered) {
    const card = document.createElement("div");
    card.className = "card setting-card";
    const dt = new Date(item.created_at * 1000).toLocaleString();
    card.innerHTML = `
      <div class="action-bar">
        <strong>${item.title}</strong>
        <span class="hint-chip">${item.model_id} • ${item.lang} • ${dt}</span>
      </div>
      <p dir="auto">${item.text}</p>
      <div class="action-bar"></div>
    `;
    const bar = card.querySelector(".action-bar:last-child");
    const copyB = document.createElement("button");
    copyB.className = "btn"; copyB.textContent = t("btn_copy");
    copyB.onclick = () => navigator.clipboard.writeText(item.text);

    const delB = document.createElement("button");
    delB.className = "btn danger"; delB.textContent = t("btn_delete");
    delB.onclick = async () => {
      state.history = await invoke("delete_history_item", { id: item.id });
      renderHistory();
    };
    bar.append(copyB, delB);
    list.appendChild(card);
  }
}

async function refreshBugsLog() {
  $("bugsLogBox").textContent = await invoke("get_bugs_log");
}

// Navigation & UI events
document.querySelectorAll(".nav-item").forEach((btn) => {
  btn.onclick = () => {
    document.querySelectorAll(".nav-item").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".view").forEach((v) => v.classList.remove("active"));
    btn.classList.add("active");
    $(`view-${btn.dataset.view}`).classList.add("active");
    $("viewTitle").textContent = t(`nav_${btn.dataset.view}`);
    if (btn.dataset.view === "history") refreshHistory();
    if (btn.dataset.view === "bugs") refreshBugsLog();
  };
});

$("collapseNavBtn").onclick = () => $("sidebar").classList.toggle("collapsed");
$("quickLangSelect").onchange = async (e) => {
  state.settings.ui_lang = e.target.value;
  await saveSettings();
  applyThemeAndI18n();
};
$("quickThemeBtn").onclick = async () => {
  state.settings.theme_mode = state.settings.theme_mode === "dark" ? "light" : "dark";
  await saveSettings();
  applyThemeAndI18n();
};

document.querySelectorAll("#themeModeGroup .seg-btn").forEach((b) => {
  b.onclick = async () => {
    state.settings.theme_mode = b.dataset.mode;
    await saveSettings();
    applyThemeAndI18n();
  };
});
document.querySelectorAll("#accentSwatches .swatch").forEach((s) => {
  s.onclick = async () => {
    state.settings.accent = s.dataset.accent;
    await saveSettings();
    applyThemeAndI18n();
  };
});
$("fontSizeRange").oninput = async (e) => {
  state.settings.font_size = Number(e.target.value);
  applyThemeAndI18n();
  await saveSettings();
};
$("persianNormToggle").onchange = async (e) => { state.settings.persian_normalizer = e.target.checked; await saveSettings(); };
$("hotkeyToggle").onchange = async (e) => { state.settings.global_hotkey_enabled = e.target.checked; await saveSettings(); };
$("autoPasteToggle").onchange = async (e) => { state.settings.auto_paste = e.target.checked; await saveSettings(); };

$("micBtn").onclick = () => toggleMic(false);
$("clearLiveBtn").onclick = () => {
  state.sessionStartText = "";
  state.sessionCommittedWords = [];
  state.allLiveWords = [];
  $("liveEditor").value = "";
  $("livePartial").textContent = "";
};
$("copyLiveBtn").onclick = () => { navigator.clipboard.writeText($("liveEditor").value); toast("Copied"); };
$("saveLiveHistoryBtn").onclick = async () => {
  const txt = $("liveEditor").value.trim();
  if (!txt) return;
  await invoke("add_history", {
    item: {
      id: "", created_at: 0, source: "live", title: "Live Dictation",
      model_id: state.loadedModelId || "", lang: $("liveLangInput").value,
      duration_sec: 0, text: txt,
      srt: wordsToCaptions(state.allLiveWords, false),
      vtt: wordsToCaptions(state.allLiveWords, true),
    },
  });
  toast("Saved to history");
};
$("exportLiveTxtBtn").onclick = () => downloadText("minab-live.txt", $("liveEditor").value);
$("exportLiveSrtBtn").onclick = () => downloadText("minab-live.srt", wordsToCaptions(state.allLiveWords, false));
$("exportLiveVttBtn").onclick = () => downloadText("minab-live.vtt", wordsToCaptions(state.allLiveWords, true));

$("dropzone").onclick = () => $("fileInput").click();
$("fileInput").onchange = (e) => processBatchFiles(e.target.files);
$("dropzone").ondragover = (e) => { e.preventDefault(); $("dropzone").classList.add("dragover"); };
$("dropzone").ondragleave = () => $("dropzone").classList.remove("dragover");
$("dropzone").ondrop = (e) => { e.preventDefault(); $("dropzone").classList.remove("dragover"); processBatchFiles(e.dataTransfer.files); };
$("cancelTranscribeBtn").onclick = () => invoke("cancel_transcribe");
$("autoLidBtn").onclick = async () => {
  const files = $("fileInput").files;
  if (!files?.length) return toast("Select an audio file first");
  try {
    const pcm = await decodeTo16kMono(files[0]);
    const raw = new Uint8Array(pcm.buffer, pcm.byteOffset, pcm.byteLength);
    const guesses = await invoke("identify_language", raw);
    if (guesses?.length) {
      $("fileLangInput").value = guesses[0].lang;
      toast(guesses.map((g) => `${g.lang}: ${(g.probability * 100).toFixed(0)}%`).join(" | "));
    }
  } catch (err) {
    toast(String(err));
  }
};

$("copyFileBtn").onclick = () => { navigator.clipboard.writeText($("fileEditor").value); toast("Copied"); };
$("exportFileTxtBtn").onclick = () => downloadText("minab-transcript.txt", $("fileEditor").value);
$("exportFileSrtBtn").onclick = () => downloadText("minab-transcript.srt", state.lastFileResult?.srt || "");
$("exportFileVttBtn").onclick = () => downloadText("minab-transcript.vtt", state.lastFileResult?.vtt || "");
$("exportFileJsonBtn").onclick = () => downloadText("minab-transcript.json", JSON.stringify(state.lastFileResult || {}, null, 2));

$("modelSearch").oninput = renderModels;
$("historySearch").oninput = renderHistory;
$("faqSearch").oninput = renderFaq;
$("clearHistoryBtn").onclick = async () => { await invoke("clear_history"); await refreshHistory(); };
$("cancelDownloadBtn").onclick = () => invoke("cancel_download");
$("importModelInput").onchange = async (e) => {
  const f = e.target.files[0];
  if (!f) return;
  const buf = new Uint8Array(await f.arrayBuffer());
  const saved = await invoke("import_local_model", buf, { headers: { "x-filename": f.name } });
  toast(`Imported: ${saved}`);
  await refreshModels();
};

$("downloadLogBtn").onclick = () => downloadText("minab-bugs.log", $("bugsLogBox").textContent);
$("copyLogBtn").onclick = () => { navigator.clipboard.writeText($("bugsLogBox").textContent); toast("Copied"); };
$("clearLogBtn").onclick = async () => { await invoke("clear_bugs_log"); await refreshBugsLog(); };

$("checkUpdateBtn").onclick = async () => {
  const box = $("updateBox");
  box.classList.remove("hidden");
  box.textContent = t("update_checking");
  try {
    const info = await invoke("check_updates");
    box.innerHTML = info.has_update
      ? `${t("update_available")} <strong>v${info.latest_version}</strong> — <a href="${info.release_url}" target="_blank">Download ↗</a>`
      : `✅ ${t("update_latest")} (v${info.current_version})`;
  } catch (err) {
    box.textContent = String(err);
  }
};

listen("live-events", (ev) => handleLiveEvents(ev.payload || []));
listen("live-error", (ev) => toast(String(ev.payload)));
listen("audio-level", (ev) => { $("audioLevelFill").style.width = `${Math.round((ev.payload || 0) * 100)}%`; });
listen("global-hotkey-triggered", () => toggleMic(true));
listen("hotkey-error", (ev) => invoke("log_client_event", { level: "WARN", component: "hotkey", message: String(ev.payload) }));
listen("transcribe-progress", (ev) => {
  const pct = Math.round((ev.payload.progress || 0) * 100);
  $("fileProgressFill").style.width = `${pct}%`;
  $("fileProgressText").textContent = `${pct}%`;
});
listen("download-progress", (ev) => {
  const { item, downloaded, total } = ev.payload;
  const pct = total > 0 ? Math.round((downloaded / total) * 100) : 0;
  $("dlProgressLabel").textContent = `${item}: ${(downloaded / 1048576).toFixed(1)} MB` + (total ? ` / ${(total / 1048576).toFixed(1)} MB (${pct}%)` : "");
  $("dlProgressFill").style.width = `${pct}%`;
});

async function boot() {
  const [i18nRes, settingsRes] = await Promise.all([
    fetch("data/i18n-catalog.json").then((r) => r.json()),
    invoke("get_settings"),
  ]);
  state.i18n = i18nRes;
  state.settings = { ...state.settings, ...settingsRes };
  await Promise.all([refreshDevices(), refreshModels(), refreshHistory()]);
  applyThemeAndI18n();
  if (state.modelsStatus?.models?.some((m) => m.id === state.settings.default_model && m.installed)) {
    loadSelectedModel(state.settings.default_model).catch(() => {});
  }
}

boot();
