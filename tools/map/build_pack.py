#!/usr/bin/env python3
"""Build a Kite map file (.kmap) for one bounding box (docs/MAP-PLAN.md, D56).

Sources:
  - Roads, buildings, water, land use and places: OpenStreetMap through the
    Overpass API (ODbL, "© OpenStreetMap contributors").
  - Ground height: Copernicus DEM GLO-30 from its public AWS bucket.

Runs on GitHub Actions (or any machine with internet), never on the tablet.
The app only reads the finished file (data/map/KmapReader.kt).

Usage:
  build_pack.py --name "Kottayam" --bbox 9.555,76.48,9.625,76.56 --out kottayam.kmap
  build_pack.py --osm-json saved.json ...      # use a saved Overpass answer
  build_pack.py --tiny OUT                      # small made-up file for unit tests
  build_pack.py --self-test                     # round-trip check, no network
"""
import argparse
import datetime
import gzip
import io
import json
import math
import os
import struct
import sys
import time
import urllib.parse
import urllib.request

VERSION = 1
R = 6371008.8  # mean Earth radius in metres; the app uses the same number (LocalProjection.kt)

OVERPASS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]
DEM_URL = "https://copernicus-dem-30m.s3.amazonaws.com/{n}/{n}.tif"

OSM_CREDIT = "Map data © OpenStreetMap contributors, available under the Open Database License (ODbL 1.0): openstreetmap.org/copyright"
# The notice the Copernicus DEM page asks for when the data is adapted (we resample and shade it).
# Copernicus WorldDEM-30 "Full, Free & Open" licence (COP-DEM-GLO-30-F): notice (b) for adapted data,
# and the liability sentence it asks for in any notice covering redistribution.
DEM_CREDIT = ("Ground height produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH "
              "2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. "
              "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability "
              "for any use of the Copernicus WorldDEM-30.")

# ------------------------------------------------------------------ kinds
# The numbers are part of the file format: keep them in step with domain/model/MapPack.kt.

ROAD = {  # highway=* -> road class
    "motorway": 0, "motorway_link": 0,
    "trunk": 1, "trunk_link": 1,
    "primary": 2, "primary_link": 2,
    "secondary": 3, "secondary_link": 3,
    "tertiary": 4, "tertiary_link": 4,
    "unclassified": 5, "road": 5,
    "residential": 6, "living_street": 6,
    "service": 7,
    "track": 8,
    "footway": 9, "path": 9, "cycleway": 9, "pedestrian": 9, "steps": 9, "bridleway": 9,
}

BUILDING = {
    "house": 1, "detached": 1, "residential": 1, "bungalow": 1, "semidetached_house": 1, "hut": 1, "terrace": 1,
    "apartments": 2, "dormitory": 2,
    "commercial": 3, "retail": 3, "office": 3, "shop": 3, "supermarket": 3, "hotel": 3, "kiosk": 3,
    "industrial": 4, "warehouse": 4, "factory": 4,
    "church": 5, "temple": 5, "mosque": 5, "religious": 5, "chapel": 5, "cathedral": 5, "shrine": 5,
    "school": 6, "college": 6, "university": 6,
    "hospital": 7,
    "government": 8, "public": 8, "civic": 8, "train_station": 8, "transportation": 8,
}

# Areas: 0 water, 1 wetland, 2 park, 3 forest, 4 farmland, 5 grass, 6 residential,
# 7 commercial, 8 industrial, 9 other, 10 plantation
LANDUSE = {
    "farmland": 4, "paddy": 4, "meadow": 4, "orchard": 10, "plantation": 10, "farmyard": 4, "greenhouse_horticulture": 4,
    "forest": 3, "grass": 5, "village_green": 5, "recreation_ground": 2, "cemetery": 5,
    "residential": 6, "commercial": 7, "retail": 7, "industrial": 8, "railway": 9, "religious": 9,
    "basin": 0, "reservoir": 0, "aquaculture": 0,
}
NATURAL = {"water": 0, "wetland": 1, "wood": 3, "scrub": 3, "grassland": 5}
LEISURE = {"park": 2, "garden": 2, "pitch": 2, "stadium": 2, "playground": 2}

WATERWAY = {"river": 0, "canal": 1, "stream": 2, "drain": 3, "ditch": 3}

