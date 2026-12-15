#!/usr/bin/env python3
"""Package Chrome (.zip) and Mozilla Firefox (.xpi) MV3 extension builds."""

import json
import os
import shutil
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO_ROOT = os.path.dirname(os.path.dirname(ROOT))
DIST_DIR = os.path.join(REPO_ROOT, "dist")


def copy_common_assets(target_dir: str) -> None:
    if os.path.exists(target_dir):
        shutil.rmtree(target_dir)
    os.makedirs(target_dir, exist_ok=True)
    shutil.copytree(os.path.join(ROOT, "src"), os.path.join(target_dir, "src"))
    shutil.copytree(os.path.join(ROOT, "icons"), os.path.join(target_dir, "icons"))
    shutil.copytree(os.path.join(ROOT, "wasm"), os.path.join(target_dir, "wasm"))


def zip_dir(src_dir: str, out_archive: str) -> None:
    os.makedirs(os.path.dirname(out_archive), exist_ok=True)
    with zipfile.ZipFile(out_archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for base, _, files in os.walk(src_dir):
            for name in sorted(files):
                full = os.path.join(base, name)
                rel = os.path.relpath(full, src_dir).replace(os.sep, "/")
                zf.write(full, rel)


def build_target(browser: str, manifest_name: str, archive_name: str) -> None:
    stage_dir = os.path.join(DIST_DIR, f"extension-{browser}")
    copy_common_assets(stage_dir)
    manifest_src = os.path.join(ROOT, manifest_name)
    with open(manifest_src, "r", encoding="utf-8") as f:
        parsed = json.load(f)
    assert parsed["manifest_version"] == 3
    shutil.copy2(manifest_src, os.path.join(stage_dir, "manifest.json"))
    out_path = os.path.join(DIST_DIR, archive_name)
    zip_dir(stage_dir, out_path)
    print(f"Packaged {out_path} ({os.path.getsize(out_path)} bytes)")


def main() -> None:
    for required in ("tinyasr.wasm", "tinyasr-relaxed.wasm"):
        p = os.path.join(ROOT, "wasm", required)
        if not os.path.isfile(p):
            raise FileNotFoundError(f"Missing compiled WASM binary: {p}")
    build_target("chrome", "manifest.chrome.json", "minab-transcribe-0.1.2-chrome.zip")
    build_target("firefox", "manifest.firefox.json", "minab-transcribe-0.1.2-firefox.xpi")


if __name__ == "__main__":
    main()
