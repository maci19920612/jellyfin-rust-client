#!/usr/bin/env python3
"""Renders the app icon from branding/logo.svg (the server's logo, copied from
../rust-impl/assets/logo.svg) for every platform:

- desktopApp/icons/icon.png, icon.icns, icon.ico   (transparent, on the macOS icon grid)
- iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon.png   (opaque, as iOS requires)

The Android launcher icon is a vector drawn from the same paths (androidApp/src/main/res).
Needs `rsvg-convert` (Homebrew librsvg) and macOS `sips`/`iconutil`; the outputs are committed,
so building the app needs none of this. Run from the repo root: python3 -I scripts/make-icons.py
"""
import os
import shutil
import struct
import subprocess
import sys
import tempfile

LOGO = os.path.join("branding", "logo.svg")
BACKGROUND = "#101010"  # the app's background, behind the logo where a platform wants an opaque icon


def render(target, size, content, background=None):
    """The logo, [content] px wide, centred on a transparent (or [background]) square of [size] px."""
    margin = (size - content) // 2
    cmd = ["rsvg-convert", "-w", str(content), "-h", str(content), "-a",
           "--page-width", str(size), "--page-height", str(size), "--top", str(margin), "--left", str(margin),
           "-o", target, LOGO]
    if background:
        cmd[1:1] = ["-b", background]
    subprocess.run(cmd, check=True)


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
    if not shutil.which("rsvg-convert"):
        sys.exit("rsvg-convert not found: brew install librsvg")
    desktop = os.path.join("desktopApp", "icons")
    os.makedirs(desktop, exist_ok=True)
    # The macOS icon grid leaves about 10% around the artwork; the other platforms are fine with it.
    render(os.path.join(desktop, "icon.png"), 1024, 824)
    with tempfile.TemporaryDirectory() as tmp:
        iconset = os.path.join(tmp, "icon.iconset")
        os.makedirs(iconset)
        for size in (16, 32, 128, 256, 512):
            for scale, suffix in ((1, ""), (2, "@2x")):
                px = size * scale
                render(os.path.join(iconset, f"icon_{size}x{size}{suffix}.png"), px, round(px * 824 / 1024))
        subprocess.run(["iconutil", "-c", "icns", iconset, "-o", os.path.join(desktop, "icon.icns")], check=True)
        pngs = []
        for size in (16, 24, 32, 48, 64, 128, 256):
            target = os.path.join(tmp, f"ico_{size}.png")
            render(target, size, size if size <= 32 else round(size * 0.9))  # small sizes need every pixel
            with open(target, "rb") as f:
                pngs.append((size, f.read()))
        write_ico(os.path.join(desktop, "icon.ico"), pngs)
    ios = os.path.join("iosApp", "iosApp", "Assets.xcassets", "AppIcon.appiconset")
    render(os.path.join(ios, "AppIcon.png"), 1024, 720, BACKGROUND)
    print("Wrote desktopApp/icons/icon.{png,icns,ico} and the iOS AppIcon.png")


if __name__ == "__main__":
    sys.exit(main())
