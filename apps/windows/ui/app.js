const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;
const ICONS = window.MINAB_ICONS;

const state = {
  i18n: null,
  activeView: "live",
  lastUpdateInfo: null,
  settings: {
    ui_lang: "en",
    theme_mode: "dark",
    accent: "teal",
    font_size: 15,
    persian_normalizer: true,
    default_model: "fa",
    default_quality: 4,
    global_hotkey_enabled: true,
    auto_paste: true,
    shortcut: "Ctrl+Shift+Space",
    shortcut_mode: "hybrid",
    overlay_style: "minimal",
    overlay_position: "bottom",
    paste_method: "ctrl_v",
    append_trailing_space: true,
    auto_submit: false,
    clipboard_restore: true,
    audio_feedback: true,
    audio_volume: 0.45,
    mute_while_recording: false,
    filler_word_removal: false,
    custom_words: [],
    unload_timeout_min: 15,
    close_to_tray: true,
    start_hidden: false,
    autostart: false,
    llm_enabled: false,
    llm_url: "http://localhost:11434/v1/chat/completions",
    llm_api_key: "",
    llm_model: "llama3.2",
    llm_prompt: "Clean up punctuation, grammar, and formatting of this speech transcript without changing its meaning or language. Return only the cleaned text.",
  },
  modelsStatus: null,
  loadedModelId: null,
  isRecording: false,
  globalTriggeredRecording: false,
  isRecordingShortcut: false,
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

// Synthetic audio chime (zero bundled audio files)
function playChime(kind) {
  if (!state.settings.audio_feedback) return;
  const vol = Math.max(0.02, Math.min(1, Number(state.settings.audio_volume ?? 0.45))) * 0.25;
  try {
    const AudioCtx = window.AudioContext || window.webkitAudioContext;
    if (!playChime.ctx) playChime.ctx = new AudioCtx();
    const ctx = playChime.ctx;
    if (ctx.state === "suspended") ctx.resume();
    const now = ctx.currentTime;
    const tone = (freq, startOffset, dur) => {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = "sine";
      osc.frequency.setValueAtTime(freq, now + startOffset);
      gain.gain.setValueAtTime(0.0001, now + startOffset);
      gain.gain.exponentialRampToValueAtTime(vol, now + startOffset + 0.015);
      gain.gain.exponentialRampToValueAtTime(0.0001, now + startOffset + dur);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now + startOffset);
      osc.stop(now + startOffset + dur + 0.02);
    };
    if (kind === "start") {
      tone(587.33, 0, 0.09);
      tone(880, 0.07, 0.12);
    } else if (kind === "cancel") {
      tone(340, 0, 0.11);
      tone(240, 0.09, 0.14);
    } else {
      tone(783.99, 0, 0.08);
      tone(523.25, 0.07, 0.12);
    }
  } catch {}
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

function updateViewTitle() {
  const key = state.activeView === "theme" ? "nav_appearance" : `nav_${state.activeView}`;
  $("viewTitle").textContent = t(key);
}

function applyThemeAndI18n() {
  const entry = getLangEntry(state.settings.ui_lang);
  if (entry) {
    document.documentElement.lang = entry.code;
    // Always keep layout fixed LTR regardless of language; only transcript editors use dir="auto"
    document.documentElement.dir = "ltr";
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
  updateViewTitle();

  // Header quick theme icon + language button flag
  $("quickThemeBtn").innerHTML = resolved === "dark" ? ICONS.sun() : ICONS.moon();
  if (entry) {
    $("quickLangFlag").innerHTML = window.renderFlagSvg(entry.country_code || "US", "sm");
    $("quickLangCode").textContent = entry.code.toUpperCase();
  }

  // Appearance controls
  document.querySelectorAll("#themeModeGroup .seg-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.mode === state.settings.theme_mode);
  });
  document.querySelectorAll("#accentSwatches .swatch").forEach((s) => {
    s.classList.toggle("active", s.dataset.accent === state.settings.accent);
  });
  $("fontSizeRange").value = state.settings.font_size;
  $("fontSizeValLabel").textContent = `${state.settings.font_size} px`;

  // Settings controls
  $("hotkeyToggle").checked = !!state.settings.global_hotkey_enabled;
  $("shortcutRecorderBtn").textContent = state.settings.shortcut || "Ctrl+Shift+Space";
  $("liveShortcutBadge").textContent = `${state.settings.shortcut || "Ctrl+Shift+Space"} · ${state.settings.shortcut_mode}`;
  document.querySelectorAll("#shortcutModeGroup .seg-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.mode === state.settings.shortcut_mode);
  });
  document.querySelectorAll("#overlayStyleGroup .seg-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.style === state.settings.overlay_style);
  });
  document.querySelectorAll("#overlayPosGroup .seg-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.pos === state.settings.overlay_position);
  });
  $("autoPasteToggle").checked = !!state.settings.auto_paste;
  $("pasteMethodSelect").value = state.settings.paste_method || "ctrl_v";
  $("trailingSpaceToggle").checked = !!state.settings.append_trailing_space;
  $("autoSubmitToggle").checked = !!state.settings.auto_submit;
  $("clipboardRestoreToggle").checked = !!state.settings.clipboard_restore;
  $("audioFeedbackToggle").checked = !!state.settings.audio_feedback;
  const volPct = Math.round((state.settings.audio_volume ?? 0.45) * 100);
  $("audioVolumeRange").value = volPct;
  $("volumeValLabel").textContent = `${volPct}%`;
  $("muteWhileRecToggle").checked = !!state.settings.mute_while_recording;
  $("persianNormToggle").checked = !!state.settings.persian_normalizer;
  $("fillerRemovalToggle").checked = !!state.settings.filler_word_removal;
  $("unloadTimeoutSelect").value = String(state.settings.unload_timeout_min ?? 15);
  $("closeToTrayToggle").checked = !!state.settings.close_to_tray;
  $("startHiddenToggle").checked = !!state.settings.start_hidden;
  $("autostartToggle").checked = !!state.settings.autostart;
  $("llmEnabledToggle").checked = !!state.settings.llm_enabled;
  $("llmUrlInput").value = state.settings.llm_url || "";
  $("llmModelInput").value = state.settings.llm_model || "";
  $("llmApiKeyInput").value = state.settings.llm_api_key || "";
  $("llmPromptInput").value = state.settings.llm_prompt || "";

  renderCustomWords();
  renderLangGrid();
  renderFaq();
  renderModels();
  renderUpdateBox();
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

