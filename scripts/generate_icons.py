#!/usr/bin/env python3
"""Zero-dependency PNG & ICO icon generator for Minab Transcribe."""

import math
import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def png_chunk(chunk_type: bytes, data: bytes) -> bytes:
    chunk = chunk_type + data
    return struct.pack(">I", len(data)) + chunk + struct.pack(">I", zlib.crc32(chunk) & 0xFFFFFFFF)


def encode_png_rgba(width: int, height: int, pixels: bytearray) -> bytes:
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)  # filter type None
        raw.extend(pixels[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), 9)
    return b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", ihdr) + png_chunk(b"IDAT", idat) + png_chunk(b"IEND", b"")


def smoothstep(edge0: float, edge1: float, x: float) -> float:
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * (3.0 - 2.0 * t)


def sd_rounded_box(px: float, py: float, bx: float, by: float, r: float) -> float:
    qx = abs(px) - bx + r
    qy = abs(py) - by + r
    return math.hypot(max(qx, 0.0), max(qy, 0.0)) + min(max(qx, qy), 0.0) - r


def render_icon(size: int) -> bytes:
    pixels = bytearray(size * size * 4)
    bars = [
        (-0.36, 0.14),
        (-0.18, 0.28),
        (0.00, 0.39),
        (0.18, 0.25),
        (0.36, 0.16),
    ]
    bar_half_w = 0.055
    aa = 1.5 / size

    for y in range(size):
        ny = ((y + 0.5) / size) * 2.0 - 1.0
        for x in range(size):
            nx = ((x + 0.5) / size) * 2.0 - 1.0
            d_bg = sd_rounded_box(nx, ny, 0.90, 0.90, 0.38)
            bg_alpha = 1.0 - smoothstep(-aa, aa, d_bg)
            if bg_alpha <= 0.0:
                continue

            # Rich teal-to-emerald gradient
            grad = max(0.0, min(1.0, (nx + ny + 2.0) / 4.0))
            r = 13.0 + grad * (16.0 - 13.0)
            g = 118.0 + grad * (185.0 - 118.0)
            b = 148.0 + grad * (129.0 - 148.0)

            # Subtle top glow
            glow = max(0.0, 1.0 - math.hypot(nx + 0.25, ny + 0.35) * 0.9)
            r = min(255.0, r + glow * 26.0)
            g = min(255.0, g + glow * 32.0)
            b = min(255.0, b + glow * 28.0)

            # Audio waveform bars
            d_wave = 1e9
            for bx, bh in bars:
                d_bar = sd_rounded_box(nx - bx, ny, bar_half_w, bh, bar_half_w)
                if d_bar < d_wave:
                    d_wave = d_bar

            wave_alpha = 1.0 - smoothstep(-aa, aa, d_wave)
            if wave_alpha > 0.0:
                r = r * (1.0 - wave_alpha) + 248.0 * wave_alpha
                g = g * (1.0 - wave_alpha) + 252.0 * wave_alpha
                b = b * (1.0 - wave_alpha) + 252.0 * wave_alpha

            idx = (y * size + x) * 4
            pixels[idx] = int(round(r))
            pixels[idx + 1] = int(round(g))
            pixels[idx + 2] = int(round(b))
            pixels[idx + 3] = int(round(bg_alpha * 255.0))

    return encode_png_rgba(size, size, pixels)


def write_ico(path: str, png_entries: list[tuple[int, bytes]]) -> None:
    count = len(png_entries)
    header = struct.pack("<HHH", 0, 1, count)
    offset = 6 + count * 16
    directory = bytearray()
    payload = bytearray()
    for size, png_data in png_entries:
        dim = 0 if size >= 256 else size
        directory.extend(struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(png_data), offset))
        payload.extend(png_data)
        offset += len(png_data)
    with open(path, "wb") as f:
        f.write(header + bytes(directory) + bytes(payload))


def main() -> None:
    win_dir = os.path.join(ROOT, "apps", "windows", "icons")
    ext_dir = os.path.join(ROOT, "apps", "extension", "icons")
    os.makedirs(win_dir, exist_ok=True)
    os.makedirs(ext_dir, exist_ok=True)

    cache: dict[int, bytes] = {}
    for sz in (16, 32, 48, 128, 256):
        cache[sz] = render_icon(sz)

    # Windows Tauri icons
    for name, sz in (("32x32.png", 32), ("128x128.png", 128), ("128x128@2x.png", 256), ("icon.png", 256)):
        with open(os.path.join(win_dir, name), "wb") as f:
            f.write(cache[sz])

    write_ico(
        os.path.join(win_dir, "icon.ico"),
        [(32, cache[32]), (48, cache[48]), (128, cache[128]), (256, cache[256])],
    )

    # Browser extension icons
    for sz in (16, 32, 48, 128):
        with open(os.path.join(ext_dir, f"icon-{sz}.png"), "wb") as f:
            f.write(cache[sz])

    print("Generated icons for Windows and Extension.")


if __name__ == "__main__":
    main()
