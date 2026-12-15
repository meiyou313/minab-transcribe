#!/usr/bin/env python3
"""Sync shared JSON catalogs and fetch lightweight Vazirmatn font for CI builds."""

import os
import shutil
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "core")

CATALOG_TARGETS = [
    os.path.join(ROOT, "apps", "windows", "ui", "data"),
    os.path.join(ROOT, "apps", "extension", "src", "data"),
    os.path.join(ROOT, "apps", "android", "app", "src", "main", "assets"),
]

VAZIR_WOFF2_URL = "https://cdn.jsdelivr.net/gh/rastikerdar/vazirmatn@v33.003/fonts/webfonts/Vazirmatn-Regular.woff2"
VAZIR_TTF_URL = "https://cdn.jsdelivr.net/gh/rastikerdar/vazirmatn@v33.003/fonts/ttf/Vazirmatn-Regular.ttf"


def download_if_possible(url: str, dst: str) -> bool:
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    if os.path.isfile(dst) and os.path.getsize(dst) > 10_000:
        return True
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "MinabTranscribe-CI/0.1.2"})
        with urllib.request.urlopen(req, timeout=20) as resp, open(dst, "wb") as f:
            f.write(resp.read())
        print(f"Downloaded font: {dst} ({os.path.getsize(dst)} bytes)")
        return True
    except Exception as exc:
        print(f"Warning: could not fetch {url}: {exc}")
        return False


def main() -> None:
    for dst_dir in CATALOG_TARGETS:
        os.makedirs(dst_dir, exist_ok=True)
        for name in ("models-catalog.json", "i18n-catalog.json"):
            src = os.path.join(CORE, name)
            if os.path.isfile(src):
                shutil.copy2(src, os.path.join(dst_dir, name))

    download_if_possible(
        VAZIR_WOFF2_URL,
        os.path.join(ROOT, "apps", "windows", "ui", "fonts", "Vazirmatn-Regular.woff2"),
    )
    download_if_possible(
        VAZIR_WOFF2_URL,
        os.path.join(ROOT, "apps", "extension", "src", "fonts", "Vazirmatn-Regular.woff2"),
    )
    download_if_possible(
        VAZIR_TTF_URL,
        os.path.join(ROOT, "apps", "android", "app", "src", "main", "res", "font", "vazirmatn.ttf"),
    )
    print("Asset sync completed.")


if __name__ == "__main__":
    main()
