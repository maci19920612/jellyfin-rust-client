#!/usr/bin/env python3
"""Draws the app icon (a play button) and writes desktopApp/icons/icon.{png,icns,ico}.

Pure Python plus macOS `sips` and `iconutil`, so it needs nothing installed. Run from the repo root:
    python3 -I scripts/make-icons.py
"""
import math
import os
import struct
import subprocess
import sys
import tempfile
import zlib

SIZE = 1024
BACKGROUND = (0x10, 0x10, 0x10)  # the app's background
ACCENT = (0x00, 0xA4, 0xDC)  # the app's primary colour
WHITE = (0xFF, 0xFF, 0xFF)


def coverage(distance):
    """Anti-aliased coverage from a signed distance in pixels (negative inside)."""
    return min(1.0, max(0.0, 0.5 - distance))


def rounded_square(x, y, inset, radius):
    """Signed distance to a square with rounded corners, inset from the image edge."""
    half = SIZE / 2 - inset
    qx = abs(x - SIZE / 2) - (half - radius)
    qy = abs(y - SIZE / 2) - (half - radius)
    outside = math.hypot(max(qx, 0), max(qy, 0))
    return outside + min(max(qx, qy), 0) - radius


def triangle(x, y, points):
    """Signed distance to a triangle (negative inside)."""
    best = float("inf")
    inside = True
    for i in range(3):
        ax, ay = points[i]
        bx, by = points[(i + 1) % 3]
        ex, ey = bx - ax, by - ay
        wx, wy = x - ax, y - ay
        t = max(0.0, min(1.0, (wx * ex + wy * ey) / (ex * ex + ey * ey)))
        best = min(best, math.hypot(wx - ex * t, wy - ey * t))
        if ex * wy - ey * wx < 0:
            inside = False
    return -best if inside else best


def draw():
    centre = SIZE / 2
    disc_radius = SIZE * 0.34
    tri = [(centre - SIZE * 0.10, centre - SIZE * 0.17), (centre + SIZE * 0.18, centre), (centre - SIZE * 0.10, centre + SIZE * 0.17)]
    rows = []
    for py in range(SIZE):
        row = bytearray([0])  # PNG filter: none
        y = py + 0.5
        for px in range(SIZE):
            x = px + 0.5
            base = coverage(rounded_square(x, y, SIZE * 0.06, SIZE * 0.18))
            disc = coverage(math.hypot(x - centre, y - centre) - disc_radius)
            play = coverage(triangle(x, y, tri))
            r, g, b = BACKGROUND
            r, g, b = (r + (ACCENT[0] - r) * disc, g + (ACCENT[1] - g) * disc, b + (ACCENT[2] - b) * disc)
            r, g, b = (r + (WHITE[0] - r) * play, g + (WHITE[1] - g) * play, b + (WHITE[2] - b) * play)
            row += bytes((round(r), round(g), round(b), round(255 * base)))
        rows.append(bytes(row))
    return b"".join(rows)


def write_png(path, pixels):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0)  # 8-bit RGBA
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(pixels, 9)) + chunk(b"IEND", b""))


def resized(source, size, target):
    subprocess.run(["sips", "-z", str(size), str(size), source, "--out", target], check=True, capture_output=True)


def write_ico(path, pngs):
    """An .ico holding PNG images (Windows Vista and later read these)."""
    entries, blobs = b"", b""
    offset = 6 + 16 * len(pngs)
    for size, data in pngs:
        dim = 0 if size >= 256 else size
        entries += struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(data), offset)
        blobs += data
        offset += len(data)
    with open(path, "wb") as f:
        f.write(struct.pack("<HHH", 0, 1, len(pngs)) + entries + blobs)


def main():
    out = os.path.join("desktopApp", "icons")
    os.makedirs(out, exist_ok=True)
    png = os.path.join(out, "icon.png")
    write_png(png, draw())
    with tempfile.TemporaryDirectory() as tmp:
        iconset = os.path.join(tmp, "icon.iconset")
        os.makedirs(iconset)
        for size in (16, 32, 128, 256, 512):
            resized(png, size, os.path.join(iconset, f"icon_{size}x{size}.png"))
            resized(png, size * 2, os.path.join(iconset, f"icon_{size}x{size}@2x.png"))
        subprocess.run(["iconutil", "-c", "icns", iconset, "-o", os.path.join(out, "icon.icns")], check=True)
        pngs = []
        for size in (16, 24, 32, 48, 64, 128, 256):
            target = os.path.join(tmp, f"ico_{size}.png")
            resized(png, size, target)
            with open(target, "rb") as f:
                pngs.append((size, f.read()))
        write_ico(os.path.join(out, "icon.ico"), pngs)
    print("Wrote", png, "icon.icns and icon.ico")


if __name__ == "__main__":
    sys.exit(main())
