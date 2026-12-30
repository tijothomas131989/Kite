#!/usr/bin/env python3
"""Builds Kite's offline car catalogue and RTO list (plan 4.4, 4.5, and districts for 4.3).

Inputs: the owner's two SQLite files in tools/data/sources/ (D63):
  india_vehicles_master.sqlite         brands + vehicle_profiles (136 variants, 231 columns)
  india_states_districts_rto.sqlite    states_uts + districts + rto_offices

Outputs (small text files, read by pure Kotlin in the domain layer):
  app/src/main/assets/cars/catalogue.tsv        one variant per line, header row, checked columns only
  app/src/main/assets/cars/rto.tsv              CODE STATE DISTRICT OFFICE TYPE NOTE (state as CLDR code)
  app/src/main/assets/cars/cars.json            sources (sha256), counts, values dropped by the checks
  app/src/main/assets/places/in-districts-rto.tsv   STATE<TAB>District, for the profile's district picker

Only columns that differ car to car are shipped. Columns that hold one template value for
almost every car (red line, idle, top speed, oil and coolant capacity, gear ratios, tyre
pressures, colours, camera rig, 3D model, OBD PIDs) stay out: they are placeholders, not
facts about the car (docs/CAR-DATA.md). OBD PIDs also stay out because some are Mode 22,
which Kite never sends (CLAUDE.md rule 3).

Standard library only. Usage:
  build_cars.py [--sources DIR] [--assets DIR]
  build_cars.py --self-test
"""
import argparse
import hashlib
import json
import re
import sqlite3
import sys
from pathlib import Path

# The RTO file uses plate letters; the app keys states by Unicode CLDR code (assets/places/states.tsv).
PLATE_TO_CLDR = {"TG": "TS", "DD": "DH"}

# Shipped catalogue columns: (output name, source column, kind, low, high). Values outside
# the range are dropped (left empty) and counted, never guessed.
COLUMNS = [
    ("id", "profile_id", "text", None, None),
    ("brand", "Brand", "text", None, None),
    ("model", "model", "text", None, None),
    ("variant", "variant", "text", None, None),
    ("body", "body_type", "text", None, None),
    ("spec_year", "model_year", "int", 2000, 2100),
    ("fuel", "fuel_type", "text", None, None),
    ("gearbox", "transmission_type", "text", None, None),
    ("drive", "drive_type", "text", None, None),
    ("seats", "seat_count", "int", 2, 9),
    ("length_mm", "length_mm", "int", 2500, 6000),
    ("width_mm", "width_mm", "int", 1300, 2200),
    ("height_mm", "height_mm", "int", 1200, 2200),
    ("wheelbase_mm", "wheelbase_mm", "int", 1800, 3600),
    ("ground_mm", "ground_clearance_mm", "int", 100, 350),
    ("kerb_kg", "kerb_weight_kg", "int", 500, 3500),
    ("turning_m", "turning_radius_m", "num", 3.5, 8.0),
    ("boot_l", "boot_capacity_l", "int", 0, 2000),
    ("tyre_front", "front_tyre_size", "tyre", None, None),
    ("tyre_rear", "rear_tyre_size", "tyre", None, None),
    ("tank_l", "fuel_tank_capacity_l", "num", 15, 120),
    ("engine_cc", "displacement_cc", "int", 600, 7000),
    ("cylinders", "cylinders", "int", 2, 12),
    ("engine_code", "engine_code", "text", None, None),
    ("power_ps", "max_power_ps", "num", 20, 800),
    ("torque_nm", "max_torque_nm", "num", 50, 1000),
    ("kmpl", "fuel_economy_claimed_kmpl", "num", 5, 40),
    ("battery_kwh", "battery_capacity_kwh", "num", 10, 150),
    ("ev_range_km", "ev_range_km", "int", 100, 1000),
    ("colours", "body_colours", "colours", None, None),
]

# The month the owner's list was compiled (D64). Newer cars come in through "Ask Gemini".
LIST_UP_TO = "2026-12"


TYRE = re.compile(r"^[0-9]{3}/[0-9]{2} ?Z?R ?[0-9]{2}$")
RTO_CODE = re.compile(r"^([A-Z]{2}) ?([0-9]{2,3})([A-Z]?)$")


def clean_text(v):
    return " ".join(str(v).replace("\t", " ").split()) if v is not None else ""


def value(kind, v, low, high):
    """Returns (text, dropped)."""
    if v is None or v == "":
        return "", False
    if kind == "text":
        return clean_text(v), False
    if kind == "colours":
        # Names only, "|"-separated; the app draws a close screen colour from the name.
        names = [clean_text(n).replace("|", "/").replace("=", "-") for n in str(v).split(",")]
        return "|".join(n for n in names if n), False
    if kind == "tyre":
        t = clean_text(v)
        return (t, False) if TYRE.match(t) else ("", True)
    try:
        x = float(v)
    except (TypeError, ValueError):
        return "", True
    if x == 0 and kind != "text":
        return "", False  # 0 means "does not apply" in the source (an EV's tank, a petrol car's battery)
    if not (low <= x <= high):
        return "", True
    if kind == "int":
        return str(int(round(x))), False
    return ("%g" % round(x, 2)), False


