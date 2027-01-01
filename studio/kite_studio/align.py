"""Where the four cameras really look, before anything is built from them (D192).

Two corrections, one after the other:

- The owner's dots, from Adjust cameras → Export in the app: the same warp the app's views use.
- A fine correction from the road itself. The front and rear cameras and the side ones see the
  same ground at the four corners. The same spot is found in both, and each camera's angles and
  focal length are moved a little until the two put it in one place. Then a line on the road runs
  on unbroken from one camera into the next. The heights stay as measured with a tape: the corners
  cannot tell them apart from the angles (fitted, one came out 16 cm off and the camera path worse).

Both are judged on moments the fit never saw, by how far apart two cameras put one spot of road.
"""

import copy
import json
import os

import cv2
import numpy as np
from scipy.optimize import least_squares
from scipy.spatial.transform import Rotation

from . import rig as rigs

# ---- the owner's dots: the app's ManualAlign, in Python --------------------------------------

# Where the app's dots start (metres, x right, y ahead): far left, far right, near right, near left.
START = [
    [(-2.2, 4.0), (2.2, 4.0), (1.4, 2.5), (-1.4, 2.5)],
    [(-1.4, -2.5), (1.4, -2.5), (2.2, -4.0), (-2.2, -4.0)],
    [(-2.6, 1.7), (-1.2, 1.7), (-1.2, -1.7), (-2.6, -1.7)],
    [(1.2, 1.7), (2.6, 1.7), (2.6, -1.7), (1.2, -1.7)],
]
NAMES = ["front", "rear", "left", "right"]
APP = np.array([[0.0, -1.0, 0.0], [1.0, 0.0, 0.0], [0.0, 0.0, 1.0]])  # Studio's car frame -> the app's


