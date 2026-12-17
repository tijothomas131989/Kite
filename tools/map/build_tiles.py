#!/usr/bin/env python3
"""Cut map areas into 0.1° tiles for download (docs/MAP-PLAN.md M2, D57).

Each tile is a normal .kmap file (build_pack.py format) covering exactly one
0.1° × 0.1° square (about 11 × 11 km). Roads, rivers and land areas are clipped
at the tile edge; a building or place belongs to the tile its first point is in.
The app (and later the Rust core) loads the tiles around the car and puts them
into one shared projection, so they join without seams.

Also writes catalog.json: areas, tiles, sizes, SHA-256, data date and credits.
CI publishes the tiles and the catalog to the GitHub Release "maps".

Usage:
  build_tiles.py --areas tools/map/areas.json --out out/tiles   # every area
  build_tiles.py --areas ... --only n095e0765 --out ...         # one tile (CI smoke test)
  build_tiles.py --self-test                                     # clipping checks, no network
"""
import argparse
import datetime
import hashlib
import json
import math
import os
import sys
import time
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_pack as bp  # noqa: E402

STEP = 0.1          # tile size in degrees
CATALOG_FORMAT = 1  # the app refuses catalogs with a higher number


# ------------------------------------------------------------------ tile names

def tile_id(lat10, lon10):
    """South-west corner in tenths of a degree: (95, 765) -> 'n095e0765'."""
    return f"{'n' if lat10 >= 0 else 's'}{abs(lat10):03d}{'e' if lon10 >= 0 else 'w'}{abs(lon10):04d}"


def tile_box(lat10, lon10):
    return (lat10 / 10, lon10 / 10, (lat10 + 1) / 10, (lon10 + 1) / 10)


def parse_id(tid):
    lat10 = int(tid[1:4]) * (1 if tid[0] == "n" else -1)
    lon10 = int(tid[5:9]) * (1 if tid[4] == "e" else -1)
    return lat10, lon10


def tiles_in_bbox(s, w, n, e):
    out = []
    for la in range(math.floor(s * 10 + 1e-9), math.ceil(n * 10 - 1e-9)):
        for lo in range(math.floor(w * 10 + 1e-9), math.ceil(e * 10 - 1e-9)):
            out.append((la, lo))
    return out


# ------------------------------------------------------------------ clipping

def clip_line(pts, box):
    """Clip a polyline (lat, lon) to the box; returns the pieces inside (Liang-Barsky per segment)."""
    s, w, n, e = box
    pieces, cur = [], []
    for a, b in zip(pts, pts[1:]):
        seg = clip_segment(a, b, s, w, n, e)
        if seg is None:
            if len(cur) >= 2:
                pieces.append(cur)
            cur = []
            continue
        p, q = seg
        if cur and cur[-1] == p:
            cur.append(q)
        else:
            if len(cur) >= 2:
                pieces.append(cur)
            cur = [p, q]
        if q != b:  # left the box inside this segment
            pieces.append(cur)
            cur = []
    if len(cur) >= 2:
        pieces.append(cur)
    return [c for c in pieces if c[0] != c[-1] or len(c) > 2]


def clip_segment(a, b, s, w, n, e):
    (y0, x0), (y1, x1) = a, b
    dx, dy = x1 - x0, y1 - y0
    t0, t1 = 0.0, 1.0
    for p, q in ((-dx, x0 - w), (dx, e - x0), (-dy, y0 - s), (dy, n - y0)):
        if p == 0:
            if q < 0:
                return None
            continue
        r = q / p
        if p < 0:
            if r > t1:
                return None
            t0 = max(t0, r)
        else:
            if r < t0:
                return None
            t1 = min(t1, r)
    pa = a if t0 == 0 else (y0 + t0 * dy, x0 + t0 * dx)
    pb = b if t1 == 1 else (y0 + t1 * dy, x0 + t1 * dx)
    if pa == pb:
        return None
    return pa, pb


def clip_ring(ring, box):
    """Clip a closed ring to the box (Sutherland-Hodgman); returns a closed ring or None."""
    s, w, n, e = box
    pts = ring[:-1] if ring[0] == ring[-1] else ring[:]
    edges = (
        (lambda p: p[1] >= w, lambda p, q: cross_x(p, q, w)),
        (lambda p: p[1] <= e, lambda p, q: cross_x(p, q, e)),
        (lambda p: p[0] >= s, lambda p, q: cross_y(p, q, s)),
        (lambda p: p[0] <= n, lambda p, q: cross_y(p, q, n)),
    )
    for inside, cut in edges:
        if not pts:
            return None
        out = []
        prev = pts[-1]
        for cur in pts:
            if inside(cur):
                if not inside(prev):
                    out.append(cut(prev, cur))
                out.append(cur)
            elif inside(prev):
                out.append(cut(prev, cur))
            prev = cur
        pts = out
    if len(pts) < 3:
        return None
    return pts + [pts[0]]


