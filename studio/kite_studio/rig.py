"""The four-camera rig and the flat ("virtual") views cut from its fisheye pictures.

Car frame: x forward, y left, z up, metres, origin on the ground at the middle of the car.
Camera frame (as COLMAP and gsplat use it): x right, y down, z forward.
"""

import json
import os
from dataclasses import dataclass

import cv2
import numpy as np

CALIBRATION = os.path.join(os.path.dirname(__file__), "..", "calibration", "quad-rig.json")


def load(path=CALIBRATION):
    with open(path) as f:
        rig = json.load(f)
    if rig.get("format") != 1:
        raise ValueError(f"calibration format {rig.get('format')} is not one this Studio reads")
    return rig


def basis(yaw_left_deg, pitch_down_deg, roll_deg=0.0):
    """Forward, right and up of a camera, in the car frame."""
    y, p, r = np.radians([yaw_left_deg, pitch_down_deg, roll_deg])
    d = np.array([np.cos(y) * np.cos(p), np.sin(y) * np.cos(p), -np.sin(p)])
    right = np.cross(d, [0.0, 0.0, 1.0])
    right /= np.linalg.norm(right)
    up = np.cross(right, d)
    return d, right * np.cos(r) + up * np.sin(r), up * np.cos(r) - right * np.sin(r)


# How far outside a camera's picture the dots' bend reaches, as in the app (PinWarp).
BEND_REACH = 240.0


def bend(cam, x, y):
    """How far the owner's dots move the place read at pixel (x, y) of a camera's picture (D175)."""
    px, py, wx, wy = cam["bend"]
    r = np.hypot(np.asarray(x)[..., None] - px, np.asarray(y)[..., None] - py) / BEND_REACH
    f = np.where(r < 1.0, (1.0 - np.minimum(r, 1.0)) ** 4 * (4.0 * r + 1.0), 0.0)
    return f @ wx, f @ wy


def project(rig, cam, points):
    """Car-frame points (..., 3) to pixels in the 1280x720 frame.

    Returns u, v, the angle off the lens axis, and where the pixel is usable. A camera may carry
    corrections (align.py): "turn", a small turn of the whole camera; "warp", the owner's corner
    dots; "bend", the dots added inside its picture.
    """
    d, r, u = basis(cam["yaw_left_deg"], cam["pitch_down_deg"], cam["roll_deg"])
    v = points - np.array(cam["position"])
    if "turn" in cam:
        v = v @ cam["turn"]  # the turn undone, point by point
    if "warp" in cam:
        v = v @ cam["warp"].T
    a, b, z = v @ r, v @ u, v @ d
    theta = np.arctan2(np.hypot(a, b), z)
    phi = np.arctan2(b, a)
    radius = cam["focal"] * theta
    x = cam["centre"][0] + radius * np.cos(phi)
    y = cam["centre"][1] - radius * np.sin(phi)
    if "bend" in cam:
        sx, sy = bend(cam, x, y)
        x, y = x + sx, y + sy
    qw, qh = rig["quarter"]
    ok = (theta < rig["max_theta"]) & (x >= 1) & (x < qw - 2) & (y >= 1) & (y < qh - 2) & (radius < rig["max_radius"])
    return x + cam["quarter"][0], y + cam["quarter"][1], theta, ok


def rays(rig, cam, x, y):
    """project the other way round: unit car-frame directions of pixels (x, y) of a camera's own
    640x360 picture."""
    x, y = np.asarray(x, float), np.asarray(y, float)
    if "bend" in cam:
        px, py = x, y
        for _ in range(12):  # where p + bend(p) is the pixel asked about
            sx, sy = bend(cam, px, py)
            px, py = x - sx, y - sy
        x, y = px, py
    ex, ey = x - cam["centre"][0], cam["centre"][1] - y
    radius = np.maximum(np.hypot(ex, ey), 1e-9)
    theta = np.minimum(radius / cam["focal"], rig["max_theta"])
    d, r, u = basis(cam["yaw_left_deg"], cam["pitch_down_deg"], cam["roll_deg"])
    out = (np.sin(theta) * ex / radius)[..., None] * r + (np.sin(theta) * ey / radius)[..., None] * u
    out = out + np.cos(theta)[..., None] * d
    if "warp" in cam:
        out = out @ np.linalg.inv(cam["warp"]).T
    if "turn" in cam:
        out = out @ cam["turn"].T
    return out / np.linalg.norm(out, axis=-1, keepdims=True)


def behind_body(rig, cam, points):
    """True where the straight line from the camera to the point passes through our own car."""
    o = np.array(cam["position"], dtype=float)
    dv = points - o
    b = rig["body"]
    tmin = np.zeros(points.shape[:-1])
    tmax = np.ones(points.shape[:-1])
    for i, (lo, hi) in enumerate([(-b["x"], b["x"]), (-b["y"], b["y"]), (b["z0"], b["z1"])]):
        with np.errstate(divide="ignore", invalid="ignore"):
            t1 = (lo - o[i]) / dv[..., i]
            t2 = (hi - o[i]) / dv[..., i]
        near, far = np.minimum(t1, t2), np.maximum(t1, t2)
        parallel = np.abs(dv[..., i]) < 1e-9
        inside = lo <= o[i] <= hi
        near = np.where(parallel, -np.inf if inside else np.inf, near)
        far = np.where(parallel, np.inf if inside else -np.inf, far)
        tmin = np.maximum(tmin, near)
        tmax = np.minimum(tmax, far)
    return tmin < tmax - 1e-6