def catalogue(db):
    c = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    cols = [r[1] for r in c.execute("pragma table_info(vehicle_profiles)")]
    missing = [src for _, src, *_ in COLUMNS if src not in cols]
    if missing:
        raise SystemExit(f"vehicle_profiles lacks columns {missing}")
    sel = ", ".join(f'"{src}"' for _, src, *_ in COLUMNS)
    rows, dropped, ids = [], {}, set()
    # A colour list that several brands share is a template, not the car's colours (docs/CAR-DATA.md).
    shared = {cl for (cl,) in c.execute(
        "select body_colours from vehicle_profiles where body_colours is not null group by body_colours having count(distinct Brand) > 1")}
    for r in c.execute(f"select {sel} from vehicle_profiles order by Brand, model, variant"):
        r = tuple(None if (name == "colours" and v in shared) else v for (name, *_), v in zip(COLUMNS, r))
        out = []
        for (name, _, kind, low, high), v in zip(COLUMNS, r):
            t, bad = value(kind, v, low, high)
            if bad:
                dropped.setdefault(name, []).append(f"{r[0]}={v}")
            out.append(t)
        if not out[0] or not out[1] or not out[2] or not out[3]:
            raise SystemExit(f"catalogue row without id/brand/model/variant: {r[:4]}")
        if out[0] in ids:
            raise SystemExit(f"duplicate profile id {out[0]}")
        ids.add(out[0])
        rows.append(out)
    brands = {b for (b,) in c.execute("select brand_name from brands")}
    unknown = sorted({row[1] for row in rows} - brands)
    if unknown:
        raise SystemExit(f"brands missing from the brands table: {unknown}")
    return rows, dropped


def cldr_states(states_tsv):
    out = {}
    for line in Path(states_tsv).read_text("utf-8").splitlines():
        f = line.split("\t")
        if len(f) >= 3 and f[0] == "IN":
            out[f[1]] = f[2]
    return out


def rto(db, india):
    """india: CLDR code -> name. Returns (offices, districts, problems)."""
    c = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    states = {}
    for sid, name, code, old in c.execute("select id, name, state_code, old_state_code from states_uts"):
        cldr = PLATE_TO_CLDR.get(code, code)
        if cldr not in india:
            raise SystemExit(f"state {name} ({code}) has no CLDR code in states.tsv")
        states[sid] = (cldr, code, old)
    districts = sorted(
        {(states[s][0], clean_text(n)) for s, n in c.execute("select state_id, name from districts")},
        key=lambda x: (x[0], x[1].lower()),
    )
    offices, problems, seen = [], [], set()
    q = """select r.state_id, r.rto_code, r.office_name, r.office_type, coalesce(r.notes, ''), coalesce(d.name, '')
           from rto_offices r left join districts d on d.id = r.district_id order by r.rto_code"""
    for sid, code, office, kind, note, dist in c.execute(q):
        m = RTO_CODE.match(clean_text(code))
        if not m:
            problems.append(f"odd code {code!r}")
            continue
        letters, num, suffix = m.groups()
        cldr, plate, old = states[sid]
        if letters not in (plate, old):
            problems.append(f"{code} is filed under {plate}")
            continue
        key = f"{letters}{int(num):02d}{suffix}"
        if key in seen:
            problems.append(f"duplicate {key}")
            continue
        seen.add(key)
        offices.append((key, cldr, clean_text(dist), clean_text(office), clean_text(kind), clean_text(note)))
    return offices, districts, problems