POI = [  # (tag, values, kind)
    ("amenity", {"fuel"}, 0),
    ("amenity", {"hospital", "clinic"}, 1),
    ("amenity", {"police"}, 2),
    ("amenity", {"school", "college", "university"}, 3),
    ("amenity", {"place_of_worship"}, 4),
    ("amenity", {"restaurant", "cafe", "fast_food"}, 5),
    ("shop", None, 6),
    ("amenity", {"bank", "atm"}, 7),
    ("amenity", {"pharmacy"}, 8),
    ("amenity", {"bus_station"}, 9),
    ("highway", {"bus_stop"}, 9),
    ("amenity", {"charging_station"}, 10),
]


def overpass_query(s, w, n, e):
    return f"""[out:json][timeout:240][bbox:{s},{w},{n},{e}];
(
  way[highway];
  way[building];
  relation[building][type=multipolygon];
  way[waterway~"^(river|canal|stream|drain|ditch)$"];
  way[natural~"^(water|wetland|wood|scrub|grassland)$"];
  relation[natural~"^(water|wetland|wood)$"][type=multipolygon];
  way[landuse];
  relation[landuse][type=multipolygon];
  way[leisure~"^(park|garden|pitch|stadium|playground)$"];
  node[amenity~"^(fuel|hospital|clinic|police|school|college|university|place_of_worship|restaurant|cafe|fast_food|bank|atm|pharmacy|bus_station|charging_station)$"];
  node[shop];
  node[highway=bus_stop];
);
out geom qt;"""


def fetch_osm(s, w, n, e, attempts=10):
    """Overpass answer for the box. The public servers are shared and busy: wait and retry
    (up to about 40 minutes), rotating between mirrors."""
    body = urllib.parse.urlencode({"data": overpass_query(s, w, n, e)}).encode()
    last = None
    for attempt in range(attempts):
        url = OVERPASS[attempt % len(OVERPASS)]
        try:
            req = urllib.request.Request(url, data=body, headers={"User-Agent": "kite-map-pack/1 (offline car app; CI build)"})
            with urllib.request.urlopen(req, timeout=300) as r:
                data = json.loads(r.read())
            if "elements" not in data:
                raise ValueError("no elements in the answer")
            if data.get("remark"):  # Overpass reports timeouts and memory limits here
                raise ValueError("server remark: " + str(data["remark"])[:200])
            print(f"overpass: {len(data['elements'])} elements from {url}", file=sys.stderr)
            return data
        except Exception as ex:  # busy servers answer 429/502/504: wait and try the next one
            last = ex
            print(f"overpass: {url} failed: {ex}", file=sys.stderr)
            time.sleep(min(30 * (attempt + 1), 300))
    raise SystemExit(f"Overpass failed: {last}")


# ------------------------------------------------------------------ geometry

class Proj:
    """Local flat projection around (lat0, lon0): metres east (x) and north (y)."""

    def __init__(self, lat0, lon0):
        self.lat0, self.lon0 = lat0, lon0
        self.k = math.pi / 180 * R
        self.c = math.cos(math.radians(lat0))

    def xy(self, lat, lon):
        return (lon - self.lon0) * self.c * self.k, (lat - self.lat0) * self.k


def ring_from_members(members, role="outer"):
    """Join the member ways of a multipolygon into closed rings (outer rings only)."""
    parts = [[(p["lat"], p["lon"]) for p in m["geometry"]] for m in members
             if m.get("type") == "way" and m.get("role", "outer") in (role, "") and m.get("geometry")]
    rings = []
    while parts:
        ring = parts.pop(0)
        changed = True
        while ring[0] != ring[-1] and changed:
            changed = False
            for i, p in enumerate(parts):
                if p[0] == ring[-1]:
                    ring += p[1:]
                elif p[-1] == ring[-1]:
                    ring += list(reversed(p))[1:]
                elif p[-1] == ring[0]:
                    ring = p[:-1] + ring
                elif p[0] == ring[0]:
                    ring = list(reversed(p))[:-1] + ring
                else:
                    continue
                parts.pop(i)
                changed = True
                break
        if len(ring) >= 4 and ring[0] == ring[-1]:
            rings.append(ring)
    return rings


def num(v):
    """'5', '5 m', '5.5' -> 5.5; anything else -> None."""
    if v is None:
        return None
    v = v.strip().lower().replace(",", ".")
    for suffix in (" m", "m", " metres", " meters"):
        if v.endswith(suffix):
            v = v[: -len(suffix)]
    try:
        return float(v)
    except ValueError:
        return None