def car_mask(rig):
    """1280x720, True where the fisheye picture shows our own car (its measured outline)."""
    w, h = rig["frame"]
    qh = rig["quarter"][1]
    mask = np.zeros((h, w), bool)
    cams = {c["name"]: c for c in rig["cameras"]}
    for line in rig["outlines"]:
        cam = cams[line["camera"]]
        p = line["points"]
        ox, oy = cam["quarter"]
        for i in range(0, len(p) - 3, 2):
            x0, y0, x1, y1 = p[i : i + 4]
            for x in range(ox + x0, min(ox + x1, w)):
                f = min(max((x + 0.5 - ox - x0) / (x1 - x0), 0.0), 1.0)
                top = y0 + (y1 - y0) * f - rig["outline_margin"]
                mask[max(int(oy + top), 0) : min(oy + qh, h), x] = True
    return mask


# Flat views: two per camera, level with the horizon, looking a little down.
VIEW_W, VIEW_H, VIEW_F = 448, 336, 192.0
VIEW_PITCH = {"front": 5.0, "rear": 15.0, "left": 30.0, "right": 30.0}
VIEW_YAW = 42.0


@dataclass
class View:
    name: str
    camera: str
    rotation: np.ndarray  # car -> view camera, 3x3
    position: np.ndarray  # in the car frame
    map_x: np.ndarray  # where each pixel comes from in the 1280x720 frame
    map_y: np.ndarray
    gain: np.ndarray  # brightens what the lens darkens towards its rim
    valid: np.ndarray  # False: outside the lens, or our own car

    @property
    def cam_from_car(self):
        m = np.eye(4)
        m[:3, :3] = self.rotation
        m[:3, 3] = -self.rotation @ self.position
        return m


def intrinsics():
    return np.array([[VIEW_F, 0, VIEW_W / 2], [0, VIEW_F, VIEW_H / 2], [0, 0, 1.0]])


def beside_car(rig, position, rays, within):
    """True where a ray meets the ground within this many metres of the car's body.

    The car's own shadow lies there and travels with it, so it is not part of the world. The same
    ground is seen from further off at other moments.
    """
    b = rig["body"]
    down = rays[..., 2] < -1e-3
    t = np.where(down, -position[2] / np.where(down, rays[..., 2], -1.0), 0.0)
    hit = position[:2] + rays[..., :2] * t[..., None]
    dx = np.maximum(np.abs(hit[..., 0]) - b["x"], 0)
    dy = np.maximum(np.abs(hit[..., 1]) - b["y"], 0)
    return down & (np.hypot(dx, dy) < within)


def make_views(rig, shadow_reach=1.0):
    mask = car_mask(rig)
    xs = (np.arange(VIEW_W) + 0.5 - VIEW_W / 2) / VIEW_F
    ys = (np.arange(VIEW_H) + 0.5 - VIEW_H / 2) / VIEW_F
    gx, gy = np.meshgrid(xs, ys)
    views = []
    for cam in rig["cameras"]:
        for side, offset in (("l", VIEW_YAW), ("r", -VIEW_YAW)):
            d, r, u = basis(cam["yaw_left_deg"] + offset, VIEW_PITCH[cam["name"]])
            rotation = np.stack([r, -u, d])
            rays = gx[..., None] * r - gy[..., None] * u + d
            rays /= np.linalg.norm(rays, axis=-1, keepdims=True)
            position = np.array(cam["position"], dtype=float)
            points = position + rays * 10.0
            x, y, theta, ok = project(rig, cam, points)
            ok &= ~behind_body(rig, cam, points)
            xi = np.clip(np.round(x).astype(int), 0, rig["frame"][0] - 1)
            yi = np.clip(np.round(y).astype(int), 0, rig["frame"][1] - 1)
            ok &= ~mask[yi, xi]
            ok &= ~beside_car(rig, position, rays, shadow_reach)
            g = rig["lens_gain"]
            gain = np.minimum(np.exp(g["a"] * theta**2 + g["b"] * theta**4), g["max"])
            views.append(
                View(
                    name=f"{cam['name']}_{side}",
                    camera=cam["name"],
                    rotation=rotation,
                    position=position,
                    map_x=(x - 0.5).astype(np.float32),
                    map_y=(y - 0.5).astype(np.float32),
                    gain=gain.astype(np.float32),
                    valid=ok,
                )
            )
    return views


def render_view(view, frame):
    """One flat view (BGR, uint8) from a 1280x720 quad frame; unused pixels are grey."""
    img = cv2.remap(frame, view.map_x, view.map_y, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    img = np.clip(img.astype(np.float32) * view.gain[..., None], 0, 255).astype(np.uint8)
    img[~view.valid] = 128
    return img
