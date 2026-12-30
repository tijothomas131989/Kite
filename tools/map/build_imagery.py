#!/usr/bin/env python3
"""Satellite pictures and land cover for each 0.1° map tile (docs/MAP-PLAN.md M4, D57).

Satellite: Copernicus Sentinel-2 L2A true colour at 10 m (the AWS open-data copy,
bucket sentinel-cogs). Kerala is cloudy, so each pixel is the median of the
clearest dry-season scenes (December to March), with clouds, cloud shadows and
cirrus masked by the scene classification (SCL). Written as a 1024 × 1024 WebP
(about 11 m a pixel) covering exactly the tile: `<tile>.sat.webp`.

Land cover: ESA WorldCover 2021 v200 at 10 m, the same 1024 × 1024 grid, written
as `<tile>.klc`: gzip of
    "KLC1", u16 width, u16 height, f64 south, west, north, east (big-endian),
    then width × height class bytes, row by row from the north-west corner.
Classes are WorldCover's (10 trees, 20 shrubs, 30 grass, 40 crops, 50 built-up,
60 bare, 70 snow, 80 water, 90 wetland, 95 mangroves, 100 moss; 0 no data).
Both the app (Kotlin) and the Rust core read this with plain gzip.

Single houses do not show at 10 m: fields, rivers, main roads and town blocks do.

CI only (rasterio, pyproj, numpy, Pillow). Usage:
  build_imagery.py --tile n095e0765 --out out/tiles [--cache out/img]
  build_imagery.py --self-test
"""
import argparse
import gzip
import hashlib
import json
import os
import re
import struct
import sys
import urllib.request

SIZE = 1024
S2_BUCKET = "https://sentinel-cogs.s3.us-west-2.amazonaws.com"
S2_PREFIX = "sentinel-s2-l2a-cogs"
WC_URL = "https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/ESA_WorldCover_10m_2021_v200_{tile}_Map.tif"
# Dry season in Kerala: the clearest skies. (year, month) pairs, newest first.
SEASONS = [(2025, 1), (2025, 2), (2025, 3), (2024, 12), (2024, 1), (2024, 2), (2024, 3), (2023, 12)]
MAX_SCENES = 8
MAX_CLOUD = 60.0
# SCL classes that are not ground: no data, saturated, cloud shadow, cloud medium/high, cirrus.
SCL_BAD = (0, 1, 3, 8, 9, 10)

SAT_CREDIT = "Satellite pictures: contains modified Copernicus Sentinel data {years}."
LC_CREDIT = "Land cover: © ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium (CC BY 4.0)."


# ------------------------------------------------------------------ MGRS squares

