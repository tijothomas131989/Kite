"""People, vehicles and animals as solid shapes of their real size, where they were.

The still world is built without them (movers.py), so they leave no smears in it. Here each one
the detector found is put on the road where the foot of its box meets it, followed from moment to
moment, given the size and build its kind has, and painted with the colours the camera saw. It is
a stand-in, not a likeness: four fixed cameras never see its far side.

Vehicles that surely stayed where they were are not stand-ins: run.py builds them into the world
from the real pictures (parked_boxes), which the cameras take of them from three sides.
"""

import math
from dataclasses import dataclass, field

import numpy as np

from . import rig as rigs

FPS = 25.0  # the car unit's recordings
REACH = 25.0  # metres: further off, the foot of a box says too little about the distance

JUDGE = 12.0  # metres: further off, a distance is too rough to say that a thing moved
OUR_HALF_WIDTH = 0.85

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
    lower: tuple = None  # a person's legs have their own colour
    view: str = ""
    box: tuple = ()  # x0, y0, x1, y1 in that view
    also: list = field(default_factory=list)  # the same thing in other views at the same moment


@dataclass
class Thing:
    kind: str
    colour: tuple
    still: bool
    poses: dict = field(default_factory=dict)  # frame -> (x, y, z of the road, heading), world
    lower: tuple = None
    parked: bool = False  # surely stayed put: can be built from the pictures
    boxes: list = field(default_factory=list)  # (view, frame, box) of every sighting of it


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
        cut = y1 >= rigs.VIEW_H - 3
        w, h = right - left, bottom - top

        def middle(above, below):
            piece = picture[top + int(h * above) : top + max(int(h * below), int(h * above) + 1), left + w * 3 // 10 : right - w * 3 // 10]
            return tuple(int(c) for c in np.median(piece.reshape(-1, 3), 0))

        person = name == "person"
        colour = middle(0.22, 0.48) if person else middle(0.3, 0.7)
        out.append(Seen(number, name, at, float(score), colour, cut, view.camera, middle(0.58, 0.85) if person else None, view.name, (x0, y0, x1, y1)))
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
        same = next((k for k in kept if _same(k, s)), None)
        if same is None:
            s.also = []
            kept.append(s)
        else:
            same.also.append(s)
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
            # where it should be by now: where it was last, and on at the speed it has shown
            at, speed = np.median([e[1] for e in track[-3:]], 0), np.zeros(2)
            earlier = [e for e in track if 0.4 <= (last[0] - e[0]) / FPS <= 1.2]
            if earlier and len(track) >= 4:
                speed = (last[1] - earlier[0][1]) / ((last[0] - earlier[0][0]) / FPS)
                if np.linalg.norm(speed) > 2.0:
                    at = last[1]
                else:
                    speed = np.zeros(2)
            expected = at + speed * seconds
            side = float((car[:3, :3].T @ (np.array([*expected, car[2, 3]]) - car[:3, 3]))[1])  # + left of us
            for j, entry in enumerate(here):
                far = float(np.linalg.norm(entry[1] - expected))
                # nothing gets from one side of our car to the other between two looks: two things
                if side * entry[4].at[1] < 0 and abs(entry[4].at[1] - side) > 2.0:
                    continue
                if group(entry[4].kind) == group(last[4].kind) and far < 1.5 + 0.12 * entry[5] + 3.0 * seconds:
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


def _standing_spot_fits(track, xy, seen, bearing=5.0):
    """Could it have stood on one spot all along? Then some point lies in the direction of every
    sighting, about as far off as each one put it.

    A camera tells the direction of a thing far better than its distance, so this is asked first."""
    rows, right, cars, ways = [], [], [], []
    for i in seen:
        frame, world, _, heading, sighting, away = track[i]
        turn = np.array([[math.cos(heading), -math.sin(heading)], [math.sin(heading), math.cos(heading)]])
        car = world - turn @ sighting.at
        way = (world - car) / max(away, 1e-6)
        across = np.array([-way[1], way[0]]) / max(away, 1.0)
        rows.append(across)
        right.append(across @ car)
        cars.append(car)
        ways.append(way)
    # where the directions alone do not settle it (we hardly moved), lean to where it was seen
    rows.extend(0.05 * np.eye(2))
    right.extend(0.05 * np.median(xy[seen], 0))
    spot = np.linalg.lstsq(np.array(rows), np.array(right), rcond=None)[0]
    to = spot - np.array(cars)
    far = np.maximum(np.linalg.norm(to, axis=1), 1e-6)
    off = np.degrees(np.arccos(np.clip((to * np.array(ways)).sum(1) / far, -1, 1)))
    wrong = np.abs(np.log(far / np.array([max(track[i][5], 1e-6) for i in seen])))
    return np.median(off) < bearing and np.median(wrong) < 0.3


def _moves(kind, track, xy, best):
    """True when it went somewhere: steadily, one way, further than a wrong distance would take it.

    A standing thing's place wobbles by metres (it is half out of a picture, or far), and that must
    not read as driving. So: how far it got from the first third of the times it was seen well to
    the last third, and whether it kept going that way, and that no one spot explains it."""
    best = [i for i in best if track[i][5] <= JUDGE]
    times = np.array([track[i][0] for i in best]) / FPS
    if len(best) < 4 or times[-1] - times[0] < 0.8:
        return False
    third = len(best) // 3
    went = np.median(xy[best[-third:]], 0) - np.median(xy[best[:third]], 0)
    far = float(np.linalg.norm(went))
    away = float(np.median([track[i][5] for i in best]))
    big = group(kind) == "vehicle"
    if far < max(3.0 if big else 1.2, (0.25 if big else 0.15) * away):
        return False
    along = (xy[best] - xy[best].mean(0)) @ (went / far)
    return float(np.corrcoef(times, along)[0, 1]) > 0.8 and not _standing_spot_fits(track, xy, best)


def _thing(track):
    votes = {}
    for entry in track:
        votes[entry[4].kind] = votes.get(entry[4].kind, 0.0) + entry[4].score
    kind = max(votes, key=votes.get)
    colour = tuple(int(c) for c in np.median([e[4].colour for e in track], 0))
    frames = [e[0] for e in track]
    xy = np.array([e[1] for e in track])
    z = np.array([e[2] for e in track])
    # Judged where it was seen well: near, and with its foot in the picture.
    ranges = np.array([e[5] for e in track])
    whole = np.array([not e[4].cut for e in track])
    near = ranges <= np.percentile(ranges, 60) + 2.0
    best = [i for i in range(len(track)) if near[i] and whole[i]] or [i for i in range(len(track)) if near[i]]
    lows = [e[4].lower for e in track if e[4].lower is not None]
    lower = tuple(int(c) for c in np.median(lows, 0)) if lows else None
    thing = Thing(kind, colour, not _moves(kind, track, xy, best), lower=lower)
    if thing.still:
        closest = sorted(best, key=lambda i: ranges[i])[: max(3, len(best) // 3)]
        at = np.median(xy[closest], 0)
        heading = track[min(closest)][3]  # build() turns it the way the road runs beside it
        for frame in frames:
            thing.poses[frame] = (float(at[0]), float(at[1]), float(np.median(z)), heading)
        thing.parked = _surely_parked(kind, track, xy, best)
        thing.boxes = [(s.view, s.frame, tuple(float(v) for v in s.box[:4])) for e in track for s in (e[4], *e[4].also) if s.box != ()]
        return thing
    window = 6
    smooth = np.array([
        np.median(xy[[i for i in range(max(0, n - window), min(len(track), n + window + 1))]], 0) for n in range(len(track))
    ])
    heading = track[0][3]
    for n, frame in enumerate(frames):
        a, b = smooth[max(0, n - window)], smooth[min(len(frames) - 1, n + window)]
        if np.linalg.norm(b - a) > 0.4:
            heading = math.atan2(b[1] - a[1], b[0] - a[0])
        thing.poses[frame] = (float(smooth[n][0]), float(smooth[n][1]), float(z[n]), heading)
    return thing


def _surely_parked(kind, track, xy, best):
    """A vehicle we went past, near, for a while, that one spot explains: only such a one is built
    from the pictures. A doubt leaves it a stand-in, since a moving one would smear the world."""
    if group(kind) not in ("vehicle", "two"):
        return False
    best = [i for i in best if track[i][5] <= JUDGE]
    if len(best) < 5 or (track[best[-1]][0] - track[best[0]][0]) / FPS < 1.0:
        return False
    cars = []
    for i in best:
        _, world, _, heading, sighting, _ = track[i]
        turn = np.array([[math.cos(heading), -math.sin(heading)], [math.sin(heading), math.cos(heading)]])
        cars.append(world - turn @ sighting.at)
    # We went far enough for a moving one to show itself. The middle of a big car seen from close
    # by is a few degrees uncertain.
    return float(np.linalg.norm(np.ptp(cars, 0))) >= 2.0 and _standing_spot_fits(track, xy, best, bearing=7.0)


def parked_boxes(things):
    """{(view name, frame number): the boxes there that show a surely parked vehicle}."""
    out = {}
    for thing in things:
        if thing.parked:
            for view, frame, box in thing.boxes:
                out.setdefault((view, frame), set()).add(box)
    return out


def _again(t, o):
    """One parked thing found twice: lost and found, or seen from two places with its distance a
    little wrong."""
    if not (t.still and o.still and group(t.kind) == group(o.kind)):
        return False
    far = math.dist(next(iter(t.poses.values()))[:2], next(iter(o.poses.values()))[:2])
    # two parked cars cannot stand closer than this
    if far < max(1.5, 0.75 * SIZES[o.kind][0]):
        return True
    alike = max(abs(a - b) for a, b in zip(t.colour, o.colour)) < 35
    return alike and far < 1.3 * SIZES[o.kind][0] and not set(t.poses) & set(o.poses)


def _beside_the_road(thing, path):
    """A standing thing where it can be: turned the way the road runs there, and not on the strip
    our own car drove through (a distance a little wrong would put it there)."""
    x, y, z, _ = next(iter(thing.poses.values()))
    nearest = min(path, key=lambda p: (p[0] - x) ** 2 + (p[1] - y) ** 2)
    px, py, heading = nearest
    along = (x - px) * math.cos(heading) + (y - py) * math.sin(heading)
    aside = -(x - px) * math.sin(heading) + (y - py) * math.cos(heading)
    clear = OUR_HALF_WIDTH + SIZES[thing.kind][1] / 2 + 0.2
    if abs(along) < 1.0 and abs(aside) < clear:  # not where the drive began or ended: we never drove there
        aside = math.copysign(clear, aside)
        x = px + along * math.cos(heading) - aside * math.sin(heading)
        y = py + along * math.sin(heading) + aside * math.cos(heading)
    thing.poses = {f: (float(x), float(y), z, heading) for f in thing.poses}


def build(found, car_path, least=3):
    """found: {frame: [Seen]}. car_path: frame -> world_from_car. Returns the things seen at least
    `least` moments (one false find is not a thing)."""
    moments = [(f, car_path[f], once(found.get(f, []))) for f in sorted(car_path)]
    things = [_thing(t) for t in _follow(moments) if len(t) >= least]
    path = [(m[0, 3], m[1, 3], math.atan2(m[1, 0], m[0, 0])) for _, m in sorted(car_path.items())]
    for t in things:
        if t.still:
            _beside_the_road(t, path)
    # A parked thing found twice is still the one thing.
    out = []
    for t in sorted(things, key=lambda t: -len(t.poses)):
        same = next((o for o in out if _again(t, o)), None)
        if same is None:
            out.append(t)
        else:  # shown through all the moments either was seen
            same.parked = same.parked or t.parked
            same.boxes += t.boxes
            pose = next(iter(same.poses.values()))
            same.poses.update({f: pose for f in t.poses if f not in same.poses})
    # Two things cannot be in one place: where a "moving" one sits in a standing one, it was that one.
    standing = [(group(o.kind), next(iter(o.poses.values()))[:2], 0.6 * SIZES[o.kind][0]) for o in out if o.still]
    for t in out:
        if not t.still:
            t.poses = {
                f: p for f, p in t.poses.items()
                if not any(g == group(t.kind) and math.dist(p[:2], at) < near for g, at, near in standing)
            }
    return [t for t in out if t.still or len(t.poses) >= least]


def _lit(colour, shade):
    return tuple(int(c * shade) for c in colour)


def _side(profile, y0, y1, colour, solid=0.97):
    """A side view (x, z corners, going round) given thickness from y0 to y1: the faces of that
    solid, each lit by the way it faces."""
    turn = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(profile, profile[1:] + profile[:1]))
    if turn < 0:
        profile = profile[::-1]
    out = [([(x, y, z) for x, z in profile], _lit(colour, shade), solid) for y, shade in ((y0, 0.62), (y1, 0.8))]
    for (ax, az), (bx, bz) in zip(profile, profile[1:] + profile[:1]):
        length = math.hypot(bx - ax, bz - az) or 1.0
        up, ahead = -(bx - ax) / length, (bz - az) / length  # the outward side of this edge
        out.append(([(ax, y0, az), (bx, y0, bz), (bx, y1, bz), (ax, y1, az)], _lit(colour, 0.68 + 0.32 * max(up, 0) + 0.08 * ahead), solid))
    return out


def _wheel(x, radius, y0, y1):
    ring = [(x + radius * math.cos(a), radius + radius * math.sin(a)) for a in np.arange(10) * math.tau / 10 - math.pi / 2]
    hub = [(x + 0.5 * radius * math.cos(a), radius + 0.5 * radius * math.sin(a)) for a in np.arange(8) * math.tau / 8]
    outer = y1 if abs(y1) > abs(y0) else y0
    return _side(ring, y0, y1, (35, 35, 35)) + [([(px, outer * 1.02, pz) for px, pz in hub], (150, 150, 150), 0.97)]


def _wheels(x, radius, y, thick=0.22):
    return [face for at in x for side in (1, -1) for face in _wheel(at, radius, side * (y - thick), side * (y + 0.01))]


def shape(kind, colour, lower=None):
    """The kind's shape in its own frame: x forward, y left, z up from the road. "rider" is a
    person sitting on a bicycle or motorcycle."""
    length, width, height = SIZES["person" if kind == "rider" else kind]
    x, y = length / 2, width / 2
    L, H = length, height
    dark, glass, skin = (30, 30, 30), (95, 75, 55), (105, 135, 185)
    red, lamp = (40, 40, 170), (180, 230, 240)
    if kind == "car":  # a small hatchback: bonnet, sloped screen, short tail
        body = [(-x, 0.34), (-x, 0.98), (-0.34 * L, 1.02), (0.20 * L, 0.98), (0.44 * L, 0.84), (x, 0.66), (x, 0.34)]
        cabin = [(-0.46 * L, 1.0), (-0.36 * L, H - 0.08), (0.05 * L, H - 0.08), (0.22 * L, 0.98)]
        roof = [(-0.36 * L, H - 0.08), (-0.30 * L, H), (0.0, H), (0.05 * L, H - 0.08)]
        lights = [face for side in (1, -1) for face in (
            _side([(-x - 0.01, 0.72), (-x - 0.01, 0.94), (-x + 0.03, 0.94), (-x + 0.03, 0.72)], side * (y - 0.32), side * (y - 0.06), red)
            + _side([(x - 0.04, 0.5), (x - 0.04, 0.66), (x + 0.01, 0.66), (x + 0.01, 0.5)], side * (y - 0.4), side * (y - 0.1), lamp))]
        return (_side(body, -y, y, colour) + _side(cabin, -y + 0.07, y - 0.07, glass) + _side(roof, -y + 0.1, y - 0.1, colour)
                + lights + _wheels((-0.31 * L, 0.32 * L), 0.31, y))
    if kind == "bus":
        return (_side([(-x, 0.45), (-x, 1.5), (x, 1.5), (x, 0.45)], -y, y, colour)
                + _side([(-x + 0.05, 1.5), (-x + 0.05, 2.4), (x - 0.15, 2.4), (x - 0.05, 1.5)], -y + 0.03, y - 0.03, glass)
                + _side([(-x, 2.4), (-x, H), (x - 0.35, H), (x - 0.1, 2.4)], -y, y, colour) + _wheels((-x + 2.0, x - 1.4), 0.5, y))
    if kind == "truck":
        cab = [(x - 1.9, 0.6), (x - 1.9, H - 0.4), (x - 0.35, H - 0.4), (x, 1.7), (x, 0.6)]
        screen = [(x - 0.36, H - 0.55), (x - 0.02, 1.75), (x + 0.02, 1.75), (x - 0.30, H - 0.55)]
        return (_side(cab, -y, y, colour) + _side(screen, -y + 0.1, y - 0.1, glass)
                + _side([(-x, 0.9), (-x, H), (x - 2.05, H), (x - 2.05, 0.9)], -y, y, _lit(colour, 0.85))
                + _wheels((-x + 1.2, x - 1.1), 0.5, y))
    if group(kind) == "two":
        radius = 0.32
        frame = [(-x + radius, radius), (-x + 0.35, 0.82), (0.05, 0.86), (x - 0.55, 0.98), (x - radius, radius), (0.0, 0.34)]
        tank = [(-0.55, 0.72), (-0.45, 0.86), (0.35, 0.94), (0.5, 0.68), (0.2, 0.42), (-0.15, 0.42)]
        body = _side(frame, -0.03, 0.03, dark) + (_side(tank, -0.16, 0.16, colour) if kind == "motorcycle" else [])
        return (_wheel(-x + radius, radius, -0.05, 0.05) + _wheel(x - radius, radius, -0.05, 0.05) + body
                + _side([(x - 0.5, 0.98), (x - 0.5, height - 0.05), (x - 0.42, height - 0.05), (x - 0.42, 0.98)], -y, y, dark))
    if kind in ("person", "rider"):
        legs = lower or _lit(colour, 0.55)
        head = [(0.11 * math.cos(a), 0.12 * math.sin(a)) for a in np.arange(8) * math.tau / 8]
        if kind == "rider":
            seat = [(-0.35, 0.8), (-0.15, 0.94), (0.28, 0.8), (0.3, 0.35), (0.16, 0.35), (0.12, 0.66), (-0.3, 0.66)]
            torso = [(-0.32, 0.86), (-0.12, 1.42), (0.14, 1.4), (-0.06, 0.86)]
            return (_side(seat, -0.2, -0.06, legs) + _side(seat, 0.06, 0.2, legs) + _side(torso, -0.21, 0.21, colour)
                    + _side([(px + 0.05, pz + 1.56) for px, pz in head], -0.1, 0.1, skin))
        leg = [(-0.08, 0.0), (-0.07, 0.86), (0.07, 0.86), (0.08, 0.07), (0.15, 0.0)]
        torso = [(-0.11, 0.84), (-0.13, 1.44), (0.11, 1.44), (0.10, 0.84)]
        arms = [(-0.05, 0.82), (-0.07, 1.42), (0.05, 1.42), (0.05, 0.82)]
        return (_side(leg, 0.03, 0.18, legs) + _side(leg, -0.18, -0.03, legs) + _side(torso, -y + 0.07, y - 0.07, colour)
                + _side(arms, y - 0.07, y + 0.02, _lit(colour, 0.9)) + _side(arms, -y - 0.02, -y + 0.07, _lit(colour, 0.9))
                + _side([(px, pz + H - 0.13) for px, pz in head], -0.1, 0.1, skin))
    body = [(-0.42 * L, 0.5 * H), (-0.40 * L, 0.82 * H), (0.18 * L, 0.85 * H), (0.32 * L, 0.72 * H), (0.28 * L, 0.46 * H), (-0.3 * L, 0.44 * H)]
    neck = [(0.18 * L, 0.85 * H), (0.32 * L, H), (0.40 * L, 0.94 * H), (0.32 * L, 0.72 * H)]
    head = [(0.31 * L, 0.96 * H), (0.36 * L, H), (0.5 * L, 0.82 * H), (0.46 * L, 0.76 * H), (0.34 * L, 0.86 * H)]
    tail = [(-0.41 * L, 0.80 * H), (-0.5 * L, 0.55 * H), (-0.46 * L, 0.53 * H), (-0.39 * L, 0.72 * H)]
    legs = [face for lx in (0.22 * L, -0.34 * L) for side in (1, -1) for face in _side(
        [(lx - 0.035 * L, 0.0), (lx - 0.045 * L, 0.52 * H), (lx + 0.055 * L, 0.52 * H), (lx + 0.035 * L, 0.0)],
        side * (y * 0.45), side * (y * 0.85), _lit(colour, 0.85))]
    return legs + _side(body, -y, y, colour) + _side(neck, -y * 0.4, y * 0.4, colour) + _side(head, -y * 0.5, y * 0.5, colour) + _side(tail, -y * 0.1, y * 0.1, colour)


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
        kind = thing.kind
        # someone on a motorcycle or bicycle sits on it
        if kind == "person" and any(
            group(o.kind) == "two" and math.dist(o.poses[min(o.poses, key=lambda f: abs(f - known))][:2], (x, y)) < 1.0
            and abs(min(o.poses, key=lambda f: abs(f - known)) - known) <= FPS / 2
            for o in things
        ):
            kind = "rider"
        for corners, colour, solid in shape(kind, thing.colour, thing.lower):
            out.append(([(x + c * px - s * py, y + s * px + c * py, z + pz) for px, py, pz in corners], colour, solid))
    return out


def counts(things):
    out = {}
    for thing in things:
        name = f"{thing.kind}, {'standing' if thing.still else 'moving'}"
        out[name] = out.get(name, 0) + 1
    return out
