import {
  cancelActiveDownload,
  downloadModelAndSupport,
  getCatalogStatus,
  importLocalModelFile,
  readLidPayload,
  readModelPayload,
  removeModel
} from "./lib/catalog.js";
import { MINAB_ICONS, mountStaticIcons } from "./lib/icons.js";
import { renderFlagSvg, renderModelFlags } from "./lib/flags.js";

const api = globalThis.browser ?? globalThis.chrome;
const EXT_VERSION = "0.1.2";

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
    filler_word_removal: false,
    custom_words: [],
    append_trailing_space: true,
    audio_feedback: true,
    audio_volume: 0.45,
    llm_enabled: false,
    llm_url: "http://localhost:11434/v1/chat/completions",
    llm_model: "llama3.2",
    llm_api_key: "",
    llm_prompt: "Clean up punctuation and grammar without changing meaning. Return only the cleaned text.",
    default_model: "fa",
    auto_insert: false
  },
  catalog: null,
  history: [],
  logs: [],
  loadedModelId: null,
  isRecording: false,
  sessionStartText: "",
  sessionCommittedWords: [],
  allLiveWords: [],
  fileWords: [],
  fileAudioUrl: null,
  micStream: null,
  audioCtx: null,
  worker: null
};

const $ = (id) => document.getElementById(id);

function logEvent(level, comp, msg) {
  const line = `[${new Date().toISOString()}] [${level}] [${comp}] ${msg}`;
  state.logs.push(line);
  if (state.logs.length > 300) state.logs.shift();
  api.storage.local.set({ minab_logs: state.logs });
}

