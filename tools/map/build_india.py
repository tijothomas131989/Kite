#!/usr/bin/env python3
"""Maps for every district of India (owner, 18 Dec 2026; docs/MAP-PLAN.md M2b, D69).

The data is one OpenStreetMap extract of India (Geofabrik, ODbL), read locally:
no Overpass queries. The tiles are the same 0.1° .kmap files as build_tiles.py;
each district is one ZIP file of its tiles, so the app downloads, pauses and
resumes one file per district.

Steps (CI runs one job per state, .github/workflows/map-india.yml):
  plan     india.osm.pbf -> plan.json: states, their districts, each district's tiles
  state    india.osm.pbf + plan.json -> tiles, one ZIP per district, and a catalog piece
  catalog  catalog pieces (+ the published catalog for states not rebuilt) -> catalog.json

Usage:
  build_india.py plan --pbf india.osm.pbf --out plan.json
  build_india.py state --pbf kl.osm.pbf --plan plan.json --state KL --out out/KL [--img-cache out/img]
           (--pbf may be the whole extract or a cut of the state's box with a margin, see map-india.yml)
  build_india.py catalog --pieces out/pieces --previous prev/catalog.json --out out/catalog.json
  build_india.py --self-test

Tools (CI only, not in the app): pyosmium (BSD-2), shapely (BSD-3).
"""
import argparse
import datetime
import glob
import hashlib
import json
import math
import os
import re
import sys
import zipfile
from multiprocessing import Pool

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_pack as bp  # noqa: E402
import build_tiles as bt  # noqa: E402

CATALOG_FORMAT = 2
REPO = "tijothomas131989/Kite"
STEP = bt.STEP

# ISO 3166-2:IN codes (current ones) by the names OpenStreetMap uses; for boundaries without the ISO tag.
STATES = {
    "andaman and nicobar islands": "AN", "andhra pradesh": "AP", "arunachal pradesh": "AR", "assam": "AS",
    "bihar": "BR", "chandigarh": "CH", "chhattisgarh": "CG",
    "dadra and nagar haveli and daman and diu": "DH", "delhi": "DL", "national capital territory of delhi": "DL",
    "goa": "GA", "gujarat": "GJ", "himachal pradesh": "HP", "haryana": "HR", "jharkhand": "JH",
    "jammu and kashmir": "JK", "karnataka": "KA", "kerala": "KL", "ladakh": "LA", "lakshadweep": "LD",
    "maharashtra": "MH", "meghalaya": "ML", "manipur": "MN", "madhya pradesh": "MP", "mizoram": "MZ",
    "nagaland": "NL", "odisha": "OD", "punjab": "PB", "puducherry": "PY", "rajasthan": "RJ", "sikkim": "SK",
    "tamil nadu": "TN", "telangana": "TG", "tripura": "TR", "uttar pradesh": "UP", "uttarakhand": "UK",
    "west bengal": "WB",
}
# Older ISO codes still found on some boundaries -> the current ones.
# A state whose own outline does not close in OpenStreetMap (a disputed border) is rebuilt
# from its districts: those left without a state whose middle lies in this box (s, w, n, e).
FALLBACK_BOX = {"AR": (26.6, 91.5, 29.6, 97.5)}
FALLBACK_NAME = {"AR": "Arunachal Pradesh"}

OLD_CODES = {"CT": "CG", "OR": "OD", "TS": "TG", "UT": "UK", "DD": "DH", "DN": "DH"}


def english(tags):
    return (tags.get("name:en") or tags.get("name") or "").strip()


def district_name(n):
    return re.sub(r"\s+(district|District|DISTRICT)$", "", n).strip()


def slug(n):
    return re.sub(r"[^a-z0-9]+", "-", n.lower()).strip("-") or "x"


def state_code(tags):
    iso = tags.get("ISO3166-2", "")
    if iso.startswith("IN-") and len(iso) >= 5:
        c = iso[3:].upper()
        return OLD_CODES.get(c, c)
    return STATES.get(english(tags).lower())


# ------------------------------------------------------------------ plan

