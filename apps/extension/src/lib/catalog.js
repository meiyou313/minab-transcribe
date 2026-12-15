import { deleteModelFile, getModelFile, listInstalledKeys, putModelFile } from "./db.js";

const api = globalThis.browser ?? globalThis.chrome;
let cachedCatalog = null;
let currentAbort = null;

export async function loadModelsCatalog() {
  if (cachedCatalog) return cachedCatalog;
  const res = await fetch(api.runtime.getURL("src/data/models-catalog.json"));
  cachedCatalog = await res.json();
  return cachedCatalog;
}

async function gunzipBuffer(gzArrayBuffer) {
  const ds = new DecompressionStream("gzip");
  const stream = new Blob([gzArrayBuffer]).stream().pipeThrough(ds);
  return await new Response(stream).arrayBuffer();
}

async function fetchWithProgress(url, label, onProgress, signal) {
  const res = await fetch(url, { signal });
  if (!res.ok) throw new Error(`HTTP ${res.status} downloading ${label}`);
  const total = Number(res.headers.get("content-length") || 0);
  const reader = res.body.getReader();
  const chunks = [];
  let loaded = 0;

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    loaded += value.byteLength;
    onProgress?.(label, loaded, total);
  }

  const combined = new Uint8Array(loaded);
  let offset = 0;
  for (const c of chunks) {
    combined.set(c, offset);
    offset += c.byteLength;
  }
  return gunzipBuffer(combined.buffer);
}

export async function getCatalogStatus() {
  const cat = await loadModelsCatalog();
  const keys = new Set(await listInstalledKeys());
  return {
    vadInstalled: keys.has(cat.support.vad.file),
    paraInstalled: keys.has(cat.support.para.file),
    lidInstalled: keys.has(cat.support.lid.file),
    models: cat.models.map((m) => ({ ...m, installed: keys.has(m.file) }))
  };
}

export function cancelActiveDownload() {
  currentAbort?.abort();
  currentAbort = null;
}

export async function downloadModelAndSupport(modelId, onProgress) {
  const cat = await loadModelsCatalog();
  const keys = new Set(await listInstalledKeys());
  currentAbort = new AbortController();
  const signal = currentAbort.signal;

  try {
    if (!keys.has(cat.support.vad.file)) {
      const vad = await fetchWithProgress(cat.base_url + cat.support.vad.gz_file, "Silero VAD", onProgress, signal);
      await putModelFile(cat.support.vad.file, vad);
    }

    if (modelId === cat.support.lid.id) {
      if (!keys.has(cat.support.lid.file)) {
        const lid = await fetchWithProgress(cat.base_url + cat.support.lid.gz_file, "TinyLID", onProgress, signal);
        await putModelFile(cat.support.lid.file, lid);
      }
      return;
    }

    if (!keys.has(cat.support.para.file)) {
      try {
        const para = await fetchWithProgress(cat.base_url + cat.support.para.gz_file, "TinyPar", onProgress, signal);
        await putModelFile(cat.support.para.file, para);
      } catch {
        // optional
      }
    }

    const modelEntry = cat.models.find((m) => m.id === modelId);
    if (!modelEntry) throw new Error(`Unknown model id: ${modelId}`);
    if (!keys.has(modelEntry.file)) {
      const asr = await fetchWithProgress(cat.base_url + modelEntry.gz_file, modelEntry.id, onProgress, signal);
      await putModelFile(modelEntry.file, asr);
    }
  } finally {
    currentAbort = null;
  }
}

export async function importLocalModelFile(file) {
  const buf = await file.arrayBuffer();
  if (file.name.toLowerCase().endsWith(".gz")) {
    const raw = await gunzipBuffer(buf);
    await putModelFile(file.name.slice(0, -3), raw);
    return file.name.slice(0, -3);
  }
  await putModelFile(file.name, buf);
  return file.name;
}

export async function removeModel(fileOrId) {
  const cat = await loadModelsCatalog();
  if (fileOrId === cat.support.lid.id) {
    await deleteModelFile(cat.support.lid.file);
    return;
  }
  const entry = cat.models.find((m) => m.id === fileOrId || m.file === fileOrId);
  await deleteModelFile(entry ? entry.file : fileOrId);
}

export async function readModelPayload(modelId) {
  const cat = await loadModelsCatalog();
  const entry = cat.models.find((m) => m.id === modelId);
  if (!entry) throw new Error(`Unknown model id: ${modelId}`);
  const asr = await getModelFile(entry.file);
  const vad = await getModelFile(cat.support.vad.file);
  const para = await getModelFile(cat.support.para.file);
  if (!asr || !vad) throw new Error("Model or Silero VAD not installed in browser storage");
  return { asr, vad, para };
}

export async function readLidPayload() {
  const cat = await loadModelsCatalog();
  const lid = await getModelFile(cat.support.lid.file);
  const vad = await getModelFile(cat.support.vad.file);
  if (!lid) throw new Error("TinyLID is not installed yet");
  return { lid, vad };
}