def area_kind(t):
    if t.get("natural") in NATURAL:
        return NATURAL[t["natural"]]
    if t.get("landuse") in LANDUSE:
        return LANDUSE[t["landuse"]]
    if t.get("leisure") in LEISURE:
        return LEISURE[t["leisure"]]
    if "water" in t:
        return 0
    return None


def poi_kind(t):
    for key, values, kind in POI:
        v = t.get(key)
        if v is not None and (values is None or v in values):
            return kind
    return None


def collect(osm):
    """OSM JSON -> plain feature lists in lat/lon. Each list item: (attrs..., [(lat, lon), ...])."""
    roads, buildings, areas, waterways, pois = [], [], [], [], []
    for el in osm.get("elements", []):
        t = el.get("tags", {})
        typ = el["type"]
        if typ == "node":
            k = poi_kind(t)
            if k is not None:
                pois.append((k, t.get("name", ""), el["lat"], el["lon"]))
            continue
        if typ == "way":
            pts = [(p["lat"], p["lon"]) for p in el.get("geometry", [])]
            if len(pts) < 2:
                continue
            hw = t.get("highway")
            if hw in ROAD and t.get("area") != "yes":
                flags = 0
                one = t.get("oneway", "no")
                if one in ("yes", "1", "true") or hw in ("motorway", "motorway_link") or t.get("junction") == "roundabout":
                    flags |= 1
                if one == "-1":
                    flags |= 1
                    pts.reverse()
                if t.get("bridge", "no") not in ("no",):
                    flags |= 2
                if t.get("tunnel", "no") not in ("no",):
                    flags |= 4
                width = num(t.get("width"))
                lanes = num(t.get("lanes"))
                speed = num(t.get("maxspeed"))
                width = width if width is not None and 0 < width < 100 else 0.0
                lanes = int(lanes) if lanes is not None and 0 < lanes < 20 else 0
                speed = int(speed) if speed is not None and 0 < speed < 200 else 0
                roads.append((ROAD[hw], flags, width, lanes, speed, t.get("name") or t.get("ref", ""), pts))
                continue
            closed = pts[0] == pts[-1] and len(pts) >= 4
            if "building" in t and closed:
                buildings.append(building_attrs(t) + (pts,))
                continue
            if t.get("waterway") in WATERWAY:
                waterways.append((WATERWAY[t["waterway"]], t.get("name", ""), pts))
                continue
            k = area_kind(t)
            if k is not None and closed:
                areas.append((k, t.get("name", ""), pts))
        elif typ == "relation":
            rings = ring_from_members(el.get("members", []))
            if "building" in t:
                for ring in rings:
                    buildings.append(building_attrs(t) + (ring,))
                continue
            k = area_kind(t)
            if k is not None:
                for ring in rings:
                    areas.append((k, t.get("name", ""), ring))
    return roads, buildings, areas, waterways, pois


def building_attrs(t):
    height = num(t.get("height"))
    levels = num(t.get("building:levels"))
    kind = BUILDING.get(t.get("building"), 0)
    if kind == 0 and t.get("amenity") in ("hospital", "school", "place_of_worship"):
        kind = {"hospital": 7, "school": 6, "place_of_worship": 5}[t["amenity"]]
    # Mapping mistakes (negative or absurd values) count as "not mapped".
    height = height if height is not None and 0 < height < 1000 else 0.0
    levels = int(levels) if levels is not None and 0 < levels < 256 else 0
    return (height, levels, kind)


# ------------------------------------------------------------------ ground height

def dem_tile_name(lat_floor, lon_floor):
    ns = "N" if lat_floor >= 0 else "S"
    ew = "E" if lon_floor >= 0 else "W"
    return f"Copernicus_DSM_COG_10_{ns}{abs(lat_floor):02d}_00_{ew}{abs(lon_floor):03d}_00_DEM"


_DEM_MEM = {}  # the last few 1° height tiles, so neighbouring map tiles do not read the same file again


def load_dem_tile(name, cache):
    if name in _DEM_MEM:
        return _DEM_MEM[name]
    tile = _load_dem_tile(name, cache)
    if len(_DEM_MEM) >= 4:
        _DEM_MEM.pop(next(iter(_DEM_MEM)))
    _DEM_MEM[name] = tile
    return tile