def read_boundaries(pbf):
    """Admin areas of level 4 (states) and 5 (districts) as shapely shapes, with their tags."""
    import osmium
    from shapely.geometry import MultiPolygon, Polygon
    states, districts = [], []
    fp = (osmium.FileProcessor(pbf)
          .with_areas(osmium.filter.TagFilter(("boundary", "administrative")))
          .with_filter(osmium.filter.TagFilter(("boundary", "administrative"))))
    for o in fp:
        if not o.is_area() or o.from_way():
            continue
        level = o.tags.get("admin_level")
        if level not in ("4", "5"):
            continue
        polys = []
        for outer in o.outer_rings():
            ring = [(n.lon, n.lat) for n in outer]
            holes = [[(n.lon, n.lat) for n in inner] for inner in o.inner_rings(outer)]
            if len(ring) >= 4:
                polys.append(Polygon(ring, holes))
        if not polys:
            continue
        shape = MultiPolygon(polys).buffer(0)
        tags = {t.k: t.v for t in o.tags}
        (states if level == "4" else districts).append((tags, shape))
    return states, districts


def osm_date(pbf):
    """Data date of the extract (Geofabrik writes it into the file header)."""
    import osmium
    try:
        r = osmium.io.Reader(pbf, osmium.osm.osm_entity_bits.NOTHING)
        h = r.header()
        r.close()
        return h.get("osmosis_replication_timestamp", "")
    except Exception as ex:
        print(f"no data date in {pbf}: {ex}", file=sys.stderr)
        return ""


def tiles_of(shape):
    """0.1° tiles that touch the shape, as (lat10, lon10)."""
    from shapely.geometry import box
    from shapely.prepared import prep
    p = prep(shape)
    w, s, e, n = shape.bounds
    out = []
    for la, lo in bt.tiles_in_bbox(s, w, n, e):
        b = bt.tile_box(la, lo)
        if p.intersects(box(b[1], b[0], b[3], b[2])):
            out.append((la, lo))
    return out


def plan(pbf, out_path):
    states_raw, districts_raw = read_boundaries(pbf)
    states = {}
    for tags, shape in states_raw:
        code = state_code(tags)
        if not code:
            continue  # a neighbouring country's region at the edge of the extract
        name = english(tags)
        if code in states and states[code]["shape"].area >= shape.area:
            continue
        states[code] = {"code": code, "name": name, "shape": shape, "districts": []}
    print(f"plan: {len(states)} states and union territories", file=sys.stderr)
    orphans = []
    for tags, shape in districts_raw:
        pt = shape.representative_point()
        home = next((st for st in states.values() if st["shape"].contains(pt)), None)
        if home is None:
            orphans.append((tags, shape, pt))
            continue
        home["districts"].append((district_name(english(tags)), shape))
    for code, (bs, bw, bn, be) in FALLBACK_BOX.items():
        if code in states:
            continue
        mine = [(t, sh) for t, sh, pt in orphans if bs <= pt.y <= bn and bw <= pt.x <= be]
        if not mine:
            print(f"plan: {code} has no outline and no districts in OpenStreetMap; left out", file=sys.stderr)
            continue
        from shapely.ops import unary_union
        states[code] = {"code": code, "name": FALLBACK_NAME[code], "shape": unary_union([sh for _, sh in mine]),
                        "districts": [(district_name(english(t)), sh) for t, sh in mine]}
        print(f"plan: {code} rebuilt from {len(mine)} districts (its own outline does not close)", file=sys.stderr)
    left = [english(t) for t, sh, pt in orphans if not any(st["shape"].contains(pt) for st in states.values())]
    if left:
        print(f"plan: {len(left)} districts outside every state (other countries at the edge): {', '.join(sorted(left)[:20])}", file=sys.stderr)
    result = []
    for code in sorted(states):
        st = states[code]
        ds = st["districts"] or [(st["name"], st["shape"])]  # a UT without districts is one download
        seen = set()
        districts = []
        for name, shape in sorted(ds, key=lambda d: d[0].lower()):
            if not name:
                continue
            did = f"{code.lower()}-{slug(name)}"
            if did in seen:
                continue
            seen.add(did)
            tiles = [bt.tile_id(la, lo) for la, lo in tiles_of(shape)]
            if not tiles:
                continue
            w, s, e, n = shape.bounds
            districts.append({"id": did, "name": name, "s": round(s, 3), "w": round(w, 3), "n": round(n, 3), "e": round(e, 3),
                              "tiles": tiles})
        all_tiles = sorted({t for d in districts for t in d["tiles"]})
        result.append({"code": code, "name": st["name"], "districts": districts, "tiles": len(all_tiles)})
        print(f"plan: {code} {st['name']}: {len(districts)} districts, {len(all_tiles)} tiles", file=sys.stderr)
    # Biggest first, so the longest CI jobs start first.
    result.sort(key=lambda s: -s["tiles"])
    with open(out_path, "w") as f:
        json.dump({"osm": osm_date(pbf), "states": result}, f, ensure_ascii=False)
    print(f"plan: {sum(s['tiles'] for s in result)} tiles in all", file=sys.stderr)


