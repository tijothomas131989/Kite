#!/usr/bin/env python3
"""Builds Kite's offline place lists (plan 4.3) into app/src/main/assets/places/.

  countries.tsv     CODE<TAB>Name                     Unicode CLDR (territory names, English)
  states.tsv        COUNTRY<TAB>CODE<TAB>Name         Unicode CLDR (top-level subdivisions, English)
  in-districts.tsv  STATE<TAB>District                India Post, All India Pincode Directory
  in-pins.tsv       PIN<TAB>district line (0-based)   same; the district most post offices of that PIN name
  places.json       sources, versions and counts

Licences: CLDR is Unicode-3.0. The pincode directory is published by the Department
of Posts on data.gov.in under the Government Open Data License - India (GODL), which
asks for a credit. Both credits are on the Licences screen.

Only the standard library is used. Usage:
  build_places.py --cldr-core DIR --cldr-names DIR --subdivisions en.xml [--pins FILE.csv] --out DIR

CLDR: npm cldr-core and cldr-localenames-full, and common/subdivisions/en.xml from the
unicode-org/cldr release tag of the same major version. Without --pins only the CLDR lists
are written (the pincode directory comes from data.gov.in, which must be reachable).
  build_places.py --self-test
"""
import argparse
import collections
import csv
import io
import json
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET
from pathlib import Path

# Pincode directory spellings that do not match the CLDR name.
STATE_ALIASES = {
    "the dadra and nagar haveli and daman and diu": "dh",
    "dadra and nagar haveli and daman and diu": "dh",
    "dadra and nagar haveli": "dh",
    "daman and diu": "dh",
    "andaman and nicobar": "an",
    "andaman and nicobar islands": "an",
    "pondicherry": "py",
    "orissa": "od",
    "uttaranchal": "uk",
    "delhi": "dl",
    "jammu and kashmir": "jk",
    "jammu & kashmir": "jk",
}


def plain(s):
    """Lower case, no accents, '&' as 'and', single spaces."""
    s = unicodedata.normalize("NFKD", s)
    s = "".join(c for c in s if not unicodedata.combining(c))
    s = s.replace("&", " and ").lower()
    return re.sub(r"[^a-z0-9]+", " ", s).strip()


def display(s):
    """CLDR keeps a few long vowels (Telangāna); Indian forms and road signs do not."""
    s = unicodedata.normalize("NFKD", s)
    return unicodedata.normalize("NFC", "".join(c for c in s if not unicodedata.combining(c)))


def title(s):
    """KOTTAYAM -> Kottayam; Y.S.R. KADAPA -> Y.S.R. Kadapa; keeps 'and', 'of' small."""
    words = []
    for w in s.strip().split():
        if "." in w and len(w) <= 6:
            words.append(w.upper())
        elif w.lower() in ("and", "of", "the") and words:
            words.append(w.lower())
        else:
            words.append("-".join(p[:1].upper() + p[1:].lower() for p in w.split("-")))
    return " ".join(words)


def countries(cldr_core, cldr_names):
    info = json.loads((Path(cldr_core) / "supplemental/territoryInfo.json").read_text("utf-8"))["supplemental"]["territoryInfo"]
    names = json.loads((Path(cldr_names) / "main/en/territories.json").read_text("utf-8"))["main"]["en"]["localeDisplayNames"]["territories"]
    out = [(c, display(names[c])) for c in info if re.fullmatch(r"[A-Z]{2}", c) and c in names]
    return sorted(out, key=lambda x: plain(x[1]))


def states(cldr_core, subdivisions_xml):
    contain = json.loads((Path(cldr_core) / "supplemental/subdivisionContainment.json").read_text("utf-8"))["supplemental"]["subdivisionContainment"]
    root = ET.parse(subdivisions_xml).getroot()
    names = {e.get("type"): e.text for e in root.iter("subdivision") if e.text and not e.get("alt")}
    out = []
    for country, v in contain.items():
        if not re.fullmatch(r"[A-Z]{2}", country):
            continue
        for code in v.get("_contains", []):
            if code in names:
                out.append((country, code[2:].upper(), display(names[code])))
    return sorted(out, key=lambda x: (x[0], plain(x[2])))


def read_pins(text):
    """Rows of (pin, district, state name) from the directory CSV (column names vary a little)."""
    rows = csv.DictReader(io.StringIO(text))
    cols = {plain(c).replace(" ", ""): c for c in rows.fieldnames or []}

    def col(*names):
        for n in names:
            if n in cols:
                return cols[n]
        raise SystemExit(f"pins CSV: no column {names[0]} (has {list(cols)})")

    c_pin, c_dist, c_state = col("pincode", "pin"), col("district", "districtname"), col("statename", "state")
    for r in rows:
        pin, dist, state = (r.get(c_pin) or "").strip(), (r.get(c_dist) or "").strip(), (r.get(c_state) or "").strip()
        if re.fullmatch(r"[1-9][0-9]{5}", pin) and dist and state and dist.upper() != "NA" and state.upper() != "NA":
            yield pin, dist, state


