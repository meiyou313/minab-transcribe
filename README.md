# Minab Transcribe

**تبدیل گفتار به متن کاملاً آفلاین (بدون نیاز به اینترنت و سرور) بر پایه موتور متن‌باز `tinyasr`**

Offline, on-device speech-to-text transcription and live dictation powered by [`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr), featuring first-class **Persian (فارسی)**, bilingual **Persian + English**, and 70+ other languages across Windows, Android, Chrome, and Firefox.

## Supported Platforms

| Platform | Target | Build Artifact |
|---|---|---|
| **Windows (x64)** | Tauri v2 Desktop GUI + CLI (`minab-transcribe.exe`, `minab-cli.exe`) | `minab-transcribe-windows-x64.zip` |
| **Android (arm64-v8a / armeabi-v7a)** | Kotlin + Jetpack Compose + Rust JNI (`libminab_asr.so`) | `minab-transcribe-android.apk` |
| **Google Chrome / Edge (MV3)** | Side Panel + Full-Tab Studio + WebAssembly SIMD | `minab-transcribe-chrome.zip` |
| **Mozilla Firefox (MV3)** | Sidebar + Full-Tab Studio + WebAssembly SIMD | `minab-transcribe-firefox.xpi` |

## Key Features

- **100% Offline Inference:** Audio never leaves your device. Models (~29–37 MB INT4 quantized Zipformer) are downloaded once inside the app or imported locally.
- **Live Mic Dictation & Audio/Video Transcription:** Streaming speech-to-text with end-of-turn detection, plus high-accuracy full-context pass for `.ogg`/`.opus` (Telegram voice notes), `.mp3`, `.wav`, `.m4a`, `.mp4`, `.webm`, and `.flac`.
- **Automatic Punctuation & Formatting:** Built-in Silero VAD voice activity detection, `tinypar` paragraph splitting, and `tinylid` language identification.
- **Export & Share:** Copy text, export `.txt`, `.srt`, `.vtt` subtitles, share audio directly from Telegram on Android, or insert text into active browser inputs.

## Architecture

```
minab-transcribe/
├── core/
│   ├── models-catalog.json      # TinyASR / Silero VAD / TinyPar / TinyLid model catalog
│   └── minab-core/              # Shared Rust core (engine, model store, TXT/SRT/VTT formatter)
├── apps/
│   ├── windows/                 # Tauri v2 + WASAPI mic + WebView2 UI + minab-cli
│   ├── android/                 # Jetpack Compose + MediaCodec + AudioRecord + Rust JNI
│   └── extension/               # Chrome & Firefox MV3 extension + WebAssembly worker
├── scripts/generate_icons.py    # Zero-dependency PNG/ICO icon generator
└── .github/workflows/           # Automated cloud builds (Windows, Android, Extension, Release)
```

## Cloud Builds (GitHub Actions)

All binaries and packages are compiled cleanly via GitHub Actions without requiring local SDKs:
- `build-windows.yml` — Windows x64 GUI & CLI
- `build-android.yml` — Android APK (`arm64-v8a` + `armeabi-v7a`)
- `build-extension.yml` — Chrome ZIP & Firefox XPI (with compiled `tinyasr.wasm` + `tinyasr-relaxed.wasm`)
- `release.yml` — Unified release pipeline packaging all four deliverables

## License & Attribution

This project is licensed under the **GNU General Public License v3.0 or later** ([`LICENSE`](LICENSE)).

- Speech recognition engine & models: [`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr) (GPL-3.0-or-later)
- Training dataset attribution: YODAS v3 (ESPnet, CC BY 3.0)
- Voice activity detection: Silero VAD (MIT)