def _load_dem_tile(name, cache):
    """One 1° Copernicus height file, downloaded once into [cache]. Parallel workers share the cache:
    each downloads to its own temporary name and renames it into place, so nobody reads a half-written
    file. A file that does not decode (a broken earlier download) is fetched again once."""
    import tifffile  # BSD-3, CI only
    os.makedirs(cache, exist_ok=True)
    path = os.path.join(cache, name + ".tif")
    for attempt in range(2):
        if not os.path.exists(path):
            part = f"{path}.{os.getpid()}.part"
            try:
                urllib.request.urlretrieve(DEM_URL.format(n=name), part)
                os.replace(part, path)
            except Exception as ex:  # open sea has no tile
                if os.path.exists(part):
                    os.remove(part)
                print(f"dem: {name} not available ({ex})", file=sys.stderr)
                return None
        try:
            with tifffile.TiffFile(path) as t:
                page = t.pages[0]
                scale = page.tags["ModelPixelScaleTag"].value
                tie = page.tags["ModelTiepointTag"].value
                return {"a": page.asarray(), "lon0": tie[3], "lat0": tie[4], "dx": scale[0], "dy": scale[1]}
        except Exception as ex:
            print(f"dem: {name} does not decode ({type(ex).__name__}: {ex}); try {attempt + 1} of 2", file=sys.stderr)
            try:
                os.remove(path)
            except OSError:
                pass
    print(f"dem: {name} left out (no ground height there)", file=sys.stderr)
    return None


def dem_grid(s, w, n, e, cache):
    """Ground heights on a 1 arc-second grid (about 30 m) covering the box, in decimetres."""
    step = 1.0 / 3600
    lat_top = math.ceil(n / step) * step
    lon_left = math.floor(w / step) * step
    rows = int(round((lat_top - s) / step)) + 2
    cols = int(round((e - lon_left) / step)) + 2
    tiles = {}
    values = []
    for r in range(rows):
        lat = lat_top - r * step
        for c in range(cols):
            lon = lon_left + c * step
            key = (math.floor(lat - 1e-9), math.floor(lon))
            if key not in tiles:
                tiles[key] = load_dem_tile(dem_tile_name(*key), cache)
            tile = tiles[key]
            v = -32768
            if tile is not None:
                tr = int(round((tile["lat0"] - lat) / tile["dy"]))
                tc = int(round((lon - tile["lon0"]) / tile["dx"]))
                a = tile["a"]
                if 0 <= tr < a.shape[0] and 0 <= tc < a.shape[1]:
                    h = float(a[tr, tc])
                    if -500 < h < 9000:
                        v = int(round(h * 10))
            values.append(v)
    return {"lat": lat_top, "lon": lon_left, "step": step, "rows": rows, "cols": cols, "dm": values}


# ------------------------------------------------------------------ writer

class Out:
    def __init__(self):
        self.b = io.BytesIO()

    def u8(self, v):
        self.b.write(struct.pack(">B", v))

    def u16(self, v):
        self.b.write(struct.pack(">H", v))

    def f64(self, v):
        self.b.write(struct.pack(">d", v))

    def i16(self, v):
        self.b.write(struct.pack(">h", v))

    def var(self, v):  # unsigned LEB128
        assert v >= 0
        while True:
            byte = v & 0x7F
            v >>= 7
            if v:
                self.u8(byte | 0x80)
            else:
                self.u8(byte)
                return

    def svar(self, v):  # zig-zag
        self.var((v << 1) ^ (v >> 63) if v < 0 else v << 1)

    def text(self, s):
        data = s.encode("utf-8")
        self.var(len(data))
        self.b.write(data)


def in_box(pts, s, w, n, e):
    la = [p[0] for p in pts]
    lo = [p[1] for p in pts]
    return max(la) >= s and min(la) <= n and max(lo) >= w and min(lo) <= e


