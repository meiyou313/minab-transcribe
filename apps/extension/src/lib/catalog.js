import { deleteModelFile, getModelFile, listInstalledKeys, putModelFile } from "./db.js";

export const BASE_URL =
  "https://raw.githubusercontent.com/dkaraush/tinyasr/fe093cb214523821999dc66caca0a5ba0d87c07e/models/";

export const SUPPORT = {
  vad: { id: "silero_vad", file: "silero_vad.onnx", gz: "silero_vad.onnx.gz" },
  para: { id: "tinypar", file: "tinypar.tpar", gz: "tinypar.tpar.gz" }
};

export const MODELS = [
  { id: "fa", file: "fa.tzf", gz: "fa.tzf.gz", sizeMb: 34.16, languages: ["fa"], nameFa: "فارسی (دقت بالا)", nameEn: "Persian (Dedicated)" },
  { id: "en-fa", file: "en-fa.tzf", gz: "en-fa.tzf.gz", sizeMb: 28.72, languages: ["en", "fa"], nameFa: "فارسی + انگلیسی", nameEn: "English + Persian" },
  { id: "en-es-it-pt", file: "en-es-it-pt.tzf", gz: "en-es-it-pt.tzf.gz", sizeMb: 30.71, languages: ["en", "es", "it", "pt"], nameFa: "انگلیسی، اسپانیایی، ایتالیایی، پرتغالی", nameEn: "English, Spanish, Italian, Portuguese" },
  { id: "ar", file: "ar.tzf", gz: "ar.tzf.gz", sizeMb: 29.84, languages: ["ar"], nameFa: "عربی", nameEn: "Arabic" },
  { id: "tr-az", file: "tr-az.tzf", gz: "tr-az.tzf.gz", sizeMb: 29.86, languages: ["tr", "az"], nameFa: "ترکی و آذربایجانی", nameEn: "Turkish + Azerbaijani" },
  { id: "ku", file: "ku.tzf", gz: "ku.tzf.gz", sizeMb: 35.08, languages: ["ku", "ckb", "kmr"], nameFa: "کردی (سورانی و کرمانجی)", nameEn: "Kurdish" },
  { id: "fr-de", file: "fr-de.tzf", gz: "fr-de.tzf.gz", sizeMb: 30.78, languages: ["fr", "de"], nameFa: "فرانسوی و آلمانی", nameEn: "French + German" },
  { id: "en-ru-uk", file: "en-ru-uk.tzf", gz: "en-ru-uk.tzf.gz", sizeMb: 31.85, languages: ["en", "ru", "uk"], nameFa: "انگلیسی، روسی، اوکراینی", nameEn: "English, Russian, Ukrainian" },
  { id: "hi-mr-ur", file: "hi-mr-ur.tzf", gz: "hi-mr-ur.tzf.gz", sizeMb: 30.37, languages: ["hi", "mr", "ur"], nameFa: "هندی، مراتی، اردو", nameEn: "Hindi, Marathi, Urdu" },
  { id: "zh", file: "zh.tzf", gz: "zh.tzf.gz", sizeMb: 35.52, languages: ["zh"], nameFa: "چینی", nameEn: "Chinese" },
  { id: "ja", file: "ja.tzf", gz: "ja.tzf.gz", sizeMb: 36.97, languages: ["ja"], nameFa: "ژاپنی", nameEn: "Japanese" },
  { id: "ko", file: "ko.tzf", gz: "ko.tzf.gz", sizeMb: 36.02, languages: ["ko"], nameFa: "کره‌ای", nameEn: "Korean" }
];

async function gunzipBuffer(gzArrayBuffer) {
  const ds = new DecompressionStream("gzip");
  const stream = new Blob([gzArrayBuffer]).stream().pipeThrough(ds);
  return await new Response(stream).arrayBuffer();
}

async function fetchWithProgress(url, label, onProgress) {
  const res = await fetch(url);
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
  const keys = new Set(await listInstalledKeys());
  return {
    vadInstalled: keys.has(SUPPORT.vad.file),
    paraInstalled: keys.has(SUPPORT.para.file),
    models: MODELS.map((m) => ({ ...m, installed: keys.has(m.file) }))
  };
}

export async function downloadModelAndSupport(modelEntry, onProgress) {
  const keys = new Set(await listInstalledKeys());
  if (!keys.has(SUPPORT.vad.file)) {
    const vad = await fetchWithProgress(BASE_URL + SUPPORT.vad.gz, "Silero VAD", onProgress);
    await putModelFile(SUPPORT.vad.file, vad);
  }
  if (!keys.has(SUPPORT.para.file)) {
    try {
      const para = await fetchWithProgress(BASE_URL + SUPPORT.para.gz, "TinyPar", onProgress);
      await putModelFile(SUPPORT.para.file, para);
    } catch {
      // optional
    }
  }
  if (!keys.has(modelEntry.file)) {
    const asr = await fetchWithProgress(BASE_URL + modelEntry.gz, modelEntry.id, onProgress);
    await putModelFile(modelEntry.file, asr);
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

export async function removeModel(modelEntry) {
  await deleteModelFile(modelEntry.file);
}

export async function readModelPayload(modelEntry) {
  const asr = await getModelFile(modelEntry.file);
  const vad = await getModelFile(SUPPORT.vad.file);
  const para = await getModelFile(SUPPORT.para.file);
  if (!asr || !vad) throw new Error("Model or Silero VAD not installed in browser storage");
  return { asr, vad, para };
}