def pins(rows, india_states):
    """india_states: [(code, name)]. Returns (districts [(state, name)], pins [(pin, index)], unknown state names)."""
    by_name = {plain(n): c for c, n in india_states}
    by_name.update({k: v.upper() for k, v in STATE_ALIASES.items()})
    votes = collections.defaultdict(collections.Counter)
    unknown = collections.Counter()
    for pin, dist, state in rows:
        code = by_name.get(plain(state))
        if code is None:
            unknown[state] += 1
            continue
        votes[pin][(code, title(dist))] += 1
    districts = sorted({k for c in votes.values() for k in c}, key=lambda x: (x[0], plain(x[1])))
    index = {d: i for i, d in enumerate(districts)}
    out = []
    for pin in sorted(votes):
        best = sorted(votes[pin].items(), key=lambda kv: (-kv[1], kv[0]))[0][0]
        out.append((pin, index[best]))
    used = sorted({i for _, i in out})
    # Keep a district even when it wins no PIN: it still belongs in the state's list.
    return districts, out, dict(unknown), len(used)


def write(out_dir, ctry, sts, dists, pin_rows, meta):
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    (out / "countries.tsv").write_text("".join(f"{c}\t{n}\n" for c, n in ctry), "utf-8")
    (out / "states.tsv").write_text("".join(f"{c}\t{s}\t{n}\n" for c, s, n in sts), "utf-8")
    if pin_rows:
        (out / "in-districts.tsv").write_text("".join(f"{s}\t{n}\n" for s, n in dists), "utf-8")
        (out / "in-pins.tsv").write_text("".join(f"{p}\t{i}\n" for p, i in pin_rows), "utf-8")
    (out / "places.json").write_text(json.dumps(meta, indent=1, ensure_ascii=False) + "\n", "utf-8")


def self_test():
    assert title("KOTTAYAM") == "Kottayam"
    assert title("Y.S.R. KADAPA") == "Y.S.R. Kadapa"
    assert title("NORTH AND MIDDLE ANDAMAN") == "North and Middle Andaman"
    assert title("PURBI CHAMPARAN") == "Purbi Champaran"
    assert display("Telangāna") == "Telangana"
    assert plain("JAMMU & KASHMIR") == "jammu and kashmir"
    csv_text = (
        "circlename,regionname,divisionname,officename,pincode,officetype,delivery,district,statename,latitude,longitude\n"
        "Kerala Circle,Central Region,Kottayam Division,Kottayam H.O,686001,HO,Delivery,KOTTAYAM,KERALA,9.59,76.52\n"
        "Kerala Circle,Central Region,Kottayam Division,Kanjikuzhy S.O,686001,SO,Delivery,KOTTAYAM,KERALA,9.59,76.54\n"
        "Kerala Circle,Central Region,Kottayam Division,Edge B.O,686001,BO,Delivery,IDUKKI,KERALA,9.6,76.6\n"
        "Kerala Circle,Central Region,Ernakulam Division,Ernakulam H.O,682011,HO,Delivery,ERNAKULAM,KERALA,9.98,76.28\n"
        "X Circle,X,X,Odd,682012,BO,Delivery,NA,KERALA,,\n"
        "X Circle,X,X,Odd,12345,BO,Delivery,X,KERALA,,\n"
        "Telangana Circle,H,A,Kothimir B.O,504273,BO,Delivery,KUMURAM BHEEM ASIFABAD,TELANGANA,19.3,79.5\n"
        "Nowhere,X,X,Y,999999,BO,Delivery,Z,ATLANTIS,,\n"
    )
    india = [("KL", "Kerala"), ("TS", "Telangāna")]
    dists, pin_rows, unknown, used = pins(read_pins(csv_text), india)
    assert dists == [("KL", "Ernakulam"), ("KL", "Idukki"), ("KL", "Kottayam"), ("TS", "Kumuram Bheem Asifabad")], dists
    assert pin_rows == [("504273", 3), ("682011", 0), ("686001", 2)], pin_rows
    assert unknown == {"ATLANTIS": 1}, unknown
    assert used == 3
    print("build_places self-test ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--self-test", action="store_true")
    ap.add_argument("--cldr-core")
    ap.add_argument("--cldr-names")
    ap.add_argument("--subdivisions")
    ap.add_argument("--cldr-version", default="?")
    ap.add_argument("--pins")
    ap.add_argument("--pins-source", default="?")
    ap.add_argument("--out", default="app/src/main/assets/places")
    a = ap.parse_args()
    if a.self_test:
        self_test()
        return
    ctry = countries(a.cldr_core, a.cldr_names)
    sts = states(a.cldr_core, a.subdivisions)
    india = [(s, n) for c, s, n in sts if c == "IN"]
    dists, pin_rows, unknown, used = [], [], {}, 0
    if a.pins:
        text = Path(a.pins).read_bytes().decode("utf-8-sig", errors="replace")
        dists, pin_rows, unknown, used = pins(read_pins(text), india)
    if unknown:
        print("State names with no CLDR match (rows left out):", unknown, file=sys.stderr)
        if sum(unknown.values()) > 1000:
            raise SystemExit("too many rows with an unknown state")
    in_states = {s for s, _ in dists}
    meta = {
        "format": 1,
        "cldr": {"version": a.cldr_version, "licence": "Unicode-3.0", "credit": "Unicode CLDR, Unicode, Inc."},
        "pins": None if not a.pins else {
            "source": a.pins_source,
            "licence": "GODL-India",
            "credit": "All India Pincode Directory, Department of Posts, Government of India (data.gov.in, GODL-India)",
        },
        "counts": {"countries": len(ctry), "states": len(sts), "india_states_with_pins": len(in_states),
                   "districts": len(dists), "pins": len(pin_rows), "districts_with_pins": used},
    }
    write(a.out, ctry, sts, dists, pin_rows, meta)
    print(json.dumps(meta["counts"]))


if __name__ == "__main__":
    main()