def write_pack(name, box, feats, dem, built=None):
    s, w, n, e = box
    lat0, lon0 = (s + n) / 2, (w + e) / 2
    proj = Proj(lat0, lon0)
    roads, buildings, areas, waterways, pois = feats
    names = {"": 0}

    def name_id(t):
        if t not in names:
            names[t] = len(names)
        return names[t]

    def keep(lst):
        return [f for f in lst if in_box(f[-1], s, w, n, e)]

    roads, buildings, areas, waterways = keep(roads), keep(buildings), keep(areas), keep(waterways)
    pois = [p for p in pois if s <= p[2] <= n and w <= p[3] <= e]
    for f in roads:
        name_id(f[5])
    for f in areas + waterways:
        name_id(f[1])
    for p in pois:
        name_id(p[1])

    o = Out()
    o.b.write(b"KMAP")
    o.u16(VERSION)
    o.text(name)
    o.text(built or datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%MZ"))
    o.text(OSM_CREDIT + ("\n" + DEM_CREDIT if dem is not None else ""))
    for v in (lat0, lon0, s, w, n, e):
        o.f64(v)
    o.var(len(names))
    for t in sorted(names, key=names.get):
        o.text(t)

    def line(pts):
        dm = []
        for lat, lon in pts:
            x, y = proj.xy(lat, lon)
            q = (int(round(x * 10)), int(round(y * 10)))
            if not dm or dm[-1] != q:
                dm.append(q)
        o.var(len(dm))
        px = py = 0
        for x, y in dm:
            o.svar(x - px)
            o.svar(y - py)
            px, py = x, y

    o.u8(1)
    o.var(len(roads))
    for cls, flags, width, lanes, speed, nm, pts in roads:
        o.u8(cls)
        o.u8(flags)
        o.var(int(round(width * 10)))
        o.u8(min(lanes, 255))
        o.u8(min(speed, 255))
        o.var(names[nm])
        line(pts)

    o.u8(2)
    o.var(len(buildings))
    for height, levels, kind, pts in buildings:
        o.var(int(round(height * 10)))
        o.u8(levels)
        o.u8(kind)
        line(pts)

    o.u8(3)
    o.var(len(areas))
    for kind, nm, pts in areas:
        o.u8(kind)
        o.var(names[nm])
        line(pts)

    o.u8(4)
    o.var(len(waterways))
    for kind, nm, pts in waterways:
        o.u8(kind)
        o.var(names[nm])
        line(pts)

    o.u8(5)
    o.var(len(pois))
    for kind, nm, lat, lon in pois:
        o.u8(kind)
        o.var(names[nm])
        x, y = proj.xy(lat, lon)
        o.svar(int(round(x * 10)))
        o.svar(int(round(y * 10)))

    if dem is not None:
        # Section 6: decimetres in 16 bits (up to 3276.7 m). Higher ground (the Himalaya):
        # section 7, the same layout in whole metres (D85); readers before 0.4.4 do not know it.
        high = any(v != -32768 and not -32767 <= v <= 32767 for v in dem["dm"])
        o.u8(7 if high else 6)
        o.var(1)
        o.f64(dem["lat"])
        o.f64(dem["lon"])
        o.f64(dem["step"])
        o.var(dem["rows"])
        o.var(dem["cols"])
        vals = [v if v == -32768 else int(round(v / 10)) for v in dem["dm"]] if high else dem["dm"]
        o.b.write(struct.pack(f">{len(vals)}h", *vals))

    o.u8(0)
    stats = {"roads": len(roads), "buildings": len(buildings), "areas": len(areas),
             "waterways": len(waterways), "places": len(pois), "names": len(names),
             "dem": None if dem is None else f"{dem['rows']}x{dem['cols']}"}
    return gzip.compress(o.b.getvalue(), 9, mtime=0), stats


# ------------------------------------------------------------------ test data

TINY_BOX = (9.50, 76.50, 9.52, 76.52)


def tiny_feats():
    """Made-up features; app/src/test checks exactly these numbers."""
    roads = [
        (2, 1, 0.0, 2, 50, "MC Road", [(9.501, 76.501), (9.509, 76.509), (9.519, 76.519)]),
        (6, 2, 4.5, 0, 0, "", [(9.505, 76.515), (9.506, 76.516)]),
    ]
    buildings = [(0.0, 3, 1, [(9.510, 76.510), (9.510, 76.5101), (9.5101, 76.5101), (9.5101, 76.510), (9.510, 76.510)])]
    areas = [(0, "Kulam", [(9.511, 76.511), (9.511, 76.512), (9.512, 76.512), (9.511, 76.511)])]
    waterways = [(0, "Meenachil", [(9.500, 76.505), (9.520, 76.506)])]
    pois = [(0, "Fuel ★", 9.515, 76.515)]
    return roads, buildings, areas, waterways, pois


def tiny_high_dem():
    # The same grid on high ground: 5000..5080 m (stored in metres, section 7, D85).
    return dict(tiny_dem(), dm=[50000 + v * 100 for v in range(9)])


def tiny_dem():
    # 3 x 3 grid, 0.01° apart, heights 0..80 m from north-west to south-east.
    return {"lat": 9.52, "lon": 76.50, "step": 0.01, "rows": 3, "cols": 3, "dm": [v * 100 for v in range(9)]}


def self_test():
    data, stats = write_pack("Tiny", TINY_BOX, tiny_feats(), tiny_dem(), built="2026-12-17T00:00Z")
    raw = gzip.decompress(data)
    assert raw[:4] == b"KMAP", raw[:4]
    assert stats == {"roads": 2, "buildings": 1, "areas": 1, "waterways": 1, "places": 1, "names": 5, "dem": "3x3"}, stats
    assert raw[-1] == 0
    # Ground above 3276.7 m goes into section 7 in whole metres (D85); the tail is 3 x 3 big-endian shorts.
    high = dict(tiny_dem(), dm=[52000 + v * 10 for v in range(9)])
    raw = gzip.decompress(write_pack("Tiny", TINY_BOX, tiny_feats(), high, built="2026-12-17T00:00Z")[0])
    # tag, count, 3 doubles, rows, cols, 9 shorts, end mark: 47 bytes from the tag to the end.
    assert raw[-47] == 7, raw[-47]
    assert struct.unpack(">9h", raw[-19:-1])[0] == 5200, raw[-47:]
    # ring stitching: two halves of a square become one ring
    half1 = {"type": "way", "role": "outer", "geometry": [{"lat": 0, "lon": 0}, {"lat": 0, "lon": 1}, {"lat": 1, "lon": 1}]}
    half2 = {"type": "way", "role": "outer", "geometry": [{"lat": 0, "lon": 0}, {"lat": 1, "lon": 0}, {"lat": 1, "lon": 1}]}
    rings = ring_from_members([half1, half2])
    assert len(rings) == 1 and len(rings[0]) == 5, rings
    assert num("5 m") == 5.0 and num("7,5") == 7.5 and num("wide") is None
    assert building_attrs({"building": "house", "height": "-3", "building:levels": "2"}) == (0.0, 2, 1)
    assert building_attrs({"building": "yes", "height": "12 m"}) == (12.0, 0, 0)
    p = Proj(9.5, 76.5)
    x, y = p.xy(9.5 + 1 / 111.195, 76.5)
    assert abs(y - 1000) < 0.5 and abs(x) < 1e-6, (x, y)
    print("self-test ok", stats, len(data), "bytes")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--name")
    ap.add_argument("--bbox", help="south,west,north,east")
    ap.add_argument("--out")
    ap.add_argument("--osm-json", help="saved Overpass answer instead of fetching")
    ap.add_argument("--save-osm", help="also save the Overpass answer here")
    ap.add_argument("--dem-cache", default=os.path.join(os.path.expanduser("~"), ".cache", "kite-dem"))
    ap.add_argument("--no-dem", action="store_true", help="leave out ground height (until its licence is confirmed: D56)")
    ap.add_argument("--tiny", help="write the made-up test file here")
    ap.add_argument("--self-test", action="store_true")
    a = ap.parse_args()
    if a.self_test:
        self_test()
        return
    if a.tiny:
        data, stats = write_pack("Tiny", TINY_BOX, tiny_feats(), tiny_dem(), built="2026-12-17T00:00Z")
        with open(a.tiny, "wb") as f:
            f.write(data)
        print("tiny", stats, len(data), "bytes")
        high, _ = write_pack("Tiny high", TINY_BOX, tiny_feats(), tiny_high_dem(), built="2026-12-17T00:00Z")
        with open(os.path.join(os.path.dirname(a.tiny) or ".", "tiny-high.kmap"), "wb") as f:
            f.write(high)
        return
    s, w, n, e = (float(v) for v in a.bbox.split(","))
    if not (s < n and w < e) or (n - s) * (e - w) > 1.0:
        raise SystemExit("bbox must be south,west,north,east and at most about 1 square degree")
    if a.osm_json:
        with open(a.osm_json) as f:
            osm = json.load(f)
    else:
        osm = fetch_osm(s, w, n, e)
        if a.save_osm:
            with open(a.save_osm, "w") as f:
                json.dump(osm, f)
    feats = collect(osm)
    dem = None if a.no_dem else dem_grid(s, w, n, e, a.dem_cache)
    data, stats = write_pack(a.name, (s, w, n, e), feats, dem)
    with open(a.out, "wb") as f:
        f.write(data)
    stats["bytes"] = len(data)
    stats["osm_timestamp"] = osm.get("osm3s", {}).get("timestamp_osm_base", "")
    print(json.dumps(stats))


if __name__ == "__main__":
    main()