def sha256(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def write(assets, cat_rows, offices, districts, meta):
    cars = Path(assets) / "cars"
    cars.mkdir(parents=True, exist_ok=True)
    head = "\t".join(name for name, *_ in COLUMNS)
    (cars / "catalogue.tsv").write_text(head + "\n" + "".join("\t".join(r) + "\n" for r in cat_rows), "utf-8")
    (cars / "rto.tsv").write_text("".join("\t".join(r) + "\n" for r in offices), "utf-8")
    (cars / "cars.json").write_text(json.dumps(meta, indent=1, ensure_ascii=False) + "\n", "utf-8")
    (Path(assets) / "places" / "in-districts-rto.tsv").write_text("".join(f"{s}\t{n}\n" for s, n in districts), "utf-8")


def self_test():
    import tempfile
    d = Path(tempfile.mkdtemp())
    v = sqlite3.connect(d / "v.sqlite")
    v.execute("create table brands (id integer primary key, brand_name text, company_name text, country_of_origin text)")
    v.execute("insert into brands values (1, 'Maruti Suzuki', 'X', 'India')")
    cols = ", ".join(f'"{src}"' for _, src, *_ in COLUMNS)
    v.execute(f"create table vehicle_profiles ({cols})")
    base = {src: None for _, src, *_ in COLUMNS}
    base.update(profile_id="A", Brand="Maruti Suzuki", model="Swift", variant="ZXi\t1.2", model_year=2025,
                fuel_type="Petrol", front_tyre_size="185/65 R15", rear_tyre_size="185/65R15x",
                fuel_tank_capacity_l=37.0, displacement_cc=1197, max_power_ps=82.0, fuel_economy_claimed_kmpl=24.8,
                battery_capacity_kwh=0.0, length_mm=99999, seat_count=5, body_colours="Pearl White, Red")
    v.execute(f"insert into vehicle_profiles values ({', '.join('?' * len(COLUMNS))})", [base[src] for _, src, *_ in COLUMNS])
    v.execute("insert into brands values (2, 'Tata', 'Y', 'India')")
    base.update(profile_id="B", Brand="Tata", model="Nexon", body_colours="Pearl White, Red")
    v.execute(f"insert into vehicle_profiles values ({', '.join('?' * len(COLUMNS))})", [base[src] for _, src, *_ in COLUMNS])
    base.update(profile_id="C", Brand="Tata", model="Punch", body_colours="Tropical Mist, Calypso Red")
    v.execute(f"insert into vehicle_profiles values ({', '.join('?' * len(COLUMNS))})", [base[src] for _, src, *_ in COLUMNS])
    v.commit()
    rows, dropped = catalogue(d / "v.sqlite")
    by_id = {r[0]: dict(zip([n for n, *_ in COLUMNS], r)) for r in rows}
    row = by_id["A"]
    assert row["colours"] == "" and by_id["B"]["colours"] == "", "shared template dropped"
    assert by_id["C"]["colours"] == "Tropical Mist|Calypso Red", by_id["C"]
    assert row["variant"] == "ZXi 1.2", row
    assert row["tank_l"] == "37" and row["engine_cc"] == "1197" and row["kmpl"] == "24.8", row
    assert row["battery_kwh"] == "" and row["length_mm"] == "" and row["tyre_rear"] == "", row
    assert set(dropped) == {"length_mm", "tyre_rear"}, dropped  # rows A, B, C share the bad values
    r = sqlite3.connect(d / "r.sqlite")
    r.executescript("""
        create table states_uts (id integer primary key, name text, type text, state_code text, old_state_code text);
        create table districts (id integer primary key, state_id integer, name text);
        create table rto_offices (id integer primary key, state_id integer, district_id integer, rto_code text,
                                  office_name text, office_type text, notes text);
        insert into states_uts values (1, 'Kerala', 'State', 'KL', null), (2, 'Telangana', 'State', 'TG', 'TS');
        insert into districts values (1, 1, 'Kottayam'), (2, 2, 'Hyderabad');
        insert into rto_offices values (1, 1, 1, 'KL 05', 'Kottayam', 'RTO', null),
            (2, 1, 1, 'KL 33', 'Changanassery', 'SRTO', null), (3, 2, 2, 'TS 09', 'Hyderabad', 'RTO', 'old'),
            (4, 1, 1, 'KL5', 'Odd', 'RTO', null), (5, 1, null, 'TN 15M', 'Wrong state', 'RTO', null);
    """)
    offices, districts, problems = rto(d / "r.sqlite", {"KL": "Kerala", "TS": "Telangana"})
    assert offices == [("KL05", "KL", "Kottayam", "Kottayam", "RTO", ""), ("KL33", "KL", "Kottayam", "Changanassery", "SRTO", ""),
                       ("TS09", "TS", "Hyderabad", "Hyderabad", "RTO", "old")], offices
    assert districts == [("KL", "Kottayam"), ("TS", "Hyderabad")], districts
    assert len(problems) == 2, problems
    print("build_cars self-test ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--self-test", action="store_true")
    ap.add_argument("--sources", default="tools/data/sources")
    ap.add_argument("--assets", default="app/src/main/assets")
    a = ap.parse_args()
    if a.self_test:
        self_test()
        return
    src = Path(a.sources)
    vdb, rdb = src / "india_vehicles_master.sqlite", src / "india_states_districts_rto.sqlite"
    india = cldr_states(Path(a.assets) / "places" / "states.tsv")
    cat_rows, dropped = catalogue(vdb)
    offices, districts, problems = rto(rdb, india)
    if len(problems) > 20:
        raise SystemExit(f"too many RTO problems: {problems[:20]}")
    meta = {
        "format": 1,
        "list_up_to": LIST_UP_TO,
        "source": "Owner-supplied lists (D63), made with Google Gemini from public brochures and transport department lists; not checked line by line",
        "files": {vdb.name: sha256(vdb), rdb.name: sha256(rdb)},
        "counts": {"variants": len(cat_rows), "with_colours": sum(1 for r in cat_rows if r[-1]), "brands": len({r[1] for r in cat_rows}),
                   "models": len({(r[1], r[2]) for r in cat_rows}), "rto_offices": len(offices),
                   "districts": len(districts), "states": len({s for s, _ in districts})},
        "dropped_values": {k: len(v) for k, v in sorted(dropped.items())},
        "rto_problems": problems,
    }
    write(a.assets, cat_rows, offices, districts, meta)
    print(json.dumps(meta["counts"]), file=sys.stderr)
    if dropped:
        print("dropped:", json.dumps(dropped, indent=1), file=sys.stderr)
    if problems:
        print("rto problems:", problems, file=sys.stderr)


if __name__ == "__main__":
    main()
