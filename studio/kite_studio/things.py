"""People, vehicles and animals as solid shapes of their real size, where they were.

The still world is built without them (movers.py), so they leave no smears in it. Here each one
the detector found is put on the road where the foot of its box meets it, followed from moment to
moment, given the size its kind has, and painted with the colour the camera saw. It is a
stand-in, not a likeness: four fixed cameras never see its far side.
"""

import math
from dataclasses import dataclass, field

import numpy as np

from . import rig as rigs

FPS = 25.0  # the car unit's recordings
REACH = 25.0  # metres: further off, the foot of a box says too little about the distance
STILL = 2.0  # metres: a thing whose place never spread further than this stands there

# kind: (length, width, height) in metres
SIZES = {
    "person": (0.3, 0.55, 1.7), "bicycle": (1.7, 0.6, 1.1), "motorcycle": (2.0, 0.75, 1.15),
    "car": (3.9, 1.7, 1.55), "bus": (10.0, 2.5, 3.1), "truck": (6.5, 2.4, 2.8),
    "cat": (0.5, 0.2, 0.35), "dog": (0.9, 0.35, 0.65), "horse": (2.4, 0.7, 1.6),
    "sheep": (1.2, 0.5, 0.85), "cow": (2.2, 0.8, 1.4), "elephant": (5.0, 2.3, 3.0),
}
GROUPS = {"person": "person", "bicycle": "two", "motorcycle": "two", "car": "vehicle", "bus": "vehicle", "truck": "vehicle"}


def group(kind):
    return GROUPS.get(kind, "animal")


@dataclass
class Seen:
    """One thing in one picture, placed on the road in the car's own frame."""

    frame: int
    kind: str
    at: np.ndarray  # x forward, y left, metres
    score: float
    colour: tuple  # BGR
    cut: bool  # its foot is below the picture, so it is really nearer than it looks
    camera: str = ""


@dataclass
class Thing:
    kind: str
    colour: tuple
    still: bool
    poses: dict = field(default_factory=dict)  # frame -> (x, y, z of the road, heading), world


def ground_spot(view, u, v):
    """Where pixel (u, v) of a flat view meets the road, (x, y) in the car frame; None above it."""
    ray = view.rotation.T @ np.array([(u - rigs.VIEW_W / 2) / rigs.VIEW_F, (v - rigs.VIEW_H / 2) / rigs.VIEW_F, 1.0])
    if ray[2] > -0.02:
        return None
    t = view.position[2] / -ray[2]
    return view.position[:2] + ray[:2] * t