def utm_zone(lon):
    return int((lon + 180) // 6) + 1


def mgrs_square(lat, lon):
    """MGRS grid zone + 100 km square for a point (northern hemisphere), e.g. '43PFL'."""
    from pyproj import Transformer
    zone = utm_zone(lon)
    t = Transformer.from_crs(4326, 32600 + zone, always_xy=True)
    e, n = t.transform(lon, lat)
    band = "CDEFGHJKLMNPQRSTUVWX"[int((lat + 80) // 8)]
    cols = ("ABCDEFGH", "JKLMNPQR", "STUVWXYZ")[(zone - 1) % 3]
    col = cols[int(e // 100000) - 1]
    rows = "ABCDEFGHJKLMNPQRSTUV"
    row = rows[(int(n // 100000) + (0 if zone % 2 else 5)) % 20]
    return f"{zone}{band}{col}{row}"


def squares_for(box):
    s, w, n, e = box
    out = []
    for la in (s, (s + n) / 2, n):
        for lo in (w, (w + e) / 2, e):
            q = mgrs_square(min(la, n - 1e-6), min(lo, e - 1e-6))
            if q not in out:
                out.append(q)
    return out


# ------------------------------------------------------------------ scene list

def _list(prefix):
    keys, token = [], None
    while True:
        url = f"{S2_BUCKET}/?list-type=2&prefix={prefix}&delimiter=/"
        if token:
            url += "&continuation-token=" + urllib.request.quote(token)
        with urllib.request.urlopen(url, timeout=60) as r:
            xml = r.read().decode()
        keys += re.findall(r"<Prefix>([^<]+)</Prefix>", xml)[1:]
        m = re.search(r"<NextContinuationToken>([^<]+)</NextContinuationToken>", xml)
        if not m:
            return keys
        token = m.group(1)


_scene_cache = {}


def scenes_for(square):
    """The clearest dry-season scenes for one MGRS square: [(cloud %, url prefix)]."""
    if square in _scene_cache:
        return _scene_cache[square]
    zone, band, sq = square[:-3], square[-3], square[-2:]
    found = []
    for year, month in SEASONS:
        for p in _list(f"{S2_PREFIX}/{zone}/{band}/{sq}/{year}/{month}/"):
            sid = p.rstrip("/").split("/")[-1]
            try:
                with urllib.request.urlopen(f"{S2_BUCKET}/{p}{sid}.json", timeout=60) as r:
                    props = json.load(r).get("properties", {})
            except Exception as e:  # a missing item is not fatal
                print("  skip", sid, e, flush=True)
                continue
            cloud = float(props.get("eo:cloud_cover", 100))
            nodata = float(props.get("s2:nodata_pixel_percentage", 0))
            if cloud <= MAX_CLOUD:
                found.append((cloud + nodata / 4, props.get("datetime", "")[:10], f"{S2_BUCKET}/{p}"))
    found.sort()
    _scene_cache[square] = found[: MAX_SCENES * 2]
    print(f"  {square}: {len(found)} dry-season scenes under {MAX_CLOUD:.0f}% cloud", flush=True)
    return _scene_cache[square]


# ------------------------------------------------------------------ reading

def _read(url, box, nearest):
    """Reads one band file into the tile's 1024 × 1024 lat/lon grid (north-up)."""
    import numpy as np
    import rasterio
    from rasterio.warp import reproject, Resampling
    from rasterio.transform import from_bounds
    s, w, n, e = box
    dst_t = from_bounds(w, s, e, n, SIZE, SIZE)
    with rasterio.Env(GDAL_DISABLE_READDIR_ON_OPEN="EMPTY_DIR", GDAL_HTTP_MAX_RETRY="4", GDAL_HTTP_RETRY_DELAY="2",
                      CPL_VSIL_CURL_ALLOWED_EXTENSIONS=".tif"):
        with rasterio.open("/vsicurl/" + url) as src:
            out = np.zeros((src.count, SIZE, SIZE), dtype=src.dtypes[0])
            reproject(source=rasterio.band(src, list(range(1, src.count + 1))), destination=out,
                      dst_transform=dst_t, dst_crs="EPSG:4326",
                      resampling=Resampling.nearest if nearest else Resampling.bilinear,
                      src_nodata=0, dst_nodata=0)
    return out


def satellite(box):
    """Median of the clear pixels of the clearest scenes. Returns (RGB uint8 array, years)."""
    import numpy as np
    stack, years, used = [], set(), 0
    fallback = None
    cands = []
    for q in squares_for(box):
        cands += scenes_for(q)
    cands.sort()
    for cloud, date, url in cands:
        if used >= MAX_SCENES:
            break
        try:
            rgb = _read(url + "TCI.tif", box, nearest=False)
            scl = _read(url + "SCL.tif", box, nearest=True)[0]
        except Exception as e:
            print("  read failed", url, e, flush=True)
            continue
        valid = ~np.isin(scl, SCL_BAD) & (rgb.max(axis=0) > 0)
        if valid.mean() < 0.02:
            continue  # this scene does not reach the tile, or is all cloud here
        if fallback is None:
            fallback = rgb
        layer = rgb.astype(np.float32)
        layer[:, ~valid] = np.nan
        stack.append(layer)
        years.add(date[:4])
        used += 1
        print(f"  scene {date} cloud {cloud:.0f}%: {valid.mean() * 100:.0f}% clear here", flush=True)
    if not stack:
        raise RuntimeError("no Sentinel-2 scene covers this tile")
    import warnings
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)  # all-NaN pixels: filled below
        med = np.nanmedian(np.stack(stack), axis=0)
    hole = np.isnan(med)
    med[hole] = fallback.astype(np.float32)[hole]
    # TCI is reflectance × 255 / 2000 in L2A: dark. A gentle lift for a phone screen.
    img = np.clip(255.0 * (med / 255.0) ** 0.8 * 1.08, 0, 255).astype(np.uint8)
    print(f"  {len(stack)} scenes, {hole.any(axis=0).mean() * 100:.1f}% of pixels never clear", flush=True)
    return np.transpose(img, (1, 2, 0)), sorted(years)


def worldcover_tile(lat, lon):
    la = int(lat // 3) * 3
    lo = int(lon // 3) * 3
    return f"{'N' if la >= 0 else 'S'}{abs(la):02d}{'E' if lo >= 0 else 'W'}{abs(lo):03d}"


def land_cover(box):
    s, w, n, e = box
    tiles = {worldcover_tile(la, lo) for la in (s, n - 1e-6) for lo in (w, e - 1e-6)}
    import numpy as np
    out = np.zeros((SIZE, SIZE), dtype=np.uint8)
    for t in sorted(tiles):
        part = _read(WC_URL.format(tile=t), box, nearest=True)[0]
        out = np.where(out == 0, part, out)
    return out


def klc_bytes(classes, box):
    h, w = classes.shape
    head = b"KLC1" + struct.pack(">HH4d", w, h, *box)
    return gzip.compress(head + classes.tobytes(), compresslevel=9, mtime=0)


def read_klc(data):
    raw = gzip.decompress(data)
    assert raw[:4] == b"KLC1", "not a land cover file"
    w, h, s, wst, n, e = struct.unpack(">HH4d", raw[4:40])
    body = raw[40:]
    assert len(body) == w * h, "land cover file cut short"
    return w, h, (s, wst, n, e), body


# ------------------------------------------------------------------ one tile

def build(tid, box, out_dir, cache=None):
    """Writes <tid>.sat.webp and <tid>.klc; returns {"sat": {...}, "landcover": {...}, "sat_years": [...]}."""
    from PIL import Image
    os.makedirs(out_dir, exist_ok=True)
    done = {}
    for kind, name in (("sat", tid + ".sat.webp"), ("landcover", tid + ".klc")):
        path = os.path.join(out_dir, name)
        cached = os.path.join(cache, name) if cache else None
        meta = None
        if cached and os.path.exists(cached) and os.path.exists(cached + ".json"):
            with open(cached, "rb") as f:
                data = f.read()
            meta = json.load(open(cached + ".json"))
        else:
            if kind == "sat":
                rgb, years = satellite(box)
                import io
                buf = io.BytesIO()
                Image.fromarray(rgb, "RGB").save(buf, "WEBP", quality=72, method=6)
                data = buf.getvalue()
                meta = {"years": years}
            else:
                data = klc_bytes(land_cover(box), box)
                meta = {}
            if cached:
                os.makedirs(cache, exist_ok=True)
                with open(cached, "wb") as f:
                    f.write(data)
                json.dump(meta, open(cached + ".json", "w"))
        with open(path, "wb") as f:
            f.write(data)
        done[kind] = {"file": name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
        if kind == "sat":
            done["sat_years"] = meta.get("years", [])
    print(tid, "sat", done["sat"]["bytes"], "landcover", done["landcover"]["bytes"], flush=True)
    return done


# ------------------------------------------------------------------ checks

def self_test():
    assert mgrs_square(9.55, 76.55) == "43PFL", mgrs_square(9.55, 76.55)
    assert mgrs_square(10.05, 76.3) == "43PFM", mgrs_square(10.05, 76.3)
    assert mgrs_square(9.5, 76.95) == "43PGL", mgrs_square(9.5, 76.95)
    assert mgrs_square(51.5007, -0.1246) == "30UXC"  # Westminster, a known square (just west of the 700 km line)
    assert worldcover_tile(9.55, 76.55) == "N09E075"
    assert worldcover_tile(8.9, 77.1) == "N06E075"
    import numpy as np
    cls = np.array([[10, 20, 0], [80, 50, 40]], dtype=np.uint8)
    w, h, box, body = read_klc(klc_bytes(cls, (9.5, 76.5, 9.6, 76.6)))
    assert (w, h, box) == (3, 2, (9.5, 76.5, 9.6, 76.6)) and body == cls.tobytes()
    print("self-test ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tile", help="tile id, e.g. n095e0765")
    ap.add_argument("--out", default="out/tiles")
    ap.add_argument("--cache")
    ap.add_argument("--self-test", action="store_true")
    a = ap.parse_args()
    if a.self_test:
        self_test()
        return
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import build_tiles as bt
    la, lo = bt.parse_id(a.tile)
    print(json.dumps(build(a.tile, bt.tile_box(la, lo), a.out, a.cache)))


if __name__ == "__main__":
    main()