function renderCustomWords() {
  const list = $("customWordsList");
  list.innerHTML = "";
  const rules = state.settings.custom_words || [];
  rules.forEach((rule, idx) => {
    const chip = document.createElement("span");
    chip.className = "word-rule-chip";
    chip.innerHTML = `<span dir="auto">${rule.from}</span> <span class="muted">→</span> <strong dir="auto">${rule.to}</strong>`;
    const del = document.createElement("button");
    del.className = "word-rule-del";
    del.innerHTML = ICONS.x();
    del.onclick = async () => {
      state.settings.custom_words.splice(idx, 1);
      await saveSettings();
      renderCustomWords();
    };
    chip.appendChild(del);
    list.appendChild(chip);
  });
}

function renderLangGrid() {
  const langs = state.i18n?.languages || [];
  const pop = $("langPopover");
  const grid = $("uiLangGrid");
  pop.innerHTML = "";
  grid.innerHTML = "";

  const selectLang = async (code) => {
    state.settings.ui_lang = code;
    pop.classList.add("hidden");
    await saveSettings();
    applyThemeAndI18n();
  };

  for (const l of langs) {
    const flagHtml = window.renderFlagSvg(l.country_code || "US", "sm");

    const pBtn = document.createElement("button");
    pBtn.className = `lang-pop-item ${l.code === state.settings.ui_lang ? "active" : ""}`;
    pBtn.innerHTML = `${flagHtml}<span>${l.name}</span>`;
    pBtn.onclick = () => selectLang(l.code);
    pop.appendChild(pBtn);

    const gBtn = document.createElement("button");
    gBtn.className = `lang-pill ${l.code === state.settings.ui_lang ? "active" : ""}`;
    gBtn.innerHTML = `${flagHtml}<span>${l.name}</span>`;
    gBtn.onclick = () => selectLang(l.code);
    grid.appendChild(gBtn);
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
    const h = document.createElement("h3");
    h.textContent = cat.category;
    card.appendChild(h);
    for (const it of items) {
      const det = document.createElement("details");
      det.className = "faq-item";
      det.open = !!q;
      const sum = document.createElement("summary");
      sum.textContent = it.q;
      const p = document.createElement("p");
      p.textContent = it.a;
      det.append(sum, p);
      card.appendChild(det);
    }
    root.appendChild(card);
  }
}

