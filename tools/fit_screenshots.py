#!/usr/bin/env python3
"""Turn emulator screenshots into Play-ready PNGs: exact size, 24-bit RGB (no alpha).

Usage: fit_screenshots.py IN_DIR OUT_DIR WIDTH HEIGHT
A shot whose aspect differs by more than 2 % is refused rather than stretched.
"""
import pathlib
import sys

from PIL import Image


def main() -> int:
    src, dst, w, h = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    # The reality view (in development, D86) is for the docs only, not the store listing.
    shots = sorted(f for f in src.glob("*.png") if "reality" not in f.name)
    if not shots:
        print(f"::warning::No screenshots in {src}")
        return 0
    dst.mkdir(parents=True, exist_ok=True)
    bad = 0
    for p in shots:
        im = Image.open(p).convert("RGB")
        if im.size != (w, h):
            if abs(im.size[0] / im.size[1] - w / h) > 0.02 * (w / h):
                print(f"::error::{p.name} is {im.size}, not the {w}x{h} shape")
                bad += 1
                continue
            im = im.resize((w, h), Image.LANCZOS)
        out = dst / p.name
        im.save(out, optimize=True)
        print(f"{out} {im.size} {out.stat().st_size // 1024} KB")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
