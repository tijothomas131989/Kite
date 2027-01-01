"""One colour for the four cameras, before anything else sees the pictures.

The same steps the app takes (`RealityGl.kt`, D165, D166): undo the darkening towards the lens
rim, match each camera to its neighbours on the road both of them see at the four corners of the
car, shade away what is still different along each seam, then the warm daylight tune. A camera is
never judged by its own picture: the front one sees more of our car's shadow and would look dark.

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
# The seam measure (D190), the same numbers as the app's: rows by distance from the corner, the
# seam's angle from straight ahead or behind.
SEAM_BINS, SEAM_NEAR, SEAM_STEP, SEAM_RAD, SEAM_MOST = 16, 0.13, 1.3, 0.785, 0.6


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


def seam_samples(rig):
    """For each corner and distance: the pixels (x, y) of the end and of the side camera that show
    the same spots of road round that stretch of the seam."""
    body, own = rig["body"], rigs.car_mask(rig)
    out = []
    for end, side_camera in CORNERS:
        sx, sy = (1 if end == 0 else -1), (1 if side_camera == 2 else -1)
        rows = []
        for row in range(SEAM_BINS):
            # a small patch, so that the match follows the cameras closely
            reach = SEAM_NEAR * SEAM_STEP**row * SEAM_STEP ** (np.array([-0.6, -0.2, 0.2, 0.6]))
            t, a = [v.ravel() for v in np.meshgrid(reach, SEAM_RAD + np.linspace(-0.08, 0.08, 7), indexing="ij")]
            points = np.stack([sx * (body["x"] + t * np.cos(a)), sy * (body["y"] + t * np.sin(a)), 0 * t], 1)
            seen, pixels = np.ones(len(points), bool), []
            for index in (end, side_camera):
                cam = rig["cameras"][index]
                x, y, _, ok = rigs.project(rig, cam, points)
                xi = np.clip(x.astype(int), 0, rig["frame"][0] - 1)
                yi = np.clip(y.astype(int), 0, rig["frame"][1] - 1)
                seen &= ok & ~rigs.behind_body(rig, cam, points) & ~own[yi, xi]
                pixels.append((xi, yi))
            rows.append([(x[seen], y[seen]) for x, y in pixels])
        out.append(rows)
    return out


def seam_ratios(frame, lens, camera_gains, samples):
    """What is left between the two cameras of each corner after the gains, along its seam.

    Returns (corner x distance x RGB natural log end / side, which of them were measured)."""
    out, known = np.zeros((4, SEAM_BINS, 3)), np.zeros((4, SEAM_BINS), bool)
    for k, ((end, side_camera), rows) in enumerate(zip(CORNERS, samples)):
        for row, ((ax, ay), (bx, by)) in enumerate(rows):
            a = frame[ay, ax][:, ::-1] / 255.0 * lens[ay, ax][:, None] * camera_gains[end]
            b = frame[by, bx][:, ::-1] / 255.0 * lens[by, bx][:, None] * camera_gains[side_camera]
            la, lb = a @ LUM, b @ LUM
            fair = (np.minimum(la, lb) > 0.04) & (np.maximum(la, lb) < 0.96) & (np.abs(a - b).mean(1) <= 0.35)
            if fair.sum() < 4:
                continue
            r = np.log(a[fair].mean(0) + 0.02) - np.log(b[fair].mean(0) + 0.02)
            out[k, row], known[k, row] = np.clip(r, -SEAM_MOST, SEAM_MOST), True
    return out, known


def seam_smoothed(ratios, known, numbers, reach=3):
    """Each moment's seams from the moments within `reach` frames of it (not many: what is at a
    seam changes as the car moves); a distance never measured there takes the nearest ones that
    were."""
    out = np.zeros_like(ratios)
    numbers = np.asarray(numbers)
    rows = np.arange(SEAM_BINS)
    for i, n in enumerate(numbers):
        near = np.abs(numbers - n) <= reach
        for k in range(4):
            measured = known[near, k].any(0)
            if not measured.any():
                continue
            middle = np.array([np.median(ratios[near & known[:, k, row], k, row], 0) for row in rows[measured]])
            out[i, k] = np.stack([np.interp(rows, rows[measured], middle[:, c]) for c in range(3)], 1)
    return out


def seam_field(rig):
    """For every pixel of the four pictures: which two corners bound it, how far from each the
    spot it shows is, and where between their seams it lies."""
    body, (qw, qh) = rig["body"], rig["quarter"]
    slope = np.tan(SEAM_RAD)
    out = []
    for index, cam in enumerate(rig["cameras"]):
        gx, gy = np.meshgrid(np.arange(qw) + 0.5 - cam["centre"][0], cam["centre"][1] - np.arange(qh) - 0.5)
        theta = np.minimum(np.hypot(gx, gy) / cam["focal"], rig["max_theta"])
        phi = np.arctan2(gy, gx)
        d, r, u = rigs.basis(cam["yaw_left_deg"], cam["pitch_down_deg"], cam["roll_deg"])
        ray = np.sin(theta)[..., None] * (np.cos(phi)[..., None] * r + np.sin(phi)[..., None] * u)
        ray = ray + np.cos(theta)[..., None] * d
        # where the ray meets the road; what is level or above it counts as far away
        down = ray[..., 2] < -0.02
        flat = np.maximum(np.linalg.norm(ray[..., :2], axis=-1), 1e-6)
        far = np.where(down, cam["position"][2] / np.where(down, -ray[..., 2], 1.0), 30.0 / flat)
        x = cam["position"][0] + ray[..., 0] * far
        y = cam["position"][1] + ray[..., 1] * far
        if index < 2:  # front, rear: from their right seam to their left one
            corners = (1, 0) if index == 0 else (3, 2)
            between = 0.5 + 0.5 * y / (body["y"] + np.maximum(np.abs(x) - body["x"], 0) * slope)
        else:  # left, right: from their rear seam to their front one
            corners = (2, 0) if index == 2 else (3, 1)
            between = 0.5 + 0.5 * x / (body["x"] + np.maximum(np.abs(y) - body["y"], 0) / slope)
        rows = []
        for k in corners:
            end, side_camera = CORNERS[k]
            cx = body["x"] if end == 0 else -body["x"]
            cy = body["y"] if side_camera == 2 else -body["y"]
            dist = np.maximum(np.hypot(x - cx, y - cy), SEAM_NEAR)
            rows.append(np.clip(np.log(dist / SEAM_NEAR) / np.log(SEAM_STEP), 0, SEAM_BINS - 1).astype(np.float32))
        out.append((corners, rows, np.clip(between, 0, 1).astype(np.float32)[..., None]))
    return out


def seam_gains(field, ratios):
    """(per camera: quarter x RGB) what each pixel is multiplied by so that no seam shows a step:
    each side of a seam takes half of the difference there."""
    rows = np.arange(SEAM_BINS)
    out = []
    for index, (corners, distances, between) in enumerate(field):
        one, two = (
            np.stack([np.interp(distance, rows, ratios[k, :, c]) for c in range(3)], -1).astype(np.float32)
            for k, distance in zip(corners, distances)
        )
        diff = one + (two - one) * between
        out.append(np.exp((-0.5 if index < 2 else 0.5) * diff))
    return out


def look(rgb):
    """The warm daylight tune with soft highlights, on RGB 0..1."""
    x = LOOK_LIFT + (1 - LOOK_LIFT) * rgb * np.array([LOOK_R, LOOK_G, LOOK_B], np.float32)
    t = np.maximum(x - LOOK_KNEE, 0) / (LOOK_TOP - LOOK_KNEE)
    return np.where(x >= LOOK_KNEE, LOOK_KNEE + (LOOK_TOP - LOOK_KNEE) * t / (1 + t), x)


def graded(rig, frame, lens, camera_gains, seams=None):
    """The 720x1280 BGR frame with lens, matching, seams and look applied."""
    qw, qh = rig["quarter"]
    out = np.empty_like(frame)
    for i, (cam, gain) in enumerate(zip(rig["cameras"], camera_gains)):
        ox, oy = cam["quarter"]
        part = np.s_[oy : oy + qh, ox : ox + qw]
        rgb = frame[part][..., ::-1].astype(np.float32) / 255.0 * lens[part][..., None] * gain.astype(np.float32)
        if seams is not None:
            rgb = rgb * seams[i]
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
    samples, field = seam_samples(rig), seam_field(rig)
    seen = [seam_ratios(frame, lens, g, samples) for (_, frame), g in zip(kept, each)]
    seams = seam_smoothed(np.array([r for r, _ in seen]), np.array([k for _, k in seen]), [n for n, _ in kept])
    out = [(number, graded(rig, frame, lens, g, seam_gains(field, s))) for (number, frame), g, s in zip(kept, each, seams)]
    usual = np.median(each @ LUM, 0)
    names = [c["name"] for c in rig["cameras"]]
    log("colour: cameras matched; brightness " + ", ".join(f"{n} x{v:.2f}" for n, v in zip(names, usual)))
    report = {n: [round(float(v), 3) for v in np.median(each[:, i], 0)] for i, n in enumerate(names)}
    return out, {**rig, "lens_gain": {"a": 0.0, "b": 0.0, "max": 1.0}}, report