function renderUpdateBox() {
  const box = $("updateBox");
  const info = state.lastUpdateInfo;
  if (!info) return;
  box.classList.remove("hidden");
  if (info.error) {
    box.textContent = info.error;
  } else if (info.has_update) {
    box.innerHTML = `${t("update_available")} <strong>v${info.latest_version}</strong> — <a href="${info.release_url}" target="_blank">Download</a>`;
  } else {
    box.innerHTML = `${ICONS.check()} <span>${t("update_latest")} (v${info.current_version})</span>`;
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
      opt.textContent = t("model_load_hint");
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

  const strip = $("supportStrip");
  strip.innerHTML = `
    <span class="hint-chip ${state.modelsStatus.vad_installed ? "ok" : ""}">
      ${state.modelsStatus.vad_installed ? ICONS.check() : ""} Silero VAD
    </span>
    <span class="hint-chip ${state.modelsStatus.para_installed ? "ok" : ""}">
      ${state.modelsStatus.para_installed ? ICONS.check() : ""} TinyPar
    </span>
    <span class="hint-chip ${state.modelsStatus.lid_installed ? "ok" : ""}">
      ${state.modelsStatus.lid_installed ? ICONS.check() : ""} TinyLID (78 Langs)
    </span>
  `;
  if (!state.modelsStatus.lid_installed) {
    const b = document.createElement("button");
    b.className = "btn sm";
    b.innerHTML = `${ICONS.download()}<span>${t("btn_download")} TinyLID (3.7 MB)</span>`;
    b.onclick = () => startModelDownload("tinylid");
    strip.appendChild(b);
  } else {
    const d = document.createElement("button");
    d.className = "btn sm danger";
    d.innerHTML = `${ICONS.trash()}<span>${t("btn_delete")} TinyLID</span>`;
    d.onclick = async () => { state.modelsStatus = await invoke("delete_model", { modelId: "tinylid" }); renderModels(); };
    strip.appendChild(d);
  }

  const q = ($("modelSearch").value || "").trim().toLowerCase();
  const grid = $("modelsGrid");
  grid.innerHTML = "";
  for (const m of state.modelsStatus.models) {
    const hay = `${m.id} ${m.name_fa} ${m.name_en} ${m.languages.join(" ")}`.toLowerCase();
    if (q && !hay.includes(q)) continue;
    const isActive = state.loadedModelId === m.id;
    const card = document.createElement("div");
    card.className = `model-card ${isActive ? "active-model" : ""}`;
    const flagsHtml = window.renderModelFlags(m.country_codes);
    card.innerHTML = `
      <div>
        <div class="model-head">
          ${flagsHtml}
          <span class="size-badge">${m.size_mb} MB</span>
        </div>
        <div class="model-title" style="margin-top:6px">${isFa ? m.name_fa : m.name_en}</div>
        <div class="model-langs">${m.id} · ${m.languages.join(", ")}</div>
      </div>
      <div class="model-actions"></div>
    `;
    const bar = card.querySelector(".model-actions");
    if (m.installed) {
      const loadBtn = document.createElement("button");
      loadBtn.className = `btn sm ${isActive ? "ghost" : "primary"}`;
      loadBtn.innerHTML = `${isActive ? ICONS.check() : ICONS.play()}<span>${isActive ? t("btn_active") : t("btn_load")}</span>`;
      loadBtn.onclick = () => loadSelectedModel(m.id);

      const delBtn = document.createElement("button");
      delBtn.className = "btn sm danger";
      delBtn.title = t("btn_delete");
      delBtn.innerHTML = ICONS.trash();
      delBtn.onclick = async () => {
        state.modelsStatus = await invoke("delete_model", { modelId: m.id });
        if (state.loadedModelId === m.id) state.loadedModelId = null;
        updateStatusChip();
        renderModels();
      };
      bar.append(loadBtn, delBtn);
    } else {
      const dlBtn = document.createElement("button");
      dlBtn.className = "btn sm primary";
      dlBtn.innerHTML = `${ICONS.download()}<span>${t("btn_download")}</span>`;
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
  state.settings.default_model = res.model_id;
  saveSettings().catch(() => {});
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

async function postProcess(text, allowLlm = true) {
  if (!text) return "";
  return await invoke("post_process_transcript", { text, allowLlm });
}

async function handleLiveEvents(events) {
  let open = [], tail = [], hasPartial = false;
  for (const ev of events) {
    if (ev.type === "commit") state.sessionCommittedWords.push(...ev.words);
    else if (ev.type === "replace") state.sessionCommittedWords = ev.words.slice();
    else if (ev.type === "partial") { hasPartial = true; open = ev.open || []; tail = ev.tail || []; }
  }
  // Keep fast local post-process during streaming (LLM runs once cleanly on stop)
  const rawSession = wordsToText(state.sessionCommittedWords);
  const sessionText = rawSession ? await postProcess(rawSession, false) : "";
  const combined = [state.sessionStartText, sessionText].filter(Boolean).join("\n");
  $("liveEditor").value = combined;
  const partialStr = hasPartial ? wordsToText([...open, ...tail]) : "";
  if (hasPartial) $("livePartial").textContent = partialStr;

  if (state.isRecording && state.settings.overlay_style === "live") {
    invoke("update_overlay", {
      payload: {
        style: "live",
        position: state.settings.overlay_position || "bottom",
        status: "recording",
        text: partialStr || sessionText.slice(-70),
        lang: $("liveLangInput").value || "",
      },
    }).catch(() => {});
  }
}

async function startDictation(fromHotkey = false) {
  if (state.isRecording) return;
  try {
    let modelId = $("liveModelSelect").value || state.settings.default_model;
    if (!modelId && state.modelsStatus?.models) {
      modelId = state.modelsStatus.models.find((m) => m.installed)?.id || "";
    }
    if (!modelId) throw new Error(t("model_load_hint"));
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
    await invoke("set_dictation_active", { active: true });

    state.isRecording = true;
    playChime("start");
    $("micBtnLabel").textContent = t("btn_stop_mic");
    $("micBtn").classList.add("danger");
    $("micBtn").classList.remove("primary");
    updateStatusChip();

    if (fromHotkey && state.settings.overlay_style !== "none") {
      invoke("show_overlay", {
        payload: {
          style: state.settings.overlay_style || "minimal",
          position: state.settings.overlay_position || "bottom",
          status: "recording",
          text: "",
          lang: langs[0] || $("liveLangInput").value || "",
        },
      }).catch(() => {});
    }
  } catch (err) {
    await invoke("set_dictation_active", { active: false });
    toast(String(err));
  }
}

async function stopDictation(cancelled = false) {
  if (!state.isRecording) return;
  const wasHotkey = state.globalTriggeredRecording;
  try {
    const res = await invoke("stop_live");
    await invoke("set_dictation_active", { active: false });

    if (cancelled) {
      playChime("cancel");
      $("livePartial").textContent = "";
      $("liveEditor").value = state.sessionStartText;
      toast("Dictation cancelled");
      return;
    }

    await handleLiveEvents(res.events || []);
    const rawPhrase = wordsToText(state.sessionCommittedWords);
    const cleaned = rawPhrase ? await postProcess(rawPhrase, true) : "";
    if (cleaned) {
      $("liveEditor").value = [state.sessionStartText, cleaned].filter(Boolean).join("\n");
    }
    state.allLiveWords.push(...state.sessionCommittedWords);
    $("livePartial").textContent = "";
    playChime("stop");

    if (wasHotkey && state.settings.auto_paste && cleaned) {
      if (state.settings.overlay_style !== "none") {
        invoke("update_overlay", {
          payload: {
            style: state.settings.overlay_style,
            position: state.settings.overlay_position || "bottom",
            status: "processing",
            text: cleaned,
            lang: res.lang || "",
          },
        }).catch(() => {});
      }
      await invoke("paste_at_cursor", { text: cleaned });
    }
  } catch (err) {
    toast(String(err));
  } finally {
    state.isRecording = false;
    state.globalTriggeredRecording = false;
    $("micBtnLabel").textContent = t("btn_start_mic");
    $("micBtn").classList.remove("danger");
    $("micBtn").classList.add("primary");
    updateStatusChip();
    invoke("hide_overlay").catch(() => {});
  }
}

async function toggleMic(fromHotkey = false) {
  if (!state.isRecording) await startDictation(fromHotkey);
  else await stopDictation(false);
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
      res.text = await postProcess(res.text, true);
      state.lastFileResult = res;
      combinedTexts.push(files.length > 1 ? `=== ${f.name} ===\n${res.text}` : res.text);
      $("fileEditor").value = combinedTexts.join("\n\n");
      $("fileMetaLabel").textContent = `${res.lang} · ${res.duration_sec.toFixed(1)}s · ${res.elapsed_sec.toFixed(2)}s`;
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
  const split = $("fileSplitCard");
  tl.innerHTML = "";
  const valid = (words || []).filter((w) => w.text && w.text !== "\n" && w.text !== "\n\n");
  if (!valid.length) {
    tl.classList.add("hidden");
    split.classList.add("no-words");
    return;
  }
  tl.classList.remove("hidden");
  split.classList.remove("no-words");
  for (const w of valid) {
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
        <span class="hint-chip">${item.model_id} · ${item.lang} · ${dt}</span>
      </div>
      <p dir="auto">${item.text}</p>
      <div class="action-bar"></div>
    `;
    const bar = card.querySelector(".action-bar:last-child");
    const copyB = document.createElement("button");
    copyB.className = "btn sm";
    copyB.innerHTML = `${ICONS.copy()}<span>${t("btn_copy")}</span>`;
    copyB.onclick = () => { navigator.clipboard.writeText(item.text); toast("Copied"); };

    const delB = document.createElement("button");
    delB.className = "btn sm danger";
    delB.innerHTML = `${ICONS.trash()}<span>${t("btn_delete")}</span>`;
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
    const view = btn.dataset.view;
    state.activeView = view;
    document.querySelectorAll(".nav-item").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".view").forEach((v) => v.classList.remove("active"));
    btn.classList.add("active");
    $(`view-${view}`).classList.add("active");
    updateViewTitle();
    if (view === "history") refreshHistory();
    if (view === "bugs") refreshBugsLog();
  };
});

$("collapseNavBtn").onclick = () => $("sidebar").classList.toggle("collapsed");
$("quickLangBtn").onclick = (e) => {
  e.stopPropagation();
  $("langPopover").classList.toggle("hidden");
};
document.addEventListener("click", (e) => {
  if (!$("langPopover").contains(e.target) && e.target !== $("quickLangBtn")) {
    $("langPopover").classList.add("hidden");
  }
});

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

// Settings bindings
$("hotkeyToggle").onchange = async (e) => { state.settings.global_hotkey_enabled = e.target.checked; await saveSettings(); };

$("shortcutRecorderBtn").onclick = () => {
  if (state.isRecordingShortcut) return;
  state.isRecordingShortcut = true;
  const btn = $("shortcutRecorderBtn");
  btn.classList.add("recording");
  btn.textContent = t("shortcut_listening");

  const onKey = async (ev) => {
    ev.preventDefault();
    ev.stopPropagation();
    if (["Control", "Shift", "Alt", "Meta"].includes(ev.key)) return;
    if (ev.key === "Escape") {
      cleanup();
      applyThemeAndI18n();
      return;
    }
    const parts = [];
    if (ev.ctrlKey) parts.push("Ctrl");
    if (ev.shiftKey) parts.push("Shift");
    if (ev.altKey) parts.push("Alt");
    let keyName = ev.key === " " ? "Space" : ev.key.length === 1 ? ev.key.toUpperCase() : ev.key;
    parts.push(keyName);
    state.settings.shortcut = parts.join("+");
    cleanup();
    await saveSettings();
    applyThemeAndI18n();
    toast(`Shortcut set: ${state.settings.shortcut}`);
  };
  const cleanup = () => {
    state.isRecordingShortcut = false;
    btn.classList.remove("recording");
    window.removeEventListener("keydown", onKey, true);
  };
  window.addEventListener("keydown", onKey, true);
};

document.querySelectorAll("#shortcutModeGroup .seg-btn").forEach((b) => {
  b.onclick = async () => {
    state.settings.shortcut_mode = b.dataset.mode;
    await saveSettings();
    applyThemeAndI18n();
  };
});
document.querySelectorAll("#overlayStyleGroup .seg-btn").forEach((b) => {
  b.onclick = async () => {
    state.settings.overlay_style = b.dataset.style;
    await saveSettings();
    applyThemeAndI18n();
  };
});
document.querySelectorAll("#overlayPosGroup .seg-btn").forEach((b) => {
  b.onclick = async () => {
    state.settings.overlay_position = b.dataset.pos;
    await saveSettings();
    applyThemeAndI18n();
  };
});
$("testOverlayBtn").onclick = async () => {
  const style = state.settings.overlay_style === "none" ? "minimal" : state.settings.overlay_style;
  await invoke("show_overlay", {
    payload: {
      style,
      position: state.settings.overlay_position || "bottom",
      status: "recording",
      text: "Minab Transcribe floating pill preview...",
      lang: $("liveLangInput").value || "fa",
    },
  });
  setTimeout(() => invoke("hide_overlay").catch(() => {}), 2600);
};

$("autoPasteToggle").onchange = async (e) => { state.settings.auto_paste = e.target.checked; await saveSettings(); };
$("pasteMethodSelect").onchange = async (e) => { state.settings.paste_method = e.target.value; await saveSettings(); };
$("trailingSpaceToggle").onchange = async (e) => { state.settings.append_trailing_space = e.target.checked; await saveSettings(); };
$("autoSubmitToggle").onchange = async (e) => { state.settings.auto_submit = e.target.checked; await saveSettings(); };
$("clipboardRestoreToggle").onchange = async (e) => { state.settings.clipboard_restore = e.target.checked; await saveSettings(); };
$("audioFeedbackToggle").onchange = async (e) => { state.settings.audio_feedback = e.target.checked; await saveSettings(); };
$("audioVolumeRange").oninput = async (e) => {
  state.settings.audio_volume = Number(e.target.value) / 100;
  $("volumeValLabel").textContent = `${e.target.value}%`;
  await saveSettings();
};
$("muteWhileRecToggle").onchange = async (e) => { state.settings.mute_while_recording = e.target.checked; await saveSettings(); };
$("persianNormToggle").onchange = async (e) => { state.settings.persian_normalizer = e.target.checked; await saveSettings(); };
$("fillerRemovalToggle").onchange = async (e) => { state.settings.filler_word_removal = e.target.checked; await saveSettings(); };

$("addCustomWordBtn").onclick = async () => {
  const from = ($("customFromInput").value || "").trim();
  const to = ($("customToInput").value || "").trim();
  if (!from) return;
  state.settings.custom_words = state.settings.custom_words || [];
  state.settings.custom_words.push({ from, to });
  $("customFromInput").value = "";
  $("customToInput").value = "";
  await saveSettings();
  renderCustomWords();
};

$("unloadTimeoutSelect").onchange = async (e) => { state.settings.unload_timeout_min = Number(e.target.value); await saveSettings(); };
$("unloadNowBtn").onclick = async () => {
  await invoke("unload_model");
  state.loadedModelId = null;
  updateStatusChip();
  renderModels();
  toast("Model unloaded from RAM");
};
$("closeToTrayToggle").onchange = async (e) => { state.settings.close_to_tray = e.target.checked; await saveSettings(); };
$("startHiddenToggle").onchange = async (e) => { state.settings.start_hidden = e.target.checked; await saveSettings(); };
$("autostartToggle").onchange = async (e) => { state.settings.autostart = e.target.checked; await saveSettings(); };

const saveLlm = async () => {
  state.settings.llm_enabled = $("llmEnabledToggle").checked;
  state.settings.llm_url = $("llmUrlInput").value.trim();
  state.settings.llm_model = $("llmModelInput").value.trim();
  state.settings.llm_api_key = $("llmApiKeyInput").value;
  state.settings.llm_prompt = $("llmPromptInput").value;
  await saveSettings();
};
$("llmEnabledToggle").onchange = saveLlm;
$("llmUrlInput").onchange = saveLlm;
$("llmModelInput").onchange = saveLlm;
$("llmApiKeyInput").onchange = saveLlm;
$("llmPromptInput").onchange = saveLlm;

// Live & File Actions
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
    state.lastUpdateInfo = await invoke("check_updates");
    renderUpdateBox();
  } catch (err) {
    state.lastUpdateInfo = { error: String(err) };
    renderUpdateBox();
  }
};

// Backend Events
listen("live-events", (ev) => handleLiveEvents(ev.payload || []));
listen("live-error", (ev) => toast(String(ev.payload)));
listen("audio-level", (ev) => { $("audioLevelFill").style.width = `${Math.round((ev.payload || 0) * 100)}%`; });
listen("dictation-start", () => startDictation(true));
listen("dictation-stop", () => stopDictation(false));
listen("dictation-cancel", () => stopDictation(true));
listen("dictation-toggle", () => toggleMic(true));
listen("model-unloaded", () => {
  state.loadedModelId = null;
  updateStatusChip();
  renderModels();
});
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
  window.mountStaticIcons();
  const [i18nRes, settingsRes] = await Promise.all([
    fetch("data/i18n-catalog.json").then((r) => r.json()),
    invoke("get_settings"),
  ]);
  state.i18n = i18nRes;
  state.settings = { ...state.settings, ...settingsRes };
  if (!state.settings.ui_lang) state.settings.ui_lang = "en";
  await Promise.all([refreshDevices(), refreshModels(), refreshHistory()]);
  applyThemeAndI18n();
  if (state.modelsStatus?.models?.some((m) => m.id === state.settings.default_model && m.installed)) {
    loadSelectedModel(state.settings.default_model).catch(() => {});
  }
}

boot();