def sight(view, number, picture, boxes, names):
    """The detector's boxes in one flat view as things on the road."""
    out = []
    for x0, y0, x1, y1, score, kind in boxes:
        name = names[int(kind)]
        left, right = max(int(x0), 0), min(int(x1), rigs.VIEW_W)
        top, bottom = max(int(y0), 0), min(int(y1), rigs.VIEW_H)
        # mostly our own car, or outside the lens: not a thing out there
        if right - left < 4 or bottom - top < 4 or view.valid[top:bottom, left:right].mean() < 0.4:
            continue
        foot = min(y1, rigs.VIEW_H - 1)
        at = ground_spot(view, (x0 + x1) / 2, foot)
        if at is None or np.linalg.norm(at - view.position[:2]) > REACH:
            continue
        # the foot is its near side: the middle of it is half its width further on
        away = at - view.position[:2]
        at = at + away / max(np.linalg.norm(away), 1e-6) * SIZES[name][1] / 2
        w, h = right - left, bottom - top
        middle = picture[top + h * 3 // 10 : bottom - h * 3 // 10, left + w * 3 // 10 : right - w * 3 // 10]
        colour = tuple(int(c) for c in np.median(middle.reshape(-1, 3), 0))
        cut = y1 >= rigs.VIEW_H - 3
        out.append(Seen(number, name, at, float(score), colour, cut, view.camera))
    return out


def _same(a, b):
    if group(a.kind) != group(b.kind):
        return False
    if np.linalg.norm(a.at - b.at) < max(1.2, 0.6 * SIZES[a.kind][0]):
        return True
    # Two cameras agree much better on the direction of a thing than on how far it is.
    if a.camera == b.camera:
        return False
    turn = abs((math.atan2(a.at[1], a.at[0]) - math.atan2(b.at[1], b.at[0]) + math.pi) % (2 * math.pi) - math.pi)
    near, far = sorted((np.linalg.norm(a.at), np.linalg.norm(b.at)))
    return turn < math.radians(12) and far < 1.6 * max(near, 1.0)


def once(seen):
    """One moment's sightings with each thing once: two views often see the same one."""
    kept = []
    for s in sorted(seen, key=lambda s: (s.cut, np.linalg.norm(s.at), -s.score)):  # the nearer is judged better
        if not any(_same(k, s) for k in kept):
            kept.append(s)
    return kept


def _follow(moments):
    """Sightings in the world, moment by moment, joined into tracks: [(frame, world xy, z, car
    heading, sighting, range)]."""
    open_tracks, done = [], []
    for frame, car, seen in moments:
        heading = math.atan2(car[1, 0], car[0, 0])
        here = []
        for s in seen:
            world = car[:3, :3] @ np.array([s.at[0], s.at[1], 0.0]) + car[:3, 3]
            here.append((frame, world[:2], float(world[2]), heading, s, float(np.linalg.norm(s.at))))
        pairs = []
        for i, track in enumerate(open_tracks):
            last = track[-1]
            seconds = (frame - last[0]) / FPS
            for j, entry in enumerate(here):
                far = float(np.linalg.norm(entry[1] - last[1]))
                if group(entry[4].kind) == group(last[4].kind) and far < 1.5 + 0.12 * entry[5] + 10.0 * seconds:
                    pairs.append((far, i, j))
        taken_tracks, taken = set(), set()
        for _, i, j in sorted(pairs):
            if i not in taken_tracks and j not in taken:
                open_tracks[i].append(here[j])
                taken_tracks.add(i)
                taken.add(j)
        open_tracks += [[entry] for j, entry in enumerate(here) if j not in taken]
        still_open = []
        for track in open_tracks:
            (still_open if (frame - track[-1][0]) / FPS <= 1.5 else done).append(track)
        open_tracks = still_open
    return done + open_tracks


def _thing(track):
    votes = {}
    for entry in track:
        votes[entry[4].kind] = votes.get(entry[4].kind, 0.0) + entry[4].score
    kind = max(votes, key=votes.get)
    colour = tuple(int(c) for c in np.median([e[4].colour for e in track], 0))
    frames = [e[0] for e in track]
    xy = np.array([e[1] for e in track])
    z = np.array([e[2] for e in track])
    window = 6
    smooth = np.array([
        np.median(xy[[i for i in range(max(0, n - window), min(len(track), n + window + 1))]], 0) for n in range(len(track))
    ])
    # Judged where it was seen well: a far thing's place wobbles by metres and would seem to drive.
    ranges = np.array([e[5] for e in track])
    best = [i for i, e in enumerate(track) if ranges[i] <= max(12.0, np.median(ranges)) and not e[4].cut]
    best = best or list(range(len(track)))
    thing = Thing(kind, colour, float(np.linalg.norm(np.ptp(smooth[best], axis=0))) < STILL)
    if thing.still:
        at = np.median(xy[best], 0)
        # parked things stand along the road, which is the way we were heading
        heading = track[best[0]][3]
        for frame, height in zip(frames, z):
            thing.poses[frame] = (float(at[0]), float(at[1]), float(np.median(z)), heading)
        return thing
    heading = track[0][3]
    for n, frame in enumerate(frames):
        a, b = smooth[max(0, n - window)], smooth[min(len(frames) - 1, n + window)]
        if np.linalg.norm(b - a) > 0.4:
            heading = math.atan2(b[1] - a[1], b[0] - a[0])
        thing.poses[frame] = (float(smooth[n][0]), float(smooth[n][1]), float(z[n]), heading)
    return thing


def build(found, car_path, least=3):
    """found: {frame: [Seen]}. car_path: frame -> world_from_car. Returns the things seen at least
    `least` moments (one false find is not a thing)."""
    moments = [(f, car_path[f], once(found.get(f, []))) for f in sorted(car_path)]
    things = [_thing(t) for t in _follow(moments) if len(t) >= least]
    # A parked thing lost from sight and found again is still the one thing.
    out = []
    for t in sorted(things, key=lambda t: -len(t.poses)):
        if t.still:
            x, y = next(iter(t.poses.values()))[:2]
            if any(o.still and group(o.kind) == group(t.kind) and math.dist((x, y), next(iter(o.poses.values()))[:2]) < max(1.5, 0.6 * SIZES[o.kind][0]) for o in out):
                continue
        out.append(t)
    return out


def _box(x0, x1, y0, y1, z0, z1, colour):
    """The five seen faces of a box, each lit from above."""
    low = [(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0)]
    high = [(x, y, z1) for x, y, _ in low]
    sides = [([low[i], low[(i + 1) % 4], high[(i + 1) % 4], high[i]], shade) for i, shade in enumerate((0.62, 0.85, 0.74, 0.55))]
    return [(corners, tuple(int(c * shade) for c in colour), 0.97) for corners, shade in sides + [(high, 1.0)]]


def shape(kind, colour):
    """The kind's shape in its own frame: x forward, y left, z up from the road."""
    length, width, height = SIZES[kind]
    x, y = length / 2, width / 2
    dark, glass = (30, 30, 30), (95, 75, 55)
    if kind in ("car", "bus", "truck"):
        radius = 0.31 if kind == "car" else 0.5
        wheels = []
        for wx in (x - 2 * radius, radius * 2 - x):
            for side in (1, -1):
                wheels += _box(wx - radius, wx + radius, side * y - 0.2, side * y + 0.02, 0.0, 2 * radius, dark)
        if kind == "car":
            return (wheels + _box(-x, x, -y, y, 0.35, 0.95, colour)
                    + _box(-0.32 * length, 0.14 * length, -y + 0.08, y - 0.08, 0.95, height - 0.08, glass)
                    + _box(-0.30 * length, 0.08 * length, -y + 0.14, y - 0.14, height - 0.08, height, colour))
        if kind == "bus":
            return (wheels + _box(-x, x, -y, y, 0.5, 1.5, colour) + _box(-x + 0.05, x - 0.05, -y, y, 1.5, 2.4, glass)
                    + _box(-x, x, -y, y, 2.4, height, colour))
        return wheels + _box(x - 1.7, x, -y, y, 0.6, height - 0.4, colour) + _box(-x, x - 1.9, -y, y, 0.9, height, colour)
    if group(kind) == "two":
        return (_box(x - 0.55, x, -0.07, 0.07, 0.0, 0.6, dark) + _box(-x, -x + 0.55, -0.07, 0.07, 0.0, 0.6, dark)
                + _box(-x + 0.25, x - 0.25, -y / 3, y / 3, 0.45, 0.85, colour) + _box(x - 0.45, x - 0.3, -y, y, 0.95, height, dark))
    if kind == "person":
        legs = tuple(int(c * 0.55) for c in colour)
        return (_box(-0.11, 0.11, 0.03, 0.2, 0.0, 0.82, legs) + _box(-0.11, 0.11, -0.2, -0.03, 0.0, 0.82, legs)
                + _box(-0.14, 0.14, -y, y, 0.82, 1.45, colour) + _box(-0.11, 0.11, -0.11, 0.11, 1.47, height, (110, 140, 185)))
    legs = []
    for lx in (x * 0.7, -x * 0.7):
        for side in (1, -1):
            legs += _box(lx - 0.07 * length / 2, lx + 0.07 * length / 2, side * y - side * 0.12 * width - 0.07 * width,
                         side * y - side * 0.12 * width + 0.07 * width, 0.0, 0.45 * height, colour)
    return (legs + _box(-x * 0.85, x * 0.65, -y, y, 0.45 * height, 0.85 * height, colour)
            + _box(x * 0.65, x, -y * 0.55, y * 0.55, 0.65 * height, height, colour))


def faces(things, frame, around=None, reach=30.0):
    """The faces, in the world, of what is there at `frame` (a moment between two kept ones too).
    around: only things within `reach` metres of this place."""
    out = []
    for thing in things:
        known = min(thing.poses, key=lambda f: abs(f - frame))
        # Something parked was there all along; something that moves is shown only while seen.
        if abs(known - frame) > FPS / 2 and not (thing.still and group(thing.kind) in ("vehicle", "two")):
            continue
        x, y, z, heading = thing.poses[known]
        if around is not None and math.hypot(x - around[0], y - around[1]) > reach:
            continue
        c, s = math.cos(heading), math.sin(heading)
        for corners, colour, solid in shape(thing.kind, thing.colour):
            out.append(([(x + c * px - s * py, y + s * px + c * py, z + pz) for px, py, pz in corners], colour, solid))
    return out


def counts(things):
    out = {}
    for thing in things:
        name = f"{thing.kind}, {'standing' if thing.still else 'moving'}"
        out[name] = out.get(name, 0) + 1
    return out
