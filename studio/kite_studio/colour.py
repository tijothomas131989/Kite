"""One colour for the four cameras, before anything else sees the pictures.

The same steps the app takes (`RealityGl.kt`, D165, D166): undo the darkening towards the lens
rim, match each camera to its neighbours on the road both of them see at the four corners of the
car, then the warm daylight tune. A camera is never judged by its own picture: the front one sees
more of our car's shadow and would look dark.

Without this the world is a patchwork: every splat takes the colour of whichever camera saw it.
"""

import numpy as np

from . import rig as rigs

# The same numbers as QuadRig.LOOK_* in the app (a test compares them).
LOOK_R, LOOK_G, LOOK_B = 1.12, 0.96, 0.83
LOOK_LIFT, LOOK_KNEE, LOOK_TOP = 0.03, 0.68, 0.95

LUM = np.array([0.299, 0.587, 0.114])  # R, G, B
MOST_EXPOSURE, MOST_TINT = 0.4, 0.15  # natural log: cameras of one make differ in exposure more than colour
CORNERS = ((0, 2), (0, 3), (1, 2), (1, 3))  # (end camera, side camera): front-left, front-right, rear-left, rear-right


def lens_map(rig):
    """720x1280: what each pixel is brightened by for its angle off its camera's axis."""
    w, h = rig["frame"]
    qw, qh = rig["quarter"]
    out = np.ones((h, w), np.float32)
    g = rig["lens_gain"]
    for cam in rig["cameras"]:
        ox, oy = cam["quarter"]
        x, y = np.meshgrid(np.arange(qw) + 0.5, np.arange(qh) + 0.5)
        theta = np.hypot(x - cam["centre"][0], y - cam["centre"][1]) / cam["focal"]
        theta = np.minimum(theta, rig["max_theta"])
        out[oy : oy + qh, ox : ox + qw] = np.minimum(np.exp(g["a"] * theta**2 + g["b"] * theta**4), g["max"])
    return out


def shared_ground(rig, side=24):
    """For each corner of the car: the pixels (x, y) of the end and of the side camera that show the
    same spots on the road."""
    body = rig["body"]
    own = rigs.car_mask(rig)
    u, v = np.meshgrid(np.linspace(0, 1, side), np.linspace(0, 1, side))
    out = []
    for end, side_camera in CORNERS:
        sx, sy = (1 if end == 0 else -1), (1 if side_camera == 2 else -1)
        # from a little behind the corner to 2.2 m past it, and 0.15 to 2.6 m out to the side
        ahead = sx * (body["x"] - 0.4 + 2.6 * v.ravel())
        out_to_side = sy * (body["y"] + 0.15 + 2.45 * u.ravel())
        points = np.stack([ahead, out_to_side, np.zeros(side * side)], 1)
        seen, pixels = np.ones(len(points), bool), []
        for index in (end, side_camera):
            cam = rig["cameras"][index]
            x, y, _, ok = rigs.project(rig, cam, points)
            xi = np.clip(x.astype(int), 0, rig["frame"][0] - 1)
            yi = np.clip(y.astype(int), 0, rig["frame"][1] - 1)
            seen &= ok & ~rigs.behind_body(rig, cam, points) & ~own[yi, xi]
            pixels.append((xi, yi))
        out.append([(x[seen], y[seen]) for x, y in pixels])
    return out


def corner_ratios(frame, lens, ground):
    """How much brighter the end camera has the shared road than the side camera, each corner.

    frame: 720x1280 BGR. Returns (4 corners x RGB natural log, how many spots agreed)."""
    ratios, counts = np.zeros((4, 3)), np.zeros(4)
    for k, ((ax, ay), (bx, by)) in enumerate(ground):
        a = frame[ay, ax][:, ::-1] / 255.0 * lens[ay, ax][:, None]
        b = frame[by, bx][:, ::-1] / 255.0 * lens[by, bx][:, None]
        la, lb = a @ LUM, b @ LUM
        fair = (la > 0.04) & (lb > 0.04) & (la < 0.95) & (lb < 0.95)  # black and burnt out say nothing
        if fair.sum() < 8:
            continue
        r = np.log(a[fair] + 0.02) - np.log(b[fair] + 0.02)
        # the middle value, then again without the spots far from it: a kerb is not the same to both
        close = r[np.abs((r - np.median(r, 0)) @ LUM) <= 0.35]
        if len(close) >= 8:
            ratios[k], counts[k] = close.mean(0), len(close)
    return ratios, counts