function toast(msg) {
  const el = $("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(toast._t);
  toast._t = setTimeout(() => el.classList.add("hidden"), 3000);
}

function playChime(kind) {
  if (!state.settings.audio_feedback) return;
  const vol = Math.max(0.02, Math.min(1, Number(state.settings.audio_volume ?? 0.45))) * 0.25;
  try {
    const AudioCtx = window.AudioContext || window.webkitAudioContext;
    if (!playChime.ctx) playChime.ctx = new AudioCtx();
    const ctx = playChime.ctx;
    if (ctx.state === "suspended") ctx.resume();
    const now = ctx.currentTime;
    const tone = (freq, off, dur) => {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = "sine";
      osc.frequency.setValueAtTime(freq, now + off);
      gain.gain.setValueAtTime(0.0001, now + off);
      gain.gain.exponentialRampToValueAtTime(vol, now + off + 0.015);
      gain.gain.exponentialRampToValueAtTime(0.0001, now + off + dur);
      osc.connect(gain); gain.connect(ctx.destination);
      osc.start(now + off); osc.stop(now + off + dur + 0.02);
    };
    if (kind === "start") { tone(587.33, 0, 0.09); tone(880, 0.07, 0.12); }
    else { tone(783.99, 0, 0.08); tone(523.25, 0.07, 0.12); }
  } catch {}
}

function normalizePersian(input) {
  if (!state.settings.persian_normalizer || !input) return input;
  const map = { "ي": "ی", "ى": "ی", "ك": "ک", "ة": "ه", "٠": "۰", "١": "۱", "٢": "۲", "٣": "۳", "٤": "۴", "٥": "۵", "٦": "۶", "٧": "۷", "٨": "۸", "٩": "۹" };
  const unified = input.replace(/[يـىكـة٠-٩]/g, (ch) => map[ch] || ch);
  const tokens = unified.split(" ");
  const out = [];
  const ZWNJ = "\u200C";
  const suffixes = new Set(["ها", "های", "هایی", "تر", "ترین"]);
  for (const tok of tokens) {
    const prev = out[out.length - 1];
    if (prev && (prev === "می" || prev === "نمی") && tok) {
      out[out.length - 1] = prev + ZWNJ + tok;
    } else if (prev && suffixes.has(tok) && /[\u0621-\u06CC]$/.test(prev)) {
      out[out.length - 1] = prev + ZWNJ + tok;
    } else {
      out.push(tok);
    }
  }
  return out.join(" ");
}

function removeFillers(input) {
  if (!state.settings.filler_word_removal || !input) return input;
  const fillers = new Set(["um", "uh", "umm", "uhh", "erm", "er", "اممم", "امم", "آآآ", "آآ", "اِممم", "چیزه"]);
  return input.split("\n").map((line) =>
    line.split(/\s+/).filter((tok) => {
      const clean = tok.replace(/^[,.\?!؟،;:()[\]"']+|[,.\?!؟،;:()[\]"']+$/g, "").toLowerCase();
      return clean && !fillers.has(clean);
    }).join(" ")
  ).join("\n");
}

function applyCustomWords(input) {
  let out = input;
  for (const rule of state.settings.custom_words || []) {
    const from = (rule.from || "").trim();
    if (from) out = out.split(from).join(rule.to || "");
  }
  return out;
}

function postProcessLocal(input) {
  return applyCustomWords(removeFillers(normalizePersian(input)));
}

async function postProcessFinal(input) {
  const local = postProcessLocal(input);
  if (!state.settings.llm_enabled || !local.trim() || !state.settings.llm_url?.trim()) return local;
  try {
    const headers = { "Content-Type": "application/json" };
    if (state.settings.llm_api_key?.trim()) headers.Authorization = `Bearer ${state.settings.llm_api_key.trim()}`;
    const res = await fetch(state.settings.llm_url.trim(), {
      method: "POST",
      headers,
      body: JSON.stringify({
        model: state.settings.llm_model || "llama3.2",
        messages: [
          { role: "system", content: state.settings.llm_prompt || "" },
          { role: "user", content: local }
        ],
        temperature: 0.2,
        stream: false
      })
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const j = await res.json();
    const cleaned = (j?.choices?.[0]?.message?.content || j?.message?.content || j?.response || "").trim();
    return cleaned || local;
  } catch (err) {
    logEvent("WARN", "llm", `Fallback to local text: ${err?.message || err}`);
    return local;
  }
}

function wordsToText(words) {
  let out = "";
  for (const w of words) {
    if (!w.text) continue;
    if (w.text === "\n" || w.text === "\n\n") { out += w.text; continue; }
    if (!w.join && out && !out.endsWith("\n")) out += " ";
    out += w.text;
  }
  return postProcessLocal(out.trim());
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
    len += w.text.length + 1; cur.push(w);
    if (/[.؟?!]$/.test(w.text)) flush();
  }
  flush();
  const sep = vtt ? "." : ",";
  const body = cues.map((c, i) => (vtt ? "" : `${i + 1}\n`) + `${fmtTime(c[0], sep)} --> ${fmtTime(c[1], sep)}\n${c[2]}\n`).join("\n");
  return vtt ? `WEBVTT\n\n${body}` : body;
}

function downloadTxt(filename, content) {
  const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a"); a.href = url; a.download = filename; a.click();
  URL.revokeObjectURL(url);
}

function getLangEntry(code) {
  const langs = state.i18n?.languages || [];
  return langs.find((l) => l.code === code) || langs.find((l) => l.code === "en") || langs[0];
}

function t(key) {
  return getLangEntry(state.settings.ui_lang)?.strings?.[key] || getLangEntry("en")?.strings?.[key] || key;
}

function updateViewTitle() {
  const key = state.activeView === "theme" ? "nav_appearance" : `nav_${state.activeView}`;
  $("viewTitle").textContent = t(key);
}

function saveSettings() {
  return api.storage.local.set({ minab_settings: state.settings });
}

function applyThemeAndI18n() {
  const entry = getLangEntry(state.settings.ui_lang);
  if (entry) {
    document.documentElement.lang = entry.code;
    document.documentElement.dir = "ltr";
    document.documentElement.style.setProperty("--font-ui", entry.font);
  }
  const sysDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const theme = state.settings.theme_mode === "system" ? (sysDark ? "dark" : "light") : state.settings.theme_mode;
  document.documentElement.dataset.theme = theme;
  document.documentElement.dataset.accent = state.settings.accent;
  document.documentElement.style.setProperty("--editor-size", `${state.settings.font_size}px`);

  document.querySelectorAll("[data-i18n]").forEach((el) => { el.textContent = t(el.dataset.i18n); });
  updateViewTitle();

  $("quickThemeBtn").innerHTML = theme === "dark" ? MINAB_ICONS.sun() : MINAB_ICONS.moon();
  if (entry) {
    $("quickLangFlag").innerHTML = renderFlagSvg(entry.country_code || "US", "sm");
    $("quickLangCode").textContent = entry.code.toUpperCase();
  }

  document.querySelectorAll("#themeModeGroup .seg-btn").forEach((b) => b.classList.toggle("active", b.dataset.mode === state.settings.theme_mode));
  document.querySelectorAll("#accentSwatches .swatch").forEach((s) => s.classList.toggle("active", s.dataset.accent === state.settings.accent));
  $("fontSizeRange").value = state.settings.font_size;
  $("fontSizeValLabel").textContent = `${state.settings.font_size} px`;

  $("autoInsertLiveToggle").checked = !!state.settings.auto_insert;
  $("trailingSpaceToggle").checked = !!state.settings.append_trailing_space;
  $("audioFeedbackToggle").checked = !!state.settings.audio_feedback;
  const volPct = Math.round((state.settings.audio_volume ?? 0.45) * 100);
  $("audioVolumeRange").value = volPct;
  $("volumeValLabel").textContent = `${volPct}%`;
  $("persianNormToggle").checked = !!state.settings.persian_normalizer;
  $("fillerRemovalToggle").checked = !!state.settings.filler_word_removal;
  $("llmEnabledToggle").checked = !!state.settings.llm_enabled;
  $("llmUrlInput").value = state.settings.llm_url || "";
  $("llmModelInput").value = state.settings.llm_model || "";
  $("llmApiKeyInput").value = state.settings.llm_api_key || "";
  $("llmPromptInput").value = state.settings.llm_prompt || "";

  renderCustomWords();
  renderLangGrid();
  renderFaq();
  renderCatalog();
  renderUpdateBox();
  updateStatusChip();
}

function updateStatusChip() {
  const dot = $("statusChip").querySelector(".dot");
  dot.className = "dot " + (state.isRecording ? "rec" : state.loadedModelId ? "ready" : "offline");
  $("statusText").textContent = state.isRecording ? t("status_rec") : state.loadedModelId ? `${t("status_ready")}: ${state.loadedModelId}` : "WASM Ready";
}

function renderCustomWords() {
  const list = $("customWordsList");
  list.innerHTML = "";
  (state.settings.custom_words || []).forEach((rule, idx) => {
    const chip = document.createElement("span");
    chip.className = "word-rule-chip";
    chip.innerHTML = `<span dir="auto">${rule.from}</span><span class="muted">→</span><strong dir="auto">${rule.to}</strong>`;
    const del = document.createElement("button");
    del.className = "word-rule-del";
    del.innerHTML = MINAB_ICONS.x();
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
  pop.innerHTML = ""; grid.innerHTML = "";
  const selectLang = async (code) => {
    state.settings.ui_lang = code;
    pop.classList.add("hidden");
    await saveSettings();
    applyThemeAndI18n();
  };
  for (const l of langs) {
    const flagHtml = renderFlagSvg(l.country_code || "US", "sm");
    const p = document.createElement("button");
    p.className = `lang-pop-item ${l.code === state.settings.ui_lang ? "active" : ""}`;
    p.innerHTML = `${flagHtml}<span>${l.name}</span>`;
    p.onclick = () => selectLang(l.code);
    pop.appendChild(p);

    const b = document.createElement("button");
    b.className = `lang-pill ${l.code === state.settings.ui_lang ? "active" : ""}`;
    b.innerHTML = `${flagHtml}<span>${l.name}</span>`;
    b.onclick = () => selectLang(l.code);
    grid.appendChild(b);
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
    const h = document.createElement("h3"); h.textContent = cat.category;
    card.appendChild(h);
    for (const it of items) {
      const d = document.createElement("details");
      d.className = "faq-item"; d.open = !!q;
      const s = document.createElement("summary"); s.textContent = it.q;
      const p = document.createElement("p"); p.textContent = it.a;
      d.append(s, p);
      card.appendChild(d);
    }
    root.appendChild(card);
  }
}

function renderUpdateBox() {
  const box = $("updateBox");
  const info = state.lastUpdateInfo;
  if (!info) return;
  box.classList.remove("hidden");
  if (info.error) box.textContent = info.error;
  else if (info.hasUpdate) box.innerHTML = `${t("update_available")} <strong>v${info.latest}</strong> — <a href="${info.url}" target="_blank">Download</a>`;
  else box.innerHTML = `${MINAB_ICONS.check()} <span>${t("update_latest")} (v${EXT_VERSION})</span>`;
}

async function insertIntoActivePage(text) {
  if (!text) return;
  const finalTxt = state.settings.append_trailing_space && !/\s$/.test(text) ? `${text} ` : text;
  const res = await api.runtime.sendMessage({ type: "INSERT_TEXT_ACTIVE_TAB", text: finalTxt });
  if (res?.ok) toast("Inserted into webpage");
  else toast(res?.error || "Click inside a webpage input first");
}

async function addHistoryEntry(entry) {
  state.history.unshift({ id: `${Date.now()}`, created_at: Date.now(), ...entry });
  if (state.history.length > 200) state.history.length = 200;
  await api.storage.local.set({ minab_history: state.history });
  renderHistory();
}

function renderHistory() {
  const q = ($("historySearch").value || "").trim().toLowerCase();
  const root = $("historyList");
  root.innerHTML = "";
  const list = state.history.filter((h) => !q || h.title.toLowerCase().includes(q) || h.text.toLowerCase().includes(q));
  if (!list.length) { root.innerHTML = `<div class="card setting-card muted">${t("no_history")}</div>`; return; }
  for (const item of list) {
    const card = document.createElement("div");
    card.className = "card setting-card";
    card.innerHTML = `
      <div class="action-bar"><strong>${item.title}</strong><span class="hint-chip">${item.model_id} · ${new Date(item.created_at).toLocaleString()}</span></div>
      <p dir="auto">${item.text}</p>
      <div class="action-bar"></div>
    `;
    const bar = card.querySelector(".action-bar:last-child");
    const cBtn = document.createElement("button"); cBtn.className = "btn sm"; cBtn.innerHTML = `${MINAB_ICONS.copy()}<span>${t("btn_copy")}</span>`;
    cBtn.onclick = () => { navigator.clipboard.writeText(item.text); toast("Copied"); };
    const dBtn = document.createElement("button"); dBtn.className = "btn sm danger"; dBtn.innerHTML = `${MINAB_ICONS.trash()}<span>${t("btn_delete")}</span>`;
    dBtn.onclick = async () => {
      state.history = state.history.filter((x) => x.id !== item.id);
      await api.storage.local.set({ minab_history: state.history });
      renderHistory();
    };
    bar.append(cBtn, dBtn);
    root.appendChild(card);
  }
}

async function initWorker() {
  state.worker = new Worker(api.runtime.getURL("src/worker/asr-worker.js"));
  const ready = new Promise((resolve, reject) => {
    state.worker.onmessage = async (e) => {
      const m = e.data;
      if (m.type === "wasm_ready") {
        logEvent("INFO", "wasm", `Initialized v${m.version}`);
        updateStatusChip();
        resolve();
      } else if (m.type === "model_loaded") {
        state.loadedModelId = m.modelId;
        if (m.langs?.length) {
          $("liveLangInput").value = m.langs.join(",");
          $("fileLangInput").value = m.langs.join(",");
        }
        renderCatalog();
        updateStatusChip();
        state._loadResolve?.();
      } else if (m.type === "events" || m.type === "session_finished") {
        handleLiveEvents(m.ev || []);
        if (m.type === "session_finished") {
          $("livePartial").textContent = "";
          playChime("stop");
          const raw = wordsToText(state.sessionCommittedWords);
          const cleaned = raw ? await postProcessFinal(raw) : "";
          if (cleaned) $("liveEditor").value = [state.sessionStartText, cleaned].filter(Boolean).join("\n");
          if (state.settings.auto_insert && cleaned) {
            await insertIntoActivePage(cleaned);
          }
        }
      } else if (m.type === "lid_result") {
        state._lidResolve?.(m.guesses || []);
      } else if (m.type === "file_progress") {
        const pct = Math.round((m.progress || 0) * 100);
        $("fileProgressFill").style.width = `${pct}%`;
        $("fileProgressText").textContent = `${pct}%`;
      } else if (m.type === "file_done") {
        state.fileWords = m.words || [];
        const txt = await postProcessFinal(wordsToText(state.fileWords));
        $("fileEditor").value = txt;
        $("fileProgressFill").style.width = "100%";
        $("fileProgressText").textContent = `100% (${m.elapsedSec.toFixed(1)}s)`;
        $("cancelFileBtn").classList.add("hidden");
        renderWordTimeline(state.fileWords);
        state._fileDoneResolve?.({ text: txt, lang: m.lang, durationSec: m.durationSec });
      } else if (m.type === "error") {
        logEvent("ERROR", "worker", m.message);
        toast(m.message);
        state._loadReject?.(new Error(m.message));
        state._lidReject?.(new Error(m.message));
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
  await ready;
}

function handleLiveEvents(events) {
  let open = [], tail = [], hasPartial = false;
  for (const ev of events) {
    if (ev.type === "commit") state.sessionCommittedWords.push(...(ev.words || []));
    else if (ev.type === "replace") state.sessionCommittedWords = (ev.words || []).slice();
    else if (ev.type === "partial") { hasPartial = true; open = ev.open || []; tail = ev.tail || []; }
  }
  const sText = wordsToText(state.sessionCommittedWords);
  $("liveEditor").value = [state.sessionStartText, sText].filter(Boolean).join("\n");
  if (hasPartial) $("livePartial").textContent = wordsToText([...open, ...tail]);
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
    chip.className = "word-chip"; chip.textContent = w.text;
    chip.onclick = () => { const p = $("syncAudioPlayer"); p.currentTime = w.start; p.play(); };
    tl.appendChild(chip);
  }
}

async function ensureModelLoaded(modelId) {
  if (!modelId) throw new Error(t("model_load_hint"));
  if (state.loadedModelId === modelId) return;
  const payload = await readModelPayload(modelId);
  await new Promise((resolve, reject) => {
    state._loadResolve = resolve; state._loadReject = reject;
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
  const isFa = state.settings.ui_lang === "fa";
  const installed = state.catalog.models.filter((m) => m.installed);

  for (const sel of [$("liveModelSelect"), $("fileModelSelect")]) {
    const prev = sel.value;
    sel.innerHTML = "";
    if (!installed.length) {
      const opt = document.createElement("option"); opt.value = "";
      opt.textContent = t("model_load_hint");
      sel.appendChild(opt);
    } else {
      for (const m of installed) {
        const opt = document.createElement("option"); opt.value = m.id;
        opt.textContent = `${m.id} — ${isFa ? m.name_fa : m.name_en}`;
        sel.appendChild(opt);
      }
      if (prev && installed.some((m) => m.id === prev)) sel.value = prev;
    }
  }

  const strip = $("supportStrip");
  strip.innerHTML = `
    <span class="hint-chip ${state.catalog.vadInstalled ? "ok" : ""}">${state.catalog.vadInstalled ? MINAB_ICONS.check() : ""} Silero VAD</span>
    <span class="hint-chip ${state.catalog.paraInstalled ? "ok" : ""}">${state.catalog.paraInstalled ? MINAB_ICONS.check() : ""} TinyPar</span>
    <span class="hint-chip ${state.catalog.lidInstalled ? "ok" : ""}">${state.catalog.lidInstalled ? MINAB_ICONS.check() : ""} TinyLID</span>
  `;
  if (!state.catalog.lidInstalled) {
    const b = document.createElement("button"); b.className = "btn sm"; b.innerHTML = `${MINAB_ICONS.download()}<span>${t("btn_download")} TinyLID (3.7 MB)</span>`;
    b.onclick = () => startDownload("tinylid");
    strip.appendChild(b);
  } else {
    const d = document.createElement("button"); d.className = "btn sm danger"; d.innerHTML = `${MINAB_ICONS.trash()}<span>${t("btn_delete")} TinyLID</span>`;
    d.onclick = async () => { await removeModel("tinylid"); await refreshCatalog(); };
    strip.appendChild(d);
  }

  const q = ($("modelSearch").value || "").trim().toLowerCase();
  const grid = $("modelsGrid");
  grid.innerHTML = "";
  for (const m of state.catalog.models) {
    const hay = `${m.id} ${m.name_fa} ${m.name_en} ${m.languages.join(" ")}`.toLowerCase();
    if (q && !hay.includes(q)) continue;
    const isActive = state.loadedModelId === m.id;
    const card = document.createElement("div");
    card.className = `model-card ${isActive ? "active-model" : ""}`;
    card.innerHTML = `
      <div>
        <div class="model-head">${renderModelFlags(m.country_codes)}<span class="size-badge">${m.size_mb} MB</span></div>
        <div class="model-title" style="margin-top:5px">${isFa ? m.name_fa : m.name_en}</div>
        <div class="model-langs">${m.id} · ${m.languages.join(", ")}</div>
      </div>
      <div class="model-actions"></div>
    `;
    const bar = card.querySelector(".model-actions");
    if (m.installed) {
      const lb = document.createElement("button"); lb.className = `btn sm ${isActive ? "ghost" : "primary"}`;
      lb.innerHTML = `${isActive ? MINAB_ICONS.check() : MINAB_ICONS.play()}<span>${isActive ? t("btn_active") : t("btn_load")}</span>`;
      lb.onclick = () => ensureModelLoaded(m.id).catch((e) => toast(e.message));
      const db = document.createElement("button"); db.className = "btn sm danger"; db.innerHTML = MINAB_ICONS.trash();
      db.onclick = async () => { await removeModel(m.id); if (state.loadedModelId === m.id) state.loadedModelId = null; await refreshCatalog(); };
      bar.append(lb, db);
    } else {
      const dl = document.createElement("button"); dl.className = "btn sm primary"; dl.innerHTML = `${MINAB_ICONS.download()}<span>${t("btn_download")}</span>`;
      dl.onclick = () => startDownload(m.id);
      bar.appendChild(dl);
    }
    grid.appendChild(card);
  }
}

async function startDownload(modelId) {
  $("dlProgressCard").classList.remove("hidden");
  try {
    await downloadModelAndSupport(modelId, (label, loaded, total) => {
      const pct = total ? Math.round((loaded / total) * 100) : 0;
      $("dlProgressLabel").textContent = `${label}: ${(loaded / 1048576).toFixed(1)} MB`;
      $("dlProgressFill").style.width = `${pct}%`;
    });
    await refreshCatalog();
    if (modelId !== "tinylid") await ensureModelLoaded(modelId);
  } catch (err) {
    toast(String(err?.message || err));
  } finally {
    $("dlProgressCard").classList.add("hidden");
  }
}

async function acquireAudioStream() {
  if ($("liveSourceSelect").value === "tab") {
    if (api.tabCapture?.capture) {
      const stream = await new Promise((resolve, reject) => {
        api.tabCapture.capture({ audio: true, video: false }, (s) => {
          if (s) resolve(s); else reject(new Error(api.runtime.lastError?.message || "Tab capture failed"));
        });
      });
      return stream;
    }
    return await navigator.mediaDevices.getDisplayMedia({ audio: true, video: true });
  }
  return await navigator.mediaDevices.getUserMedia({ audio: true });
}

async function toggleMic() {
  if (!state.isRecording) {
    try {
      await ensureModelLoaded($("liveModelSelect").value);
      state.sessionStartText = ($("liveEditor").value || "").trim();
      state.sessionCommittedWords = [];
      const stream = await acquireAudioStream();
      const ctx = new AudioContext();
      await ctx.audioWorklet.addModule(api.runtime.getURL("src/audio/pcm-worklet.js"));
      const src = ctx.createMediaStreamSource(stream);
      const node = new AudioWorkletNode(ctx, "minab-pcm-worklet");
      node.port.onmessage = (ev) => {
        const pcm = ev.data;
        let sum = 0; for (let i = 0; i < pcm.length; i++) sum += pcm[i] * pcm[i];
        $("audioLevelFill").style.width = `${Math.min(100, Math.round(Math.sqrt(sum / pcm.length) * 500))}%`;
        state.worker.postMessage({ type: "push", pcm }, [pcm.buffer]);
      };
      src.connect(node);
      state.worker.postMessage({
        type: "start_session",
        modelId: $("liveModelSelect").value,
        langs: $("liveLangInput").value.trim(),
        beam: Number($("liveQualitySelect").value || 1)
      });
      state.micStream = stream; state.audioCtx = ctx; state.isRecording = true;
      playChime("start");
      $("micBtnLabel").textContent = t("btn_stop_mic");
      $("micBtn").classList.add("danger"); $("micBtn").classList.remove("primary");
      updateStatusChip();
    } catch (err) {
      logEvent("ERROR", "mic", String(err?.message || err));
      toast(String(err?.message || err));
    }
  } else {
    state.micStream?.getTracks().forEach((tr) => tr.stop());
    await state.audioCtx?.close();
    state.micStream = null; state.audioCtx = null; state.isRecording = false;
    $("audioLevelFill").style.width = "0%";
    state.worker.postMessage({ type: "finish_session" });
    state.allLiveWords.push(...state.sessionCommittedWords);
    $("micBtnLabel").textContent = t("btn_start_mic");
    $("micBtn").classList.remove("danger"); $("micBtn").classList.add("primary");
    updateStatusChip();
  }
}

async function decodeTo16k(blob) {
  const arr = await blob.arrayBuffer();
  const ctx = new AudioContext();
  try {
    const dec = await ctx.decodeAudioData(arr);
    const len = Math.max(1, Math.ceil(dec.duration * 16000));
    const off = new OfflineAudioContext(1, len, 16000);
    const s = off.createBufferSource(); s.buffer = dec; s.connect(off.destination); s.start(0);
    return (await off.startRendering()).getChannelData(0).slice();
  } finally {
    await ctx.close();
  }
}

async function transcribeBatchFiles(fileList) {
  const files = Array.from(fileList || []);
  if (!files.length) return;
  try {
    await ensureModelLoaded($("fileModelSelect").value);
    $("fileProgressCard").classList.remove("hidden");
    $("cancelFileBtn").classList.remove("hidden");
    for (const f of files) {
      if (state.fileAudioUrl) URL.revokeObjectURL(state.fileAudioUrl);
      state.fileAudioUrl = URL.createObjectURL(f);
      $("syncAudioPlayer").src = state.fileAudioUrl;
      $("syncAudioPlayer").classList.remove("hidden");
      const pcm = await decodeTo16k(f);
      const donePromise = new Promise((r) => { state._fileDoneResolve = r; });
      state.worker.postMessage({
        type: "transcribe_file",
        modelId: $("fileModelSelect").value,
        pcm,
        langs: $("fileLangInput").value.trim(),
        beam: Number($("fileQualitySelect").value || 4)
      }, [pcm.buffer]);
      const res = await donePromise;
      await addHistoryEntry({ source: "file", title: f.name || "Audio", model_id: state.loadedModelId || "", ...res });
    }
  } catch (err) {
    toast(String(err?.message || err));
  }
}

document.querySelectorAll(".nav-item").forEach((btn) => {
  btn.onclick = () => {
    state.activeView = btn.dataset.view;
    document.querySelectorAll(".nav-item").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".view").forEach((v) => v.classList.remove("active"));
    btn.classList.add("active");
    $(`view-${state.activeView}`).classList.add("active");
    updateViewTitle();
    if (state.activeView === "bugs") $("bugsLogBox").textContent = state.logs.join("\n");
  };
});

$("openTabBtn").onclick = () => api.tabs.create({ url: api.runtime.getURL("src/app.html") });
$("quickLangBtn").onclick = (e) => { e.stopPropagation(); $("langPopover").classList.toggle("hidden"); };
document.addEventListener("click", (e) => {
  if (!$("langPopover").contains(e.target) && e.target !== $("quickLangBtn")) $("langPopover").classList.add("hidden");
});
$("quickThemeBtn").onclick = async () => { state.settings.theme_mode = state.settings.theme_mode === "dark" ? "light" : "dark"; await saveSettings(); applyThemeAndI18n(); };
document.querySelectorAll("#themeModeGroup .seg-btn").forEach((b) => { b.onclick = async () => { state.settings.theme_mode = b.dataset.mode; await saveSettings(); applyThemeAndI18n(); }; });
document.querySelectorAll("#accentSwatches .swatch").forEach((s) => { s.onclick = async () => { state.settings.accent = s.dataset.accent; await saveSettings(); applyThemeAndI18n(); }; });
$("fontSizeRange").oninput = async (e) => { state.settings.font_size = Number(e.target.value); applyThemeAndI18n(); await saveSettings(); };

$("autoInsertLiveToggle").onchange = async (e) => { state.settings.auto_insert = e.target.checked; await saveSettings(); };
$("trailingSpaceToggle").onchange = async (e) => { state.settings.append_trailing_space = e.target.checked; await saveSettings(); };
$("audioFeedbackToggle").onchange = async (e) => { state.settings.audio_feedback = e.target.checked; await saveSettings(); };
$("audioVolumeRange").oninput = async (e) => { state.settings.audio_volume = Number(e.target.value) / 100; $("volumeValLabel").textContent = `${e.target.value}%`; await saveSettings(); };
$("persianNormToggle").onchange = async (e) => { state.settings.persian_normalizer = e.target.checked; await saveSettings(); };
$("fillerRemovalToggle").onchange = async (e) => { state.settings.filler_word_removal = e.target.checked; await saveSettings(); };

$("addCustomWordBtn").onclick = async () => {
  const from = ($("customFromInput").value || "").trim();
  const to = ($("customToInput").value || "").trim();
  if (!from) return;
  state.settings.custom_words = state.settings.custom_words || [];
  state.settings.custom_words.push({ from, to });
  $("customFromInput").value = ""; $("customToInput").value = "";
  await saveSettings();
  renderCustomWords();
};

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

$("micBtn").onclick = toggleMic;
$("clearLiveBtn").onclick = () => { state.sessionStartText = ""; state.sessionCommittedWords = []; state.allLiveWords = []; $("liveEditor").value = ""; $("livePartial").textContent = ""; };
$("copyLiveBtn").onclick = () => { navigator.clipboard.writeText($("liveEditor").value); toast("Copied"); };
$("insertLiveBtn").onclick = () => insertIntoActivePage($("liveEditor").value);
$("saveLiveHistoryBtn").onclick = () => addHistoryEntry({ source: "live", title: "Live Dictation", model_id: state.loadedModelId || "", text: $("liveEditor").value });
$("exportLiveTxtBtn").onclick = () => downloadTxt("minab-live.txt", $("liveEditor").value);
$("exportLiveSrtBtn").onclick = () => downloadTxt("minab-live.srt", wordsToCaptions(state.allLiveWords, false));
$("exportLiveVttBtn").onclick = () => downloadTxt("minab-live.vtt", wordsToCaptions(state.allLiveWords, true));

$("fileInput").onchange = (e) => transcribeBatchFiles(e.target.files);
$("dropzone").ondragover = (e) => e.preventDefault();
$("dropzone").ondrop = (e) => { e.preventDefault(); transcribeBatchFiles(e.dataTransfer.files); };
$("cancelFileBtn").onclick = () => state.worker.postMessage({ type: "cancel_file" });
$("autoLidBtn").onclick = async () => {
  const f = $("fileInput").files?.[0];
  if (!f) return toast("Select a file first");
  try {
    const [pcm, payload] = await Promise.all([decodeTo16k(f), readLidPayload()]);
    const guesses = await new Promise((resolve, reject) => {
      state._lidResolve = resolve; state._lidReject = reject;
      const transfers = [pcm.buffer, payload.lid, ...(payload.vad ? [payload.vad] : [])];
      state.worker.postMessage({ type: "identify_lang", pcm, lid: payload.lid, vad: payload.vad }, transfers);
    });
    if (guesses?.length) {
      $("fileLangInput").value = guesses[0].lang;
      toast(guesses.map((g) => `${g.lang}: ${(g.probability * 100).toFixed(0)}%`).join(" | "));
    }
  } catch (err) {
    toast(String(err?.message || err));
  }
};

$("copyFileBtn").onclick = () => { navigator.clipboard.writeText($("fileEditor").value); toast("Copied"); };
$("insertFileBtn").onclick = () => insertIntoActivePage($("fileEditor").value);
$("exportFileTxtBtn").onclick = () => downloadTxt("minab-file.txt", $("fileEditor").value);
$("exportFileSrtBtn").onclick = () => downloadTxt("minab-file.srt", wordsToCaptions(state.fileWords, false));
$("exportFileVttBtn").onclick = () => downloadTxt("minab-file.vtt", wordsToCaptions(state.fileWords, true));
$("exportFileJsonBtn").onclick = () => downloadTxt("minab-file.json", JSON.stringify(state.fileWords, null, 2));

$("modelSearch").oninput = renderCatalog;
$("historySearch").oninput = renderHistory;
$("faqSearch").oninput = renderFaq;
$("clearHistoryBtn").onclick = async () => { state.history = []; await api.storage.local.set({ minab_history: [] }); renderHistory(); };
$("cancelDlBtn").onclick = cancelActiveDownload;
$("importInput").onchange = async (e) => {
  const f = e.target.files[0]; if (!f) return;
  const saved = await importLocalModelFile(f);
  toast(`Imported ${saved}`);
  await refreshCatalog();
};

$("downloadLogBtn").onclick = () => downloadTxt("minab-extension.log", state.logs.join("\n"));
$("copyLogBtn").onclick = () => { navigator.clipboard.writeText(state.logs.join("\n")); toast("Copied"); };
$("clearLogBtn").onclick = async () => { state.logs = []; await api.storage.local.set({ minab_logs: [] }); $("bugsLogBox").textContent = ""; };

$("checkUpdateBtn").onclick = async () => {
  const box = $("updateBox");
  box.classList.remove("hidden"); box.textContent = t("update_checking");
  try {
    const r = await fetch("https://api.github.com/repos/meiyou313/minab-transcribe/releases/latest");
    const j = await r.json();
    const latest = (j.tag_name || "").replace(/^v/, "");
    state.lastUpdateInfo = { latest, hasUpdate: !!(latest && latest !== EXT_VERSION), url: j.html_url };
    renderUpdateBox();
  } catch (err) {
    state.lastUpdateInfo = { error: String(err) };
    renderUpdateBox();
  }
};

api.runtime.onMessage.addListener((msg) => {
  if (msg?.type === "TOGGLE_DICTATION_HOTKEY") {
    state.settings.auto_insert = true;
    $("autoInsertLiveToggle").checked = true;
    toggleMic();
  }
});

async function boot() {
  mountStaticIcons();
  const [i18nRes, stored] = await Promise.all([
    fetch(api.runtime.getURL("src/data/i18n-catalog.json")).then((r) => r.json()),
    api.storage.local.get(["minab_settings", "minab_history", "minab_logs"])
  ]);
  state.i18n = i18nRes;
  if (stored.minab_settings) state.settings = { ...state.settings, ...stored.minab_settings };
  if (!state.settings.ui_lang) state.settings.ui_lang = "en";
  if (stored.minab_history) state.history = stored.minab_history;
  if (stored.minab_logs) state.logs = stored.minab_logs;

  await Promise.all([initWorker(), refreshCatalog()]);
  applyThemeAndI18n();
  renderHistory();

  if (state.catalog?.models.some((m) => m.id === "fa" && m.installed)) {
    ensureModelLoaded("fa").catch(() => {});
  }
  const params = new URLSearchParams(location.search);
  const mediaUrl = params.get("mediaUrl");
  const sourceTabId = params.get("sourceTabId");
  if (mediaUrl) {
    document.querySelector('[data-view="file"]').click();
    if (sourceTabId) {
      const res = await api.runtime.sendMessage({ type: "FETCH_MEDIA_FROM_TAB", tabId: sourceTabId, mediaUrl });
      if (res?.ok && res.bytes) {
        await transcribeBatchFiles([new Blob([new Uint8Array(res.bytes)])]);
        return;
      }
    }
    fetch(mediaUrl).then((r) => r.blob()).then((b) => transcribeBatchFiles([b])).catch((e) => toast(e.message));
  } else if (params.get("autostart") === "1") {
    state.settings.auto_insert = true;
    $("autoInsertLiveToggle").checked = true;
    toggleMic();
  }
}

boot();