def find(path):
    """The newest alignment export at path (a file, or a folder looked through), as (file, data)."""
    if not path or not os.path.exists(path):
        return None
    files = [path] if os.path.isfile(path) else [os.path.join(d, f) for d, _, fs in os.walk(path) for f in fs if f.lower().endswith(".json")]
    found = []
    for name in sorted(files):
        try:
            with open(name, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            continue
        if isinstance(data, dict) and data.get("kite") == "camera alignment":
            found.append((str(data.get("made", "")), name, data))
    if not found:
        return None
    _, name, data = max(found, key=lambda e: e[:2])
    return name, data


def _quad(text, start):
    """A camera's four dots; the starting ones when the text is not a usable picture."""
    try:
        quad = [tuple(float(v) for v in pair.split(",")) for pair in text.split()]
    except (AttributeError, ValueError):
        return start
    if len(quad) != 4 or any(len(p) != 2 or not np.isfinite(p).all() for p in quad):
        return start
    for i in range(4):
        a, b, c = (np.array(quad[(i + n) % 4]) for n in range(3))
        if np.linalg.norm(b - a) < 0.3 or (b - a)[0] * (c - b)[1] - (b - a)[1] * (c - b)[0] > -0.02:
            return start  # folded or too thin: the app does the same
    return quad


def _pins(text):
    out = []
    for dot in (text or "").split():
        try:
            n = [float(v) for v in dot.split(",")]
        except ValueError:
            continue
        if len(n) == 5 and np.isfinite(n).all():
            out.append(n)
    return out[:24]


def homography(source, target):
    """h with h(source[k]) = target[k], positive in front at the four points; None if there is none."""
    rows, right = [], []
    for (x, y), (u, v) in zip(source, target):
        rows += [[x, y, 1, 0, 0, 0, -u * x, -u * y], [0, 0, 0, x, y, 1, -v * x, -v * y]]
        right += [u, v]
    try:
        h = np.append(np.linalg.solve(np.array(rows, float), np.array(right, float)), 1.0).reshape(3, 3)
    except np.linalg.LinAlgError:
        return None
    w = np.array([h[2] @ (x, y, 1) for x, y in source])
    if (np.abs(w) < 1e-9).any() or not ((w > 0).all() or (w < 0).all()):
        return None
    return h if w[0] > 0 else -h


def dots(rig, data):
    """The rig with the owner's dots in it, the names of the cameras whose dots were moved, and
    what could not be used."""
    out, moved, notes = copy.deepcopy(rig), [], []
    if data.get("format") not in (1, 2):
        return out, moved, [f"the alignment file has format {data.get('format')}, which this Studio cannot read"]
    sections = {key: data.get(key) or {} for key in ("corrected", "correctedAdded", "fisheye", "fisheyeAdded")}
    for i, name in enumerate(NAMES):
        cam = next(c for c in out["cameras"] if c["name"] == name)
        quad = _quad(sections["corrected"].get(name), START[i])
        pins = _pins(sections["correctedAdded"].get(name))
        corners_moved = np.abs(np.subtract(quad, START[i])).max() > 0.02
        if not corners_moved and not pins:
            if sections["fisheyeAdded"].get(name) or np.abs(np.subtract(_quad(sections["fisheye"].get(name), START[i]), START[i])).max() > 0.02:
                notes.append(f"{name}: dots were moved on the fisheye picture only; training uses the ones on the corrected picture")
            continue
        moved.append(name)
        plain = next(c for c in rig["cameras"] if c["name"] == name)
        app_position = APP @ plain["position"]
        if corners_moved:
            h = homography(quad, START[i])
            if h is not None:
                cx, cy, cz = app_position
                to_ray = np.array([[1, 0, -cx], [0, 1, -cy], [0, 0, -cz]], float)
                from_ray = np.array([[1, 0, -cx / cz], [0, 1, -cy / cz], [0, 0, -1 / cz]], float)
                cam["warp"] = APP.T @ (to_ray @ h @ from_ray) @ APP
        if pins:
            held = _held(rig, plain, cam, i, pins)
            if held is not None:
                cam["bend"] = held
            if held is None or len(held[0]) - 4 < len(pins):
                notes.append(f"{name}: {len(pins) - (0 if held is None else len(held[0]) - 4)} added dot(s) cannot be held, as in the app")
    return out, moved, notes


def _held(rig, plain, cam, index, pins):
    """The bend that holds the added dots (PinWarp): their own pixel at their place, no change at
    the corner dots."""
    ground = np.array([[y, -x, 0.0] for x, y in START[index]])
    x, y, _, _ = rigs.project(rig, plain, ground)
    at = [(a - cam["quarter"][0], b - cam["quarter"][1]) for a, b in zip(x, y)]
    shift = [(0.0, 0.0)] * 4
    for px, py, pz, u, v in pins:
        point = np.array([py, -px, pz])
        x, y, theta, _ = rigs.project(rig, cam, point[None])
        here = (float(x[0] - cam["quarter"][0]), float(y[0] - cam["quarter"][1]))
        if theta[0] > rig["max_theta"] or not (-160 <= here[0] <= 800 and -200 <= here[1] <= 560):
            continue
        if rigs.behind_body(rig, cam, point[None])[0] or any(np.hypot(here[0] - a, here[1] - b) < 1.0 for a, b in at):
            continue
        at.append(here)
        shift.append((u - here[0], v - here[1]))
    if len(at) == 4:
        return None
    at, shift = np.array(at), np.array(shift)
    r = np.linalg.norm(at[:, None] - at[None], axis=-1) / rigs.BEND_REACH
    bumps = np.where(r < 1.0, (1.0 - np.minimum(r, 1.0)) ** 4 * (4.0 * r + 1.0), 0.0)
    weights = np.linalg.solve(bumps, shift)
    return at[:, 0], at[:, 1], weights[:, 0], weights[:, 1]


# ---- the road both cameras see ---------------------------------------------------------------

# (end camera, side camera, forward or back, left or right)
CORNERS = [("front", "left", 1, 1), ("front", "right", 1, -1), ("rear", "left", -1, 1), ("rear", "right", -1, -1)]
CELL = 0.015  # metres a pixel of the flat picture of the road
SPAN = 3.6  # metres each corner's picture covers
BLOCK, SEARCH = 48, 28  # a patch of road looked for, and how far off it may be, in those pixels


def _road(rig, sx, sy):
    """Points on the road off one corner of the car, as a grid seen from above."""
    n = int(SPAN / CELL)
    step = np.arange(n) * CELL
    x = sx * (rig["body"]["x"] - 0.6 + step)[None, :].repeat(n, 0)
    y = sy * (rig["body"]["y"] - 0.3 + step)[:, None].repeat(n, 1)
    return np.stack([x, y, np.zeros_like(x)], -1)


def _sampler(rig, cam, points, own):
    x, y, _, ok = rigs.project(rig, cam, points)
    ok &= ~rigs.behind_body(rig, cam, points)
    xi = np.clip(np.round(x).astype(int), 0, rig["frame"][0] - 1)
    yi = np.clip(np.round(y).astype(int), 0, rig["frame"][1] - 1)
    return (x - 0.5).astype(np.float32), (y - 0.5).astype(np.float32), ok & ~own[yi, xi]


def _detail(picture):
    """The grain, shadow edges and markings, without the light and colour."""
    grey = cv2.cvtColor(picture, cv2.COLOR_BGR2GRAY).astype(np.float32)
    return grey - cv2.GaussianBlur(grey, (0, 0), 8)


def _peak(a, b, c):
    bend = a - 2 * b + c
    return 0.0 if abs(bend) < 1e-6 else 0.5 * (a - c) / bend


def _match(first, second, both, there):
    """(x, y, dx, dy): the patch of the first picture at (x, y) lies at (x+dx, y+dy) in the second."""
    out, n = [], first.shape[0]
    for y in range(SEARCH, n - BLOCK - SEARCH, BLOCK):
        for x in range(SEARCH, n - BLOCK - SEARCH, BLOCK):
            if both[y : y + BLOCK, x : x + BLOCK].mean() < 0.98:
                continue
            window = (slice(y - SEARCH, y + BLOCK + SEARCH), slice(x - SEARCH, x + BLOCK + SEARCH))
            patch = first[y : y + BLOCK, x : x + BLOCK]
            if not there[window].all() or patch.std() < 4:
                continue
            score = cv2.matchTemplate(second[window], patch, cv2.TM_CCOEFF_NORMED)
            _, best, _, (px, py) = cv2.minMaxLoc(score)
            if best < 0.45 or px in (0, 2 * SEARCH) or py in (0, 2 * SEARCH):
                continue
            others = score.copy()
            cv2.circle(others, (px, py), 8, -1, -1)
            if others.max() > 0.9 * best:  # it would fit elsewhere as well: says nothing
                continue
            dx = px - SEARCH + _peak(score[py, px - 1], best, score[py, px + 1])
            dy = py - SEARCH + _peak(score[py - 1, px], best, score[py + 1, px])
            out.append((x + BLOCK / 2, y + BLOCK / 2, dx, dy))
    return out


def matches(rig, frames, own=None):
    """Pairs of pixels that show one spot of road: {corner: (end camera's (N, 2), side camera's)}."""
    own = rigs.car_mask(rig) if own is None else own
    cams = {c["name"]: c for c in rig["cameras"]}
    out = {}
    for end, side, sx, sy in CORNERS:
        road = _road(rig, sx, sy)
        ax, ay, aok = _sampler(rig, cams[end], road, own)
        bx, by, bok = _sampler(rig, cams[side], road, own)
        found = []
        for frame in frames:
            first = _detail(cv2.remap(frame, ax, ay, cv2.INTER_LINEAR))
            second = _detail(cv2.remap(frame, bx, by, cv2.INTER_LINEAR))
            found += _match(first, second, aok & bok, bok)
        if not found:
            continue
        x, y, dx, dy = np.array(found).T
        pixels = []
        for name, u, v in ((end, x, y), (side, x + dx, y + dy)):
            cam = cams[name]
            point = np.stack([sx * (rig["body"]["x"] - 0.6 + (u - 0.5) * CELL), sy * (rig["body"]["y"] - 0.3 + (v - 0.5) * CELL), 0 * u], -1)
            px, py, _, _ = rigs.project(rig, cam, point)
            pixels.append(np.stack([px - cam["quarter"][0], py - cam["quarter"][1]], 1))
        out[(end, side)] = tuple(pixels)
    return out


# ---- the fine correction ----------------------------------------------------------------------

# turn about three axes (radians), focal length (share): how far each may well be off
SPREAD = np.array([np.radians(2.5)] * 3 + [0.03])


def moved_by(rig, params):
    """The rig with each camera turned and its focal length changed."""
    out = copy.deepcopy(rig)
    for cam, p in zip(out["cameras"], np.asarray(params).reshape(-1, len(SPREAD))):
        turn = Rotation.from_rotvec(p[:3]).as_matrix()
        cam["turn"] = turn @ cam["turn"] if "turn" in cam else turn
        cam["focal"] = cam["focal"] * (1 + float(p[3]))
    return out


def _ground(rig, cam, pixels):
    ray = rigs.rays(rig, cam, pixels[:, 0], pixels[:, 1])
    far = cam["position"][2] / np.maximum(-ray[:, 2], 0.03)
    return np.array(cam["position"][:2]) + ray[:, :2] * far[:, None]


def apart(rig, found):
    """How far apart (metres) the two cameras of each corner put one spot of road: {corner: (N, 2)}."""
    cams = {c["name"]: c for c in rig["cameras"]}
    return {k: _ground(rig, cams[k[0]], a) - _ground(rig, cams[k[1]], b) for k, (a, b) in found.items()}


def median_cm(rig, found):
    gaps = apart(rig, found)
    return 100 * float(np.median(np.linalg.norm(np.concatenate(list(gaps.values())), axis=1))) if gaps else float("nan")


def _fit(rig, found, start):
    cams = {c["name"]: c for c in rig["cameras"]}

    def residuals(params):
        there = moved_by(rig, params)
        here = {c["name"]: c for c in there["cameras"]}
        out = []
        for (end, side), (a, b) in found.items():
            first, second = _ground(there, here[end], a), _ground(there, here[side], b)
            # as an angle, so that far spots do not outweigh near ones
            range_ = np.maximum(np.linalg.norm(first - cams[end]["position"][:2], axis=1), np.linalg.norm(second - cams[side]["position"][:2], axis=1))
            out.append(((first - second) / np.maximum(range_, 1.0)[:, None]).ravel())
        out.append(params / np.tile(SPREAD, len(cams)) * 0.06)  # and stay near where it was measured
        return np.concatenate(out)

    return least_squares(residuals, start, loss="soft_l1", f_scale=0.02, x_scale=np.tile(SPREAD, len(cams))).x


def refine(rig, learn, rounds=3):
    """The rig moved until the cameras agree on the road in these frames."""
    params, own = np.zeros(4 * len(SPREAD)), rigs.car_mask(rig)
    for _ in range(rounds):
        found = matches(moved_by(rig, params), learn, own)  # a better rig finds more of them
        if sum(len(a) for a, _ in found.values()) < 60:
            break
        params = _fit(rig, found, params)
    return moved_by(rig, params), params


def _joined(*sets):
    keys = {k for s in sets for k in s}
    return {k: tuple(np.concatenate([s[k][n] for s in sets if k in s]) for n in (0, 1)) for k in keys}


def correct(rig, kept, path=None, log=print, most=80, fit=True):
    """The rig everything else should use, and what was found, for the report.

    kept: [(number, frame)]. path: the alignment export, or a folder that holds it. fit: False to
    keep the measured cameras (with the dots) and only report how far apart the road comes out."""
    frames = [f for _, f in kept[:: max(1, len(kept) // most)]]
    learn, judge = frames[0::2], frames[1::2] or frames
    starts, report = {"as measured": rig}, {"dots": "no alignment file"}
    found = find(path)
    if found:
        name, data = found
        dotted, moved, notes = dots(rig, data)
        for note in notes:
            log(f"your dots: {note}")
        if moved:
            starts["with your dots"] = dotted
            log(f"your dots: read from {os.path.basename(name)}, moved on {', '.join(moved)}")
            report = {"dots": "read", "moved": moved}
        else:
            log(f"your dots: {os.path.basename(name)} holds no moved dot, so it changes nothing")
            report = {"dots": "file holds no moved dot"}
    fitted = {label: refine(start, learn) for label, start in starts.items()} if fit else {}
    # Judged on moments not fitted to, and on the same matches for all, whoever found them.
    test = _joined(*[matches(r, judge) for r in [*starts.values()] + [f[0] for f in fitted.values()]])
    if sum(len(a) for a, _ in test.values()) < 60:
        log("road between the cameras: too little road seen to check; the cameras are left as they are")
        return starts.get("with your dots", rig), {**report, "road_checked": False}
    gaps = {"as measured": median_cm(rig, test)}
    for label, start in starts.items():
        if label != "as measured":
            gaps[label] = median_cm(start, test)
        if fit:
            gaps[label + ", corrected"] = median_cm(fitted[label][0], test)
    for label, gap in gaps.items():
        log(f"road between the cameras, {label}: {gap:.1f} cm apart")
    choices = [(gaps[label + ", corrected"], label + ", corrected", fitted[label][0]) for label in fitted]
    choices += [(gaps[label], label, start) for label, start in starts.items()]
    # asked not to fit: the measured cameras, with the dots when there are any
    best = min(choices, key=lambda c: c[0]) if fit else choices[-1]
    # The owner asked for their dots: keep them unless they clearly make the road meet worse.
    mine = [c for c in choices if c[1].startswith("with your dots")]
    if mine and min(mine, key=lambda c: c[0])[0] <= 1.1 * best[0]:
        best = min(mine, key=lambda c: c[0])
    elif mine:
        log("your dots make the road meet worse than the automatic correction does, so they are not used")
    gap, label, chosen = best
    log(f"using the cameras {label}")
    report.update({"road_checked": True, "road_apart_cm": {k: round(v, 1) for k, v in gaps.items()}, "using": label})
    return chosen, report


def seen_from_above(rig, frame, metres=12.0, pixels=600):
    """The four cameras laid on the road with hard joins, so that a broken line shows."""
    step = metres / pixels
    at = (np.arange(pixels) + 0.5) * step - metres / 2
    x, y = np.meshgrid(-at, -at, indexing="ij")  # ahead is up, left is left
    points = np.stack([x, y, np.zeros_like(x)], -1)
    body, own = rig["body"], rigs.car_mask(rig)
    ahead, aside = np.abs(x) - body["x"], np.abs(y) - body["y"]
    cams = {c["name"]: c for c in rig["cameras"]}
    out = np.zeros((pixels, pixels, 3), np.uint8)
    regions = {
        "front": (x > 0) & (ahead > aside), "rear": (x <= 0) & (ahead > aside),
        "left": (y > 0) & (ahead <= aside), "right": (y <= 0) & (ahead <= aside),
    }
    for name, region in regions.items():
        mx, my, ok = _sampler(rig, cams[name], points, own)
        picture = cv2.remap(frame, mx, my, cv2.INTER_LINEAR)
        out[region & ok] = picture[region & ok]
    out[(ahead <= 0) & (aside <= 0)] = (40, 40, 40)
    return out