def gains(ratios, counts):
    """(4 cameras x RGB) what to multiply each camera by, from the four corners.

    The corners go round the car, so their differences should add to nothing: a weighted least
    squares fit, with the four gains centred so that matching changes no overall brightness."""
    rows = np.zeros((5, 4))
    weight = np.sqrt(counts / max(counts.max(), 1))
    for k, (end, side) in enumerate(CORNERS):
        rows[k, end], rows[k, side] = weight[k], -weight[k]
    rows[4] = 10.0  # the four add to nothing
    right = np.zeros((5, 3))
    right[:4] = -weight[:, None] * ratios
    # a camera that shares no road with any other stays as it is
    fit = np.linalg.lstsq(np.vstack([rows, 0.01 * np.eye(4)]), np.vstack([right, np.zeros((4, 3))]), rcond=None)[0]
    fit -= fit.mean(0)
    bright = fit @ LUM
    fit = np.clip(bright, -MOST_EXPOSURE, MOST_EXPOSURE)[:, None] + np.clip(fit - bright[:, None], -MOST_TINT, MOST_TINT)
    return np.exp(fit)


def smoothed(ratios, counts, numbers, reach=50):
    """Each moment's corners from the moments within `reach` frames of it: a passing car or a wall
    on one side must not make the colour jump."""
    out_ratios, out_counts = np.zeros_like(ratios), np.zeros_like(counts)
    numbers = np.asarray(numbers)
    for i, n in enumerate(numbers):
        near = np.abs(numbers - n) <= reach
        for k in range(4):
            seen = near & (counts[:, k] > 0)
            if seen.any():
                out_ratios[i, k] = np.median(ratios[seen, k], 0)
                out_counts[i, k] = counts[seen, k].mean()
    return out_ratios, out_counts


def look(rgb):
    """The warm daylight tune with soft highlights, on RGB 0..1."""
    x = LOOK_LIFT + (1 - LOOK_LIFT) * rgb * np.array([LOOK_R, LOOK_G, LOOK_B], np.float32)
    t = np.maximum(x - LOOK_KNEE, 0) / (LOOK_TOP - LOOK_KNEE)
    return np.where(x >= LOOK_KNEE, LOOK_KNEE + (LOOK_TOP - LOOK_KNEE) * t / (1 + t), x)


def graded(rig, frame, lens, camera_gains):
    """The 720x1280 BGR frame with lens, matching and look applied."""
    qw, qh = rig["quarter"]
    out = np.empty_like(frame)
    for cam, gain in zip(rig["cameras"], camera_gains):
        ox, oy = cam["quarter"]
        part = np.s_[oy : oy + qh, ox : ox + qw]
        rgb = frame[part][..., ::-1].astype(np.float32) / 255.0 * lens[part][..., None] * gain.astype(np.float32)
        out[part] = np.clip(look(rgb) * 255.0 + 0.5, 0, 255).astype(np.uint8)[..., ::-1]
    return out


def match(rig, kept, log=print):
    """Grades every kept moment. Returns [(number, graded frame)], the rig to use with them (its
    lens correction is done, so none is left to do) and what was found, for the report."""
    lens, ground = lens_map(rig), shared_ground(rig)
    found = [corner_ratios(frame, lens, ground) for _, frame in kept]
    ratios = np.array([r for r, _ in found])
    counts = np.array([c for _, c in found])
    ratios, counts = smoothed(ratios, counts, [n for n, _ in kept])
    each = np.array([gains(r, c) for r, c in zip(ratios, counts)])
    out = [(number, graded(rig, frame, lens, g)) for (number, frame), g in zip(kept, each)]
    usual = np.median(each @ LUM, 0)
    names = [c["name"] for c in rig["cameras"]]
    log("colour: cameras matched; brightness " + ", ".join(f"{n} x{v:.2f}" for n, v in zip(names, usual)))
    report = {n: [round(float(v), 3) for v in np.median(each[:, i], 0)] for i, n in enumerate(names)}
    return out, {**rig, "lens_gain": {"a": 0.0, "b": 0.0, "max": 1.0}}, report