def cross_x(p, q, x):
    t = (x - p[1]) / (q[1] - p[1])
    return (p[0] + t * (q[0] - p[0]), x)


def cross_y(p, q, y):
    t = (y - p[0]) / (q[0] - p[0])
    return (y, p[1] + t * (q[1] - p[1]))


def in_half_open(lat, lon, box):
    s, w, n, e = box
    return s <= lat < n and w <= lon < e


def cut_to_tile(feats, box):
    roads, buildings, areas, waterways, pois = feats
    t_roads = [r[:-1] + (piece,) for r in roads for piece in clip_line(r[-1], box)]
    t_water = [r[:-1] + (piece,) for r in waterways for piece in clip_line(r[-1], box)]
    t_areas = []
    for a in areas:
        ring = clip_ring(a[-1], box)
        if ring is not None:
            t_areas.append(a[:-1] + (ring,))
    t_build = [b for b in buildings if in_half_open(b[-1][0][0], b[-1][0][1], box)]
    t_pois = [p for p in pois if in_half_open(p[2], p[3], box)]
    return t_roads, t_build, t_areas, t_water, t_pois


# ------------------------------------------------------------------ areas

def point_in_ring(lat, lon, ring):
    inside = False
    for (y0, x0), (y1, x1) in zip(ring, ring[1:]):
        if (y0 > lat) != (y1 > lat):
            x = x0 + (lat - y0) * (x1 - x0) / (y1 - y0)
            if x > lon:
                inside = not inside
    return inside


def overpass(query):
    body = urllib.parse.urlencode({"data": query}).encode()
    last = None
    for attempt in range(6):
        url = bp.OVERPASS[attempt % len(bp.OVERPASS)]
        try:
            req = urllib.request.Request(url, data=body, headers={"User-Agent": "kite-map-tiles/1 (offline car app; CI build)"})
            with urllib.request.urlopen(req, timeout=300) as r:
                return json.loads(r.read())
        except Exception as ex:
            last = ex
            print(f"overpass: {url} failed: {ex}", file=sys.stderr)
            time.sleep(20 * (attempt + 1))
    raise SystemExit(f"Overpass failed: {last}")


def boundary_tiles(spec):
    """Tiles touching an OSM administrative boundary. The boundary is only used here, never shipped."""
    s, w, n, e = spec["near"]
    q = (f'[out:json][timeout:180];relation["boundary"="administrative"]["admin_level"="{spec["admin_level"]}"]'
         f'["name"~"^{spec["name"]}( district)?$",i]({s},{w},{n},{e});out geom;')
    data = overpass(q)
    best = None
    for el in data.get("elements", []):
        rings = bp.ring_from_members(el.get("members", []))
        if rings and (best is None or sum(map(len, rings)) > sum(map(len, best))):
            best = rings
    if not best:
        raise SystemExit(f"boundary not found: {spec}")
    lats = [p[0] for r in best for p in r]
    lons = [p[1] for r in best for p in r]
    out = []
    for la, lo in tiles_in_bbox(min(lats), min(lons), max(lats), max(lons)):
        box = tile_box(la, lo)
        hit = any(in_half_open(p[0], p[1], box) for r in best for p in r)
        if not hit:
            for i in range(6):
                for j in range(6):
                    lat = box[0] + (i + 0.5) * STEP / 6
                    lon = box[1] + (j + 0.5) * STEP / 6
                    if any(point_in_ring(lat, lon, r) for r in best):
                        hit = True
                        break
                if hit:
                    break
        if hit:
            out.append((la, lo))
    print(f"boundary {spec['name']}: {len(best)} ring(s), {len(out)} tiles", file=sys.stderr)
    return out


def area_tiles(area):
    if "boundary" in area:
        return boundary_tiles(area["boundary"])
    return tiles_in_bbox(*area["bbox"])


# ------------------------------------------------------------------ build