# ------------------------------------------------------------------ state: sort the map data into tiles

def r7(p):
    return (round(p[0], 7), round(p[1], 7))


class Buckets:
    """Per-tile feature lists on disk (JSON lines), so a big state never sits in memory."""

    def __init__(self, folder, wanted):
        self.folder = folder
        self.wanted = wanted  # set of (lat10, lon10)
        self.mem = {}
        self.size = 0
        os.makedirs(folder, exist_ok=True)

    def add(self, key, kind, feat):
        line = json.dumps([kind, feat], separators=(",", ":"))
        self.mem.setdefault(key, []).append(line)
        self.size += len(line)
        if self.size > 300_000_000:
            self.flush()

    def flush(self):
        for (la, lo), lines in self.mem.items():
            with open(os.path.join(self.folder, bt.tile_id(la, lo) + ".jsonl"), "a") as f:
                f.write("\n".join(lines) + "\n")
        self.mem = {}
        self.size = 0

    def put(self, kind, feat):
        """kind: 0 road, 1 building, 2 area, 3 waterway, 4 place."""
        if kind == 4:
            key = (math.floor(feat[2] * 10 + 1e-9), math.floor(feat[3] * 10 + 1e-9))
            if key in self.wanted:
                self.add(key, kind, feat)
            return
        pts = feat[-1]
        if kind == 1:  # a building belongs to the tile of its first point
            key = (math.floor(pts[0][0] * 10 + 1e-9), math.floor(pts[0][1] * 10 + 1e-9))
            if key in self.wanted:
                self.add(key, kind, list(feat[:-1]) + [[r7(p) for p in pts]])
            return
        lats = [p[0] for p in pts]
        lons = [p[1] for p in pts]
        cells = bt.tiles_in_bbox(min(lats), min(lons), max(lats) + 1e-7, max(lons) + 1e-7)
        for key in cells:
            if key not in self.wanted:
                continue
            box = bt.tile_box(*key)
            if len(cells) == 1:
                self.add(key, kind, list(feat[:-1]) + [[r7(p) for p in pts]])
            elif kind == 2:
                ring = bt.clip_ring(pts, box)
                if ring is not None:
                    self.add(key, kind, list(feat[:-1]) + [[r7(p) for p in ring]])
            else:
                for piece in bt.clip_line(pts, box):
                    self.add(key, kind, list(feat[:-1]) + [[r7(p) for p in piece]])


def sort_into_tiles(pbf, wanted, folder, bbox):
    """Reads the map data of [bbox] from the extract and writes each tile's features to its bucket."""
    import osmium
    s, w, n, e = bbox
    keys = ("highway", "building", "waterway", "natural", "landuse", "leisure", "amenity", "shop")
    buckets = Buckets(folder, wanted)
    fp = (osmium.FileProcessor(pbf)
          .with_locations()
          .with_areas(osmium.filter.KeyFilter("building", "natural", "landuse", "leisure"))
          .with_filter(osmium.filter.KeyFilter(*keys)))
    count = 0
    for o in fp:
        try:
            if o.is_node():
                if not (s <= o.location.lat <= n and w <= o.location.lon <= e):
                    continue
                el = {"type": "node", "tags": {t.k: t.v for t in o.tags}, "lat": o.location.lat, "lon": o.location.lon}
            elif o.is_way():
                pts = [(nd.lat, nd.lon) for nd in o.nodes if nd.location.valid()]
                if len(pts) < 2 or not any(s <= p[0] <= n and w <= p[1] <= e for p in pts):
                    continue
                el = {"type": "way", "tags": {t.k: t.v for t in o.tags}, "geometry": [{"lat": a, "lon": b} for a, b in pts]}
            elif o.is_area():
                if o.from_way():
                    continue  # closed ways come as ways above
                members = []
                for outer in o.outer_rings():
                    members.append({"type": "way", "role": "outer", "geometry": [{"lat": nd.lat, "lon": nd.lon} for nd in outer]})
                if not members:
                    continue
                el = {"type": "relation", "tags": {t.k: t.v for t in o.tags}, "members": members}
            else:
                continue
        except osmium.InvalidLocationError:
            continue
        roads, buildings, areas, waterways, pois = bp.collect({"elements": [el]})
        for kind, lst in ((0, roads), (1, buildings), (2, areas), (3, waterways), (4, pois)):
            for f in lst:
                buckets.put(kind, f)
                count += 1
    buckets.flush()
    print(f"sorted {count} features into tiles", file=sys.stderr)


