#!/usr/bin/env python3
"""The world outline built into the app (owner, 23 Dec 2026; D91).

Every country's shape from Natural Earth (public domain), in India's own point of view
(`ne_10m_admin_0_countries_ind`), so India's borders are shown as India shows them.
Simplified with shared borders kept shared (shapely.coverage_simplify), then written as
a small binary file the app draws under the downloaded map tiles.

File `world.kwld` (gzip):
  "KWLD" u8 version=1, u8 levels, u16 countries
  per level (coarsest first), per country: u8 name length, name (UTF-8), f32 label lon, f32 label lat, u8 label rank,
               u16 rings, per ring: u32 points, then points as zigzag varint deltas of
               (lon, lat) in 1/10000 degree, starting from 0.

Usage: build_world.py --src ne_10m_admin_0_countries_ind.geojson --out app/src/main/assets/maps/world.kwld
Tools (not in the app): shapely (BSD-3).
"""
import argparse
import gzip
import json
import struct

import shapely
from shapely.geometry import shape

Q = 10000  # units per degree


def zz(v):
    return (v << 1) ^ (v >> 63)


def varint(v, out):
    while v >= 0x80:
        out.append((v & 0x7F) | 0x80)
        v >>= 7
    out.append(v)


def level(feats, geoms, tolerance, min_area, out):
    """One level of detail: every country, simplified with shared borders kept shared."""
    simple = shapely.coverage_simplify(geoms, tolerance)
    points = 0
    for f, g in zip(feats, simple):
        p = f["properties"]
        name = (p.get("NAME_EN") or p.get("NAME") or "").encode("utf-8")[:255]
        polys = list(g.geoms) if g.geom_type == "MultiPolygon" else ([g] if g.geom_type == "Polygon" else [])
        rings = []
        for poly in polys:
            if poly.area < min_area:
                continue
            for ring in [poly.exterior, *[r for r in poly.interiors if shapely.Polygon(r).area >= min_area]]:
                pts = [(round(x * Q), round(y * Q)) for x, y in ring.coords]
                pts = [q for i, q in enumerate(pts) if i == 0 or q != pts[i - 1]]
                if len(pts) >= 4:
                    rings.append(pts)
        out += struct.pack("<B", len(name)) + name
        out += struct.pack("<ffBH", float(p.get("LABEL_X") or 0), float(p.get("LABEL_Y") or 0), int(p.get("LABELRANK") or 9), len(rings))
        for pts in rings:
            out += struct.pack("<I", len(pts))
            px = py = 0
            for x, y in pts:
                varint(zz(x - px), out)
                varint(zz(y - py), out)
                px, py = x, y
            points += len(pts)
    return points


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    feats = json.load(open(a.src))["features"]
    geoms = [shape(f["geometry"]).buffer(0) for f in feats]
    out = bytearray(b"KWLD")
    out += struct.pack("<BBH", 1, len(LEVELS), len(feats))
    for tol, min_area in LEVELS:
        n = level(feats, geoms, tol, min_area, out)
        print(f"level tolerance {tol}: {n} points")
    with open(a.out, "wb") as fo, gzip.GzipFile(fileobj=fo, mode="wb", compresslevel=9, mtime=0) as gz:
        gz.write(bytes(out))
    print(f"{len(feats)} countries, {len(out)} bytes raw")


# (tolerance in degrees, smallest island or lake kept in square degrees): the whole world, then zoomed in.
LEVELS = [(0.15, 0.05), (0.05, 0.004)]

if __name__ == "__main__":
    main()
