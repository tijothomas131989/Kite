#!/usr/bin/env python3
"""Make every Kite icon from the owner's art (D46).

Source: store/graphics/source/kite-art.png (1024x1024, owner art of 16 Dec 2026 "190054"; tailgate badges painted out, corners filled with the background blue).
Run from the repo root: python3 tools/make_icons.py
Writes the adaptive-icon layers for both builds, the in-app logo, the Play icon,
the TV banner, and the one-colour vectors (themed icon, notification icon).
Needs Pillow. Commit the outputs; CI does not run this script. App images are WebP (minSdk 26 reads WebP with transparency).
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "store/graphics/source/kite-art.png"
MAIN = ROOT / "app/src/main/res"
TEST = ROOT / "app/src/fieldtest/res"
STORE = ROOT / "store/graphics"
BG = "#00124C"            # deep blue from the art's edge, behind the adaptive icon
ART_DP = 72               # art fills the visible 72 dp of the 108 dp layer (option B)
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

# The K-road silhouette for the one-colour icons, in the 108 dp layer's units.
# Stem, upper arm, and the lower arm drawn as a road sweeping to the right.
K = [
    [(33, 28), (45, 28), (45, 80), (33, 80)],
    [(45, 52), (64, 28), (78, 28), (45, 67)],
    [(50, 61), (58, 52), (80, 80), (66, 80)],
]


def art() -> Image.Image:
    return Image.open(SRC).convert("RGBA")


def foreground(scale: float, tag: bool) -> Image.Image:
    size = round(108 * scale)
    px = round(ART_DP * scale)
    layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    off = (size - px) // 2
    layer.paste(art().resize((px, px), Image.LANCZOS), (off, off))
    if tag:  # field-test build: orange TEST tag inside the bottom of the safe area
        d = ImageDraw.Draw(layer)
        box = [round(v * scale) for v in (36, 71, 72, 83)]
        d.rounded_rectangle(box, radius=round(3 * scale), fill="#FF8A00", outline="#FFFFFF", width=max(1, round(0.8 * scale)))
        font = ImageFont.truetype(FONT, round(8 * scale))
        d.text(((box[0] + box[2]) / 2, (box[1] + box[3]) / 2), "TEST", fill="#FFFFFF", font=font, anchor="mm")
    return layer


def rounded(img: Image.Image, radius_frac: float) -> Image.Image:
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, img.size[0] - 1, img.size[1] - 1], radius=round(img.size[0] * radius_frac), fill=255)
    out = img.copy()
    out.putalpha(mask)
    return out


def vector(polys, size_dp: float, viewport: float, comment: str, tint: str = "#FFFFFFFF") -> str:
    paths = "\n".join(
        f'    <path android:fillColor="{tint}" android:pathData="M{p[0][0]:g},{p[0][1]:g} '
        + " ".join(f"L{x:g},{y:g}" for x, y in p[1:]) + ' Z" />'
        for p in polys
    )
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {comment} Made by tools/make_icons.py (D46). -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{size_dp:g}dp" android:height="{size_dp:g}dp"\n'
        f'    android:viewportWidth="{viewport:g}" android:viewportHeight="{viewport:g}">\n'
        f"{paths}\n</vector>\n"
    )


def k_for_status_bar():
    xs = [x for p in K for x, _ in p]
    ys = [y for p in K for _, y in p]
    w, h = max(xs) - min(xs), max(ys) - min(ys)
    s = 22 / max(w, h)
    ox = (24 - w * s) / 2 - min(xs) * s
    oy = (24 - h * s) / 2 - min(ys) * s
    return [[(round(x * s + ox, 2), round(y * s + oy, 2)) for x, y in p] for p in K]


def banner() -> Image.Image:
    """Android TV launcher banner, 320x180: icon on the left, name on the right."""
    b = Image.new("RGB", (320, 180), BG)
    icon = rounded(art().resize((132, 132), Image.LANCZOS), 0.2)
    b.paste(icon, (24, 24), icon)
    d = ImageDraw.Draw(b)
    d.text((176, 90), "Kite", fill="#FFFFFF", font=ImageFont.truetype(FONT, 52), anchor="lm")
    return b


def main():
    for name, scale in DENSITIES.items():
        for res, tag, fname in ((MAIN, False, "ic_launcher_foreground.webp"), (TEST, True, "ic_launcher_foreground_test.webp")):
            out = res / f"drawable-{name}" / fname
            out.parent.mkdir(parents=True, exist_ok=True)
            foreground(scale, tag).save(out, "WEBP", quality=90, method=6)
    (MAIN / "drawable-nodpi").mkdir(parents=True, exist_ok=True)
    rounded(art(), 0.2).save(MAIN / "drawable-nodpi/app_logo.webp", "WEBP", quality=90, method=6)
    art().convert("RGB").save(STORE / "icon-512.png", optimize=True)
    banner().save(STORE / "tv-banner-320x180.png", optimize=True)
    (MAIN / "drawable/ic_launcher_monochrome.xml").write_text(
        vector(K, 108, 108, "Themed-icon layer (Android 13+): the K-road shape in one colour; the launcher tints it."))
    (MAIN / "drawable/ic_stat_app.xml").write_text(
        vector(k_for_status_bar(), 24, 24, "Notification icon: the K-road shape, white on transparent."))
    print("Icons written.")


if __name__ == "__main__":
    main()