def read_bucket(path):
    feats = ([], [], [], [], [])
    if os.path.exists(path):
        with open(path) as f:
            for line in f:
                kind, ft = json.loads(line)
                if kind == 4:
                    feats[4].append(tuple(ft))
                else:
                    feats[kind].append(tuple(ft[:-1]) + ([tuple(p) for p in ft[-1]],))
    return feats


# ------------------------------------------------------------------ state: tiles and district files

_JOB = {}


def _init(folder, out_dir, dem_cache, img_cache, built):
    _JOB.update(folder=folder, out=out_dir, dem=dem_cache, img=img_cache, built=built)


def build_one(key):
    """Builds one tile. Any error comes back as a plain RuntimeError with the tile's name: some library
    errors cannot be sent between processes, and one of those once froze the whole pool for 5 hours."""
    try:
        return _build_one(key)
    except Exception as ex:
        raise RuntimeError(f"tile {bt.tile_id(*key)}: {type(ex).__name__}: {ex}") from None


def _build_one(key):
    tid = bt.tile_id(*key)
    box = bt.tile_box(*key)
    feats = bt.cut_to_tile(read_bucket(os.path.join(_JOB["folder"], tid + ".jsonl")), box)
    dem = bp.dem_grid(*box, _JOB["dem"]) if _JOB["dem"] else None
    data, stats = bp.write_pack(tid, box, feats, dem, built=_JOB["built"])
    with open(os.path.join(_JOB["out"], tid + ".kmap"), "wb") as f:
        f.write(data)
    files = {tid + ".kmap": data}
    # Satellite pictures and land cover only where CI already has them (Kottayam and Kochi today).
    if _JOB["img"]:
        for name in (tid + ".sat.webp", tid + ".klc"):
            src = os.path.join(_JOB["img"], name)
            if os.path.exists(src):
                with open(src, "rb") as f:
                    files[name] = f.read()
                with open(os.path.join(_JOB["out"], name), "wb") as f:
                    f.write(files[name])
    return tid, {name: {"bytes": len(b), "sha256": hashlib.sha256(b).hexdigest()} for name, b in files.items()}, stats


def zip_district(d, files_by_tile, out_dir, bundle_dir):
    """One ZIP per district: its tiles and a manifest with each file's size and SHA-256. Stored, not
    compressed: the tiles are compressed already, and the app reads stored entries fastest."""
    path = os.path.join(bundle_dir, d["id"] + ".zip")
    manifest = {"district": d["id"], "files": {}}
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        for t in d["tiles"]:
            for name, info in sorted(files_by_tile.get(t, {}).items()):
                z.write(os.path.join(out_dir, name), name)
                manifest["files"][name] = info
        z.writestr("manifest.json", json.dumps(manifest, separators=(",", ":")))
    with open(path, "rb") as f:
        data = f.read()
    return {"file": d["id"] + ".zip", "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
            "sat": sum(1 for t in d["tiles"] if t + ".sat.webp" in files_by_tile.get(t, {}))}