def build_tile(la, lo, out_dir, dem_cache, osm_cache, osm_json=None):
    tid = tile_id(la, lo)
    box = tile_box(la, lo)
    cached = os.path.join(osm_cache, tid + ".json") if osm_cache else None
    if osm_json:  # a saved Overpass answer (CI smoke test reuses the town's)
        with open(osm_json) as f:
            osm = json.load(f)
    elif cached and os.path.exists(cached):
        with open(cached) as f:
            osm = json.load(f)
    else:
        osm = bp.fetch_osm(*box)
        if cached:
            os.makedirs(osm_cache, exist_ok=True)
            with open(cached, "w") as f:
                json.dump(osm, f)
        time.sleep(30)  # be kind to the public Overpass servers (one slot per client)
    feats = cut_to_tile(bp.collect(osm), box)
    dem = bp.dem_grid(*box, dem_cache)
    data, stats = bp.write_pack(tid, box, feats, dem)
    path = os.path.join(out_dir, tid + ".kmap")
    with open(path, "wb") as f:
        f.write(data)
    stats["bytes"] = len(data)
    stats["sha256"] = hashlib.sha256(data).hexdigest()
    stats["osm"] = osm.get("osm3s", {}).get("timestamp_osm_base", "")
    print(tid, json.dumps(stats), flush=True)
    return tid, box, stats


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--areas", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "areas.json"))
    ap.add_argument("--out", default="out/tiles")
    ap.add_argument("--only", help="build just this tile id (smoke test), no catalog")
    ap.add_argument("--dem-cache", default=os.path.join(os.path.expanduser("~"), ".cache", "kite-dem"))
    ap.add_argument("--osm-cache", help="keep Overpass answers here (reruns are faster)")
    ap.add_argument("--osm-json", help="with --only: use this saved Overpass answer instead of fetching")
    ap.add_argument("--imagery", action="store_true",
                    help="also make each tile's satellite picture and land cover (build_imagery.py, MAP-PLAN M4)")
    ap.add_argument("--add-imagery", metavar="CATALOG",
                    help="add pictures to the tiles of a published catalog.json, without rebuilding the maps")
    ap.add_argument("--img-cache", help="keep the pictures here (reruns skip them; they change once a year)")
    ap.add_argument("--self-test", action="store_true")
    a = ap.parse_args()
    if a.self_test:
        self_test()
        return
    os.makedirs(a.out, exist_ok=True)
    if a.add_imagery:
        add_imagery(a.add_imagery, a.out, a.img_cache)
        return
    if a.only:
        build_tile(*parse_id(a.only), a.out, a.dem_cache, a.osm_cache, a.osm_json)
        return

    cfg = json.load(open(a.areas))
    areas = []
    wanted = {}
    for area in cfg["areas"]:
        tiles = area_tiles(area)
        areas.append((area, [tile_id(la, lo) for la, lo in tiles]))
        for t in tiles:
            wanted[tile_id(*t)] = t
    tiles = {}
    osm_dates = set()
    sat_years = set()
    if a.imagery:
        import build_imagery as bi
    for tid in sorted(wanted):
        tid, box, stats = build_tile(*wanted[tid], a.out, a.dem_cache, a.osm_cache)
        osm_dates.add(stats["osm"])
        tiles[tid] = {"s": box[0], "w": box[1], "n": box[2], "e": box[3],
                      "map": {"file": tid + ".kmap", "bytes": stats["bytes"], "sha256": stats["sha256"]},
                      "roads": stats["roads"], "buildings": stats["buildings"], "places": stats["places"]}
        if a.imagery:
            try:
                img = bi.build(tid, box, a.out, a.img_cache)
                tiles[tid]["sat"] = img["sat"]
                tiles[tid]["landcover"] = img["landcover"]
                sat_years.update(img.get("sat_years", []))
            except Exception as e:  # a tile without pictures still has its map
                print(f"::warning::{tid}: no pictures ({e})", flush=True)
    osm_dates = sorted(d for d in osm_dates if d)
    catalog = {
        "format": CATALOG_FORMAT,
        "built": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%MZ"),
        "osm": osm_dates[-1] if osm_dates else "",
        "credits": [bp.OSM_CREDIT, bp.DEM_CREDIT] + ([
            bi.SAT_CREDIT.format(years="–".join(sorted(sat_years)[:1] + sorted(sat_years)[-1:]) if sat_years else ""),
            bi.LC_CREDIT] if a.imagery else []),
        "licence": "The map files are offered under the Open Database License (ODbL 1.0).",
        "areas": [{"id": ar["id"], "name": ar["name"], "note": ar.get("note", ""), "tiles": ids,
                   "bytes": sum(tiles[t]["map"]["bytes"] for t in ids),
                   "sat_bytes": sum(tiles[t].get("sat", {}).get("bytes", 0) for t in ids),
                   "landcover_bytes": sum(tiles[t].get("landcover", {}).get("bytes", 0) for t in ids)}
                  for ar, ids in areas],
        "tiles": tiles,
    }
    with open(os.path.join(a.out, "catalog.json"), "w") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=1)
    for ar in catalog["areas"]:
        print(f"area {ar['id']}: {len(ar['tiles'])} tiles, map {ar['bytes'] / 1e6:.1f} MB, "
              f"satellite {ar['sat_bytes'] / 1e6:.1f} MB, land cover {ar['landcover_bytes'] / 1e6:.1f} MB")