def build_state(pbf, plan_path, code, out, dem_cache, img_cache, jobs):
    with open(plan_path) as f:
        p = json.load(f)
    st = next(s for s in p["states"] if s["code"] == code)
    date = p.get("osm", "")
    tiles_dir = os.path.join(out, "tiles")
    bundle_dir = os.path.join(out, "bundles")
    buckets = os.path.join(out, "buckets")
    for d in (tiles_dir, bundle_dir):
        os.makedirs(d, exist_ok=True)
    wanted = {bt.parse_id(t) for d in st["districts"] for t in d["tiles"]}
    s = min(la for la, lo in wanted) / 10
    w = min(lo for la, lo in wanted) / 10
    n = (max(la for la, lo in wanted) + 1) / 10
    e = (max(lo for la, lo in wanted) + 1) / 10
    print(f"{code}: {len(st['districts'])} districts, {len(wanted)} tiles, box {s},{w},{n},{e}", file=sys.stderr)
    if not os.path.exists(os.path.join(buckets, "done")):
        sort_into_tiles(pbf, wanted, buckets, (s, w, n, e))
        open(os.path.join(buckets, "done"), "w").close()
    built = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%MZ")
    # Neighbouring tiles share a 1° height file: build them in that order.
    order = sorted(wanted, key=lambda k: (k[0] // 10, k[1] // 10, k))
    files_by_tile = {}
    with Pool(jobs, initializer=_init, initargs=(buckets, tiles_dir, dem_cache, img_cache, built)) as pool:
        for i, (tid, files, stats) in enumerate(pool.imap_unordered(build_one, order, chunksize=4)):
            files_by_tile[tid] = files
            if i % 200 == 0:
                print(f"{code}: {i + 1}/{len(order)} tiles ({tid} {json.dumps(stats)})", flush=True)
    districts = []
    for d in st["districts"]:
        info = zip_district(d, files_by_tile, tiles_dir, bundle_dir)
        districts.append({"id": d["id"], "name": d["name"], "s": d["s"], "w": d["w"], "n": d["n"], "e": d["e"],
                          "tiles": len(d["tiles"]),
                          "url": f"https://github.com/{REPO}/releases/download/maps-{code.lower()}/{info['file']}", **info})
        print(f"{d['id']}: {len(d['tiles'])} tiles, {info['bytes'] / 1e6:.1f} MB", flush=True)
    piece = {"code": code, "name": st["name"], "built": built, "osm": date, "districts": districts,
             "sat": any(d["sat"] for d in districts)}
    with open(os.path.join(out, f"piece-{code}.json"), "w") as f:
        json.dump(piece, f, ensure_ascii=False, indent=1)


# ------------------------------------------------------------------ catalog

def catalog(pieces_dir, previous, out_path):
    states = {}
    if previous and os.path.exists(previous):
        with open(previous) as f:
            prev = json.load(f)
        if prev.get("format") == CATALOG_FORMAT:
            states = {s["code"]: s for s in prev.get("states", [])}  # states not rebuilt this time stay
    for p in sorted(glob.glob(os.path.join(pieces_dir, "**", "piece-*.json"), recursive=True)):
        with open(p) as f:
            piece = json.load(f)
        states[piece["code"]] = piece
    ordered = sorted(states.values(), key=lambda s: s["name"].lower())
    osm = sorted(s.get("osm", "") for s in ordered if s.get("osm"))
    sat = any(s.get("sat") for s in ordered)
    import build_imagery as bi
    cat = {
        "format": CATALOG_FORMAT,
        "built": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%MZ"),
        "osm": osm[-1] if osm else "",
        "credits": [bp.OSM_CREDIT, bp.DEM_CREDIT] + ([bi.SAT_CREDIT.format(years="2023–2025"), bi.LC_CREDIT] if sat else []),
        "licence": "The map files are offered under the Open Database License (ODbL 1.0).",
        "states": ordered,
    }
    with open(out_path, "w") as f:
        json.dump(cat, f, ensure_ascii=False, separators=(",", ":"))
    n = sum(len(s["districts"]) for s in ordered)
    size = sum(d["bytes"] for s in ordered for d in s["districts"])
    print(f"catalog: {len(ordered)} states, {n} districts, {size / 1e9:.2f} GB", file=sys.stderr)


# ------------------------------------------------------------------ self-test

TEST_OSM = """<?xml version='1.0' encoding='UTF-8'?>
<osm version="0.6" generator="kite-test">
{nodes}
 <way id="1"><nd ref="1"/><nd ref="2"/><nd ref="3"/><nd ref="4"/><nd ref="1"/></way>
 <way id="2"><nd ref="5"/><nd ref="6"/><nd ref="7"/><nd ref="8"/><nd ref="5"/></way>
 <relation id="10"><member type="way" ref="1" role="outer"/>
  <tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="4"/>
  <tag k="name" v="Kerala"/><tag k="ISO3166-2" v="IN-KL"/></relation>
 <relation id="11"><member type="way" ref="2" role="outer"/>
  <tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="5"/>
  <tag k="name" v="Kottayam district"/></relation>
 <way id="20"><nd ref="20"/><nd ref="21"/><tag k="highway" v="primary"/><tag k="name" v="MC Road"/></way>
 <way id="21"><nd ref="22"/><nd ref="23"/><nd ref="24"/><nd ref="25"/><nd ref="22"/><tag k="building" v="yes"/></way>
 <node id="30" lat="9.555" lon="76.535"><tag k="amenity" v="fuel"/><tag k="name" v="Pump"/></node>
</osm>"""


def self_test():
    import tempfile
    pts = {1: (9.40, 76.40), 2: (9.40, 76.70), 3: (9.70, 76.70), 4: (9.70, 76.40),
           5: (9.50, 76.50), 6: (9.50, 76.62), 7: (9.58, 76.62), 8: (9.58, 76.50),
           20: (9.53, 76.52), 21: (9.53, 76.61),  # a road across two tiles
           22: (9.551, 76.531), 23: (9.551, 76.532), 24: (9.552, 76.532), 25: (9.552, 76.531)}
    nodes = "\n".join(f' <node id="{i}" lat="{la}" lon="{lo}"/>' for i, (la, lo) in pts.items())
    tmp = tempfile.mkdtemp()
    osm = os.path.join(tmp, "test.osm")
    with open(osm, "w") as f:
        f.write(TEST_OSM.format(nodes=nodes))
    plan(osm, os.path.join(tmp, "plan.json"))
    with open(os.path.join(tmp, "plan.json")) as f:
        p = json.load(f)
    st = p["states"][0]
    assert st["code"] == "KL" and st["name"] == "Kerala", st
    d = st["districts"][0]
    assert d["id"] == "kl-kottayam" and d["name"] == "Kottayam", d
    assert d["tiles"] == ["n095e0765", "n095e0766"], d["tiles"]
    build_state(osm, os.path.join(tmp, "plan.json"), "KL", os.path.join(tmp, "out"), None, None, 1)
    with open(os.path.join(tmp, "out", "piece-KL.json")) as f:
        piece = json.load(f)
    pd = piece["districts"][0]
    assert pd["url"].endswith("/maps-kl/kl-kottayam.zip") and pd["tiles"] == 2, pd
    with zipfile.ZipFile(os.path.join(tmp, "out", "bundles", "kl-kottayam.zip")) as z:
        names = sorted(z.namelist())
        assert names == ["manifest.json", "n095e0765.kmap", "n095e0766.kmap"], names
        man = json.loads(z.read("manifest.json"))
        for name, info in man["files"].items():
            assert hashlib.sha256(z.read(name)).hexdigest() == info["sha256"]
        assert all(i.compress_type == zipfile.ZIP_STORED for i in z.infolist())
    # The road was cut at the tile edge: a piece in each tile; the building and the pump in the first.
    a = read_bucket(os.path.join(tmp, "out", "buckets", "n095e0765.jsonl"))
    b = read_bucket(os.path.join(tmp, "out", "buckets", "n095e0766.jsonl"))
    assert len(a[0]) == 1 and len(b[0]) == 1 and len(a[1]) == 1 and len(a[4]) == 1, (a, b)
    assert max(q[1] for q in a[0][0][-1]) <= 76.6 + 1e-9 and min(q[1] for q in b[0][0][-1]) >= 76.6 - 1e-9
    catalog(os.path.join(tmp, "out"), None, os.path.join(tmp, "catalog.json"))
    with open(os.path.join(tmp, "catalog.json")) as f:
        c = json.load(f)
    assert c["format"] == 2 and c["states"][0]["districts"][0]["sha256"] == pd["sha256"], c
    assert district_name("Kottayam district") == "Kottayam" and slug("Sri Potti Sriramulu Nellore") == "sri-potti-sriramulu-nellore"
    assert state_code({"ISO3166-2": "IN-OR"}) == "OD" and state_code({"name": "Telangana"}) == "TG"
    print("india self-test ok")


def main():
    if "--self-test" in sys.argv:
        self_test()
        return
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    a1 = sub.add_parser("plan")
    a1.add_argument("--pbf", required=True)
    a1.add_argument("--out", required=True)
    a2 = sub.add_parser("state")
    a2.add_argument("--pbf", required=True)
    a2.add_argument("--plan", required=True)
    a2.add_argument("--state", required=True)
    a2.add_argument("--out", required=True)
    a2.add_argument("--dem-cache", default=os.path.join(os.path.expanduser("~"), ".cache", "kite-dem"))
    a2.add_argument("--img-cache")
    a2.add_argument("--jobs", type=int, default=os.cpu_count() or 2)
    a3 = sub.add_parser("catalog")
    a3.add_argument("--pieces", required=True)
    a3.add_argument("--previous")
    a3.add_argument("--out", required=True)
    a = ap.parse_args()
    if a.cmd == "plan":
        plan(a.pbf, a.out)
    elif a.cmd == "state":
        build_state(a.pbf, a.plan, a.state, a.out, a.dem_cache, a.img_cache, a.jobs)
    else:
        catalog(a.pieces, a.previous, a.out)


if __name__ == "__main__":
    main()