def add_imagery(catalog_path, out_dir, img_cache):
    """Pictures for every tile of an existing catalog; writes the new catalog.json to out_dir."""
    import build_imagery as bi
    with open(catalog_path) as f:
        catalog = json.load(f)
    years = set()
    for tid in sorted(catalog["tiles"]):
        t = catalog["tiles"][tid]
        try:
            img = bi.build(tid, (t["s"], t["w"], t["n"], t["e"]), out_dir, img_cache)
        except Exception as e:
            print(f"::warning::{tid}: no pictures ({e})", flush=True)
            continue
        t["sat"] = img["sat"]
        t["landcover"] = img["landcover"]
        years.update(img.get("sat_years", []))
    ys = sorted(years)
    catalog["credits"] = [c for c in catalog.get("credits", []) if "Sentinel" not in c and "WorldCover" not in c] + [
        bi.SAT_CREDIT.format(years="–".join(ys[:1] + ys[-1:])), bi.LC_CREDIT]
    for ar in catalog["areas"]:
        ar["sat_bytes"] = sum(catalog["tiles"][t].get("sat", {}).get("bytes", 0) for t in ar["tiles"])
        ar["landcover_bytes"] = sum(catalog["tiles"][t].get("landcover", {}).get("bytes", 0) for t in ar["tiles"])
        print(f"area {ar['id']}: {len(ar['tiles'])} tiles, satellite {ar['sat_bytes'] / 1e6:.1f} MB, "
              f"land cover {ar['landcover_bytes'] / 1e6:.1f} MB")
    with open(os.path.join(out_dir, "catalog.json"), "w") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=1)


def self_test():
    box = (9.5, 76.5, 9.6, 76.6)
    # A line that crosses the tile: one piece, ends on the edges.
    pieces = clip_line([(9.55, 76.45), (9.55, 76.55), (9.55, 76.65)], box)
    assert len(pieces) == 1 and pieces[0][0] == (9.55, 76.5) and pieces[0][-1] == (9.55, 76.6), pieces
    # A line that leaves and comes back: two pieces.
    pieces = clip_line([(9.52, 76.55), (9.65, 76.55), (9.58, 76.55)], box)
    assert len(pieces) == 2, pieces
    # A line fully outside: nothing.
    assert clip_line([(9.7, 76.7), (9.8, 76.8)], box) == []
    # A square larger than the tile becomes the tile.
    ring = clip_ring([(9.4, 76.4), (9.4, 76.7), (9.7, 76.7), (9.7, 76.4), (9.4, 76.4)], box)
    assert ring is not None and len(ring) == 5, ring
    assert {round(p[0], 6) for p in ring} == {9.5, 9.6} and {round(p[1], 6) for p in ring} == {76.5, 76.6}, ring
    assert clip_ring([(9.7, 76.7), (9.7, 76.8), (9.8, 76.8), (9.7, 76.7)], box) is None
    # Tile names and boxes.
    assert tile_id(95, 765) == "n095e0765" and parse_id("n095e0765") == (95, 765)
    assert tiles_in_bbox(9.7, 76.2, 10.1, 76.6) == [(la, lo) for la in range(97, 101) for lo in range(762, 766)]
    assert in_half_open(9.5, 76.5, box) and not in_half_open(9.6, 76.55, box)
    # Point in polygon.
    sq = [(0, 0), (0, 1), (1, 1), (1, 0), (0, 0)]
    assert point_in_ring(0.5, 0.5, sq) and not point_in_ring(1.5, 0.5, sq)
    # A whole tile through the writer: clipped features stay inside.
    feats = bp.tiny_feats()
    cut = cut_to_tile(feats, (9.50, 76.50, 9.51, 76.51))
    assert len(cut[0]) == 1 and all(9.50 <= p[0] <= 9.51 for p in cut[0][0][-1]), cut[0]
    data, stats = bp.write_pack("n095e0765", (9.50, 76.50, 9.51, 76.51), cut, None, built="2026-12-17T00:00Z")
    assert stats["roads"] == 1 and stats["buildings"] == 0, stats
    print("tiles self-test ok")


if __name__ == "__main__":
    main()
