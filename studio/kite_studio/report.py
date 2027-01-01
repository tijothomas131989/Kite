"""The answer to "are the cameras good enough?": held-out pictures beside the splat world's,
numbers, a fly-through from places the cameras never were, and the splats as a .ply file."""

import json
import math
import os
import shutil
import subprocess

import cv2
import numpy as np
import torch
from gsplat import export_splats

from . import rig as rigs
from . import things
from .train import ssim_map


def road_pixels(sample, K, reach=8.0):
    """True where the picture shows road within reach metres (the ray meets the road there)."""
    h, w = sample.mask.shape
    device = sample.viewmat.device
    vv, uu = torch.meshgrid(torch.arange(h, device=device) + 0.5, torch.arange(w, device=device) + 0.5, indexing="ij")
    rays = torch.stack([(uu - K[0, 2]) / K[0, 0], (vv - K[1, 2]) / K[1, 1], torch.ones_like(uu)], -1)
    world = rays @ sample.viewmat[:3, :3]
    centre = -sample.viewmat[:3, :3].T @ sample.viewmat[:3, 3]
    if sample.ground is None:
        point, up = torch.zeros(3, device=device), torch.tensor([0.0, 0.0, 1.0], device=device)
    else:
        point, up = sample.ground
    towards = world @ up
    t = ((point - centre) @ up) / towards.clamp(max=-1e-6)
    ground = (world[..., :2] * t[..., None]).norm(dim=-1)
    return (towards < -1e-3) & (ground < reach) & sample.mask


def psnr(a, b, mask):
    if not mask.any():
        return None
    mse = ((a - b) ** 2)[mask].mean().item()
    return round(-10 * math.log10(max(mse, 1e-10)), 2)


def compare(trainer, test, out, shown=8):
    """Numbers over all held-out pictures, and compare.jpg: real on the left, splats on the right."""
    rows, numbers = [], {"all": [], "road": [], "ssim": []}
    by_view = {}
    for sample in test:
        by_view.setdefault(sample.view, []).append(sample)
    # One picture of each view, each from a different part of the drive.
    picked = {by_view[v][(2 * i + 1) % len(by_view[v])].name for i, v in enumerate(sorted(by_view)[:shown])}
    views = {}
    for sample in test:
        h, w = sample.mask.shape
        image = trainer.picture(sample.viewmat, trainer.K, w, h, trainer.exposure_for(sample))
        numbers["all"].append(psnr(image, sample.image, sample.mask))
        numbers["road"].append(psnr(image, sample.image, road_pixels(sample, trainer.K)))
        both = torch.where(sample.mask[..., None], image, sample.image)
        numbers["ssim"].append(round(float(ssim_map(both, sample.image)[sample.mask].mean()), 3))
        views.setdefault(sample.view, []).append(numbers["all"][-1])
        if sample.name in picked:
            drawn = torch.where(sample.mask[..., None], image, torch.full_like(image, 0.5))
            pair = torch.cat([sample.image, torch.ones((h, 6, 3), device=image.device), drawn], 1)
            picture = cv2.cvtColor((pair.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
            label = f"{sample.view}  real | splats  {numbers['all'][-1]} dB"
            cv2.putText(picture, label, (8, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 255, 255), 1, cv2.LINE_AA)
            rows.append(np.vstack([picture, np.full((6, picture.shape[1], 3), 255, np.uint8)]))
    cv2.imwrite(os.path.join(out, "compare.jpg"), np.vstack(rows), [cv2.IMWRITE_JPEG_QUALITY, 92])

    def mean(values):
        values = [v for v in values if v is not None]
        return round(float(np.mean(values)), 3) if values else None

    return {
        "held_out_pictures": len(test),
        "psnr_db": mean(numbers["all"]),
        "road_psnr_db": mean(numbers["road"]),
        "ssim": mean(numbers["ssim"]),
        "psnr_db_by_view": {v: mean(values) for v, values in sorted(views.items())},
    }


def look_at(position, target):
    """World -> camera matrix (x right, y down, z forward) for a camera at position."""
    forward = np.asarray(target, float) - position
    forward /= np.linalg.norm(forward)
    right = np.cross(forward, [0, 0, 1.0])
    right /= np.linalg.norm(right)
    down = np.cross(forward, right)
    m = np.eye(4)
    m[:3, :3] = np.stack([right, down, forward])
    m[:3, 3] = -m[:3, :3] @ position
    return m


def path_poses(scene, frames_out=150):
    """The car's path, evenly spaced, as (position, heading) pairs."""
    order = sorted(scene.car_path)
    at = np.array([scene.car_path[f][:3, 3] for f in order])
    ahead = np.array([scene.car_path[f][:3, 0] for f in order])
    times = np.array(order, float)
    wanted = np.linspace(times[0], times[-1], frames_out)
    position = np.stack([np.interp(wanted, times, at[:, i]) for i in range(3)], 1)
    heading = np.stack([np.interp(wanted, times, ahead[:, i]) for i in range(3)], 1)
    return position, heading / np.linalg.norm(heading, axis=1, keepdims=True)


def car_faces(body):
    """Our car as flat faces in the car frame: (corners, colour BGR, how solid). body: rig's box."""
    x, y, roof = body["x"], body["y"], body["z1"]
    paint, glass, tyre = (235, 225, 215), (150, 110, 70), (25, 25, 25)

    def prism(plan_low, z_low, plan_high, z_high, side, top, solid):
        low = [(px, py, z_low) for px, py in plan_low]
        high = [(px, py, z_high) for px, py in plan_high]
        n = len(low)
        faces = [([low[i], low[(i + 1) % n], high[(i + 1) % n], high[i]], side, solid) for i in range(n)]
        return faces + [(high, top, solid)]

    waist = 0.95
    shell = [(x, y - 0.22), (x - 0.23, y), (0.18 - x, y), (-x, y - 0.17)]
    shell += [(px, -py) for px, py in shell[::-1]]
    faces = prism(shell, 0.35, shell, waist, paint, paint, 0.4)
    wide, narrow = y - 0.04, y - 0.16
    cabin_low = [(0.75, wide), (0.13 - x, wide), (0.13 - x, -wide), (0.75, -wide)]
    cabin_high = [(0.15, narrow), (0.38 - x, narrow), (0.38 - x, -narrow), (0.15, -narrow)]
    faces += prism(cabin_low, waist, cabin_high, roof, glass, paint, 0.45)
    for side in (1, -1):  # tail and head lights
        for end, colour in ((-x - 0.01, (40, 40, 220)), (x + 0.01, (200, 245, 255))):
            lamp = [(end, side * (y - 0.45), 0.7), (end, side * (y - 0.2), 0.7), (end, side * (y - 0.2), 0.85), (end, side * (y - 0.45), 0.85)]
            faces.append((lamp, colour, 0.9))
    for wx in (x - 0.6, 0.6 - x):
        for wy in (y - 0.02, 0.02 - y):
            inner = wy - math.copysign(0.22, wy)
            ring = [(wx + 0.31 * math.cos(a), 0.31 + 0.31 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 9)[:-1]]
            for at in (inner, wy):
                faces.append(([(px, at, pz) for px, pz in ring], tyre, 0.75))
    return faces


def path_times(scene, frames_out):
    """The moment (frame number, may fall between two) each picture of a path video shows."""
    return np.linspace(min(scene.car_path), max(scene.car_path), frames_out)


def draw_car(image, faces, cam_from_car, K):
    """Draws the car over the picture, see-through, far faces first. K: 3x3 numpy. The faces may
    be in any frame, with the camera's matrix from that same frame (the world, for other things)."""
    shapes = []
    for corners, colour, solid in faces:
        seen = np.array(corners, float) @ cam_from_car[:3, :3].T + cam_from_car[:3, 3]
        if (seen[:, 2] < 0.2).any():
            continue
        pixels = seen[:, :2] / seen[:, 2:] * [K[0, 0], K[1, 1]] + [K[0, 2], K[1, 2]]
        shapes.append((float(seen[:, 2].mean()), np.int32(np.round(pixels)), colour, solid))
    for _, pixels, colour, solid in sorted(shapes, key=lambda s: -s[0]):
        glass = image.copy()
        cv2.fillPoly(glass, [pixels], colour, cv2.LINE_AA)
        image = cv2.addWeighted(glass, solid, image, 1 - solid, 0)
        # our own car is outlined; the solid stand-ins of other things have a darker edge of their colour
        edge = (215, 215, 215) if solid < 0.95 else tuple(int(c * 0.6) for c in colour)
        cv2.polylines(image, [pixels], True, edge, 1, cv2.LINE_AA)
    return image


def in_world(faces, world_from_car):
    return [(list(np.array(c, float) @ world_from_car[:3, :3].T + world_from_car[:3, 3]), colour, solid) for c, colour, solid in faces]


def chase(trainer, scene, body, out, width=960, height=540, frames_out=None, objects=()):
    """car.mp4: the drive seen from behind and above, the splat world around a see-through car."""
    device = trainer.K.device
    K = torch.tensor([[width / 2, 0, width / 2], [0, width / 2, height / 2], [0, 0, 1]], dtype=torch.float32, device=device)
    faces = car_faces(body)
    video = Video(os.path.join(out, "car.mp4"), width, height)
    position, heading = path_poses(scene, frames_out or path_frames(scene))
    for p, h, moment in zip(position, heading, path_times(scene, len(position))):
        level = np.array([h[0], h[1], 0.0]) / math.hypot(h[0], h[1])
        world_from_car = np.eye(4)
        world_from_car[:3, :3] = np.stack([level, np.cross([0, 0, 1.0], level), [0, 0, 1.0]], 1)
        world_from_car[:3, 3] = p
        # low and close: the world is sharpest near the height the cameras were at
        viewmat = look_at(p - level * 5.5 + [0, 0, 2.3], p + level * 3.0 + [0, 0, 0.5])
        picture = trainer.picture(torch.tensor(viewmat, dtype=torch.float32, device=device), K, width, height)
        picture = cv2.cvtColor((picture.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
        shown = in_world(faces, world_from_car) + things.faces(objects, moment, around=p)
        video.add(draw_car(picture, shown, viewmat, K.cpu().numpy()))
    video.close()


def orbit(position, level, turn):
    """World -> camera for a camera on its way round the car. turn: radians, 0 is behind the car.

    The ring is long and narrow and rises at the sides, to stay over the road and out of the walls.
    """
    left = np.cross([0, 0, 1.0], level)
    eye = position - level * 6.0 * math.cos(turn) - left * 3.5 * math.sin(turn)
    eye = eye + [0, 0, 2.4 + 1.4 * math.sin(turn) ** 2]
    return look_at(eye, position + [0, 0, 0.6])


def facing(calibration, yaw_deg):
    """The camera that looks most nearly this way (degrees, left of straight ahead), and the way
    to aim a straight view from it: as asked, unless that is too far off its own axis."""

    def off(cam):
        return (yaw_deg - cam["yaw_left_deg"] + 180) % 360 - 180

    camera = min(calibration["cameras"], key=lambda c: abs(off(c)))
    return camera, camera["yaw_left_deg"] + max(-40.0, min(40.0, off(camera)))


def real_view(calibration, frame, yaw_deg, width=240, height=180):
    """What the car's own camera saw looking this way, as a flat picture."""
    camera, yaw = facing(calibration, yaw_deg)
    d, r, u = rigs.basis(yaw, 18.0)
    f = width / 2 / math.tan(math.radians(35))
    xs, ys = np.meshgrid((np.arange(width) + 0.5 - width / 2) / f, (np.arange(height) + 0.5 - height / 2) / f)
    rays = xs[..., None] * r - ys[..., None] * u + d
    rays /= np.linalg.norm(rays, axis=-1, keepdims=True)
    x, y, _, ok = rigs.project(calibration, camera, np.array(camera["position"]) + rays * 10.0)
    picture = cv2.remap(frame, (x - 0.5).astype(np.float32), (y - 0.5).astype(np.float32), cv2.INTER_LINEAR)
    picture[~ok] = 40
    return picture


def around(trainer, scene, kept, calibration, out, width=960, height=540, places=3, turn_frames=200, objects=()):
    """around.mp4: at a few places on the drive the car stops and the camera goes once round it.

    In the corner, what the car's own camera saw in that direction at that moment, to compare.
    """
    device = trainer.K.device
    K = torch.tensor([[width / 2, 0, width / 2], [0, width / 2, height / 2], [0, 0, 1]], dtype=torch.float32, device=device)
    faces = car_faces(calibration["body"])
    frames = dict(kept)
    order = sorted(scene.car_path)
    video = Video(os.path.join(out, "around.mp4"), width, height)
    for place in range(places):
        frame = order[len(order) * (2 * place + 1) // (2 * places)]
        pose = scene.car_path[frame]
        level = np.array([pose[0, 0], pose[1, 0], 0.0]) / math.hypot(pose[0, 0], pose[1, 0])
        world_from_car = np.eye(4)
        world_from_car[:3, :3] = np.stack([level, np.cross([0, 0, 1.0], level), [0, 0, 1.0]], 1)
        world_from_car[:3, 3] = pose[:3, 3]
        for i in range(turn_frames):
            viewmat = orbit(pose[:3, 3], level, 2 * math.pi * i / turn_frames)
            picture = trainer.picture(
                torch.tensor(viewmat, dtype=torch.float32, device=device), K, width, height, near=1.5
            )
            picture = cv2.cvtColor((picture.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
            shown = in_world(faces, world_from_car) + things.faces(objects, frame, around=pose[:3, 3])
            picture = draw_car(picture, shown, viewmat, K.cpu().numpy())
            ahead = world_from_car[:3, :3].T @ viewmat[2, :3]  # where this camera looks, seen from the car
            small = real_view(calibration, frames[frame], math.degrees(math.atan2(ahead[1], ahead[0])))
            picture[10 : 10 + small.shape[0], 10 : 10 + small.shape[1]] = small
            for text, at in (("real camera", (16, 30)), (f"place {place + 1} of {places}", (width - 170, 30))):
                cv2.putText(picture, text, at, cv2.FONT_HERSHEY_SIMPLEX, 0.65, (0, 0, 0), 3, cv2.LINE_AA)
                cv2.putText(picture, text, at, cv2.FONT_HERSHEY_SIMPLEX, 0.65, (255, 255, 255), 1, cv2.LINE_AA)
            video.add(picture)
    video.close()


def path_frames(scene):
    """Frames for a video along the path: about 5 m of road a second."""
    order = sorted(scene.car_path)
    length = np.linalg.norm(np.diff([scene.car_path[f][:3, 3] for f in order], axis=0), axis=1).sum()
    return max(150, int(length * 5))


class Video:
    """An H.264 video when ffmpeg is there (it plays on phones), else whatever OpenCV can write."""

    def __init__(self, path, width, height, fps=25):
        self.path = path
        self.raw = path + ".raw.mp4"
        self.writer = cv2.VideoWriter(self.raw, cv2.VideoWriter_fourcc(*"mp4v"), fps, (width, height))

    def add(self, bgr):
        self.writer.write(bgr)

    def close(self):
        self.writer.release()
        if shutil.which("ffmpeg"):
            done = subprocess.run(
                ["ffmpeg", "-y", "-loglevel", "error", "-i", self.raw, "-c:v", "libx264", "-pix_fmt", "yuv420p", self.path]
            )
            if done.returncode == 0:
                os.remove(self.raw)
                return
        os.replace(self.raw, self.path)


def fly_through(trainer, scene, out, width=960, height=540, frames_out=None, objects=()):
    """free.mp4: views from places no camera ever was, behind and above, following the drive."""
    device = trainer.K.device
    K = torch.tensor([[width / 2, 0, width / 2], [0, width / 2, height / 2], [0, 0, 1]], dtype=torch.float32, device=device)
    video = Video(os.path.join(out, "free.mp4"), width, height)
    frames_out = frames_out or path_frames(scene)
    position, heading = path_poses(scene, frames_out)
    for i, (p, h, moment) in enumerate(zip(position, heading, path_times(scene, frames_out))):
        side = np.cross([0, 0, 1.0], h)
        sway = math.sin(i / frames_out * 2 * math.pi) * 1.2  # drift left and right of the path
        eye = p - h * 2.5 + side * sway + [0, 0, 2.0]
        viewmat = torch.tensor(look_at(eye, p + h * 5 + [0, 0, 0.6]), dtype=torch.float32, device=device)
        image = trainer.picture(viewmat, K, width, height)
        picture = cv2.cvtColor((image.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
        shown = things.faces(objects, moment, around=p)
        video.add(draw_car(picture, shown, viewmat.cpu().numpy(), K.cpu().numpy()) if shown else picture)
    video.close()


def road_from_above(trainer, scene, out, metres=24.0, pixels=900, most=4, objects=()):
    """road.jpg: the road seen from straight above, a square every `metres` of the drive, side by
    side. A painted line or a kerb should run straight (or in one smooth curve) through it: a
    step or a double line is a camera that does not agree with its neighbour."""
    device = trainer.K.device
    height = 60.0  # high above with a narrow view: nearly no leaning of walls into the road
    K = torch.tensor([[pixels * height / metres, 0, pixels / 2], [0, pixels * height / metres, pixels / 2], [0, 0, 1]], dtype=torch.float32, device=device)
    order = sorted(scene.car_path)
    at = np.array([scene.car_path[f][:3, 3] for f in order])
    along = np.concatenate([[0], np.cumsum(np.linalg.norm(np.diff(at, axis=0), axis=1))])
    places = min(most, max(1, math.ceil(along[-1] / metres)))
    squares = []
    for place in range(places):
        i = int(np.searchsorted(along, along[-1] * (place + 0.5) / places).clip(0, len(order) - 1))
        pose = scene.car_path[order[i]]
        forward = np.array([pose[0, 0], pose[1, 0], 0.0]) / math.hypot(pose[0, 0], pose[1, 0])
        right = np.cross(forward, [0, 0, 1.0])
        viewmat = np.eye(4)
        viewmat[:3, :3] = np.stack([right, -forward, [0, 0, -1.0]])  # the way we drive is up
        viewmat[:3, 3] = -viewmat[:3, :3] @ (at[i] + [0, 0, height])
        # only what is near the road: no roofs, wires or crowns of trees over it
        image = trainer.picture(torch.tensor(viewmat, dtype=torch.float32, device=device), K, pixels, pixels, near=height - 1.0)
        picture = cv2.cvtColor((image.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
        picture = draw_car(picture, things.faces(objects, order[i], around=at[i]), viewmat, K.cpu().numpy())
        for step in range(-int(metres // 10), int(metres // 10) + 1):  # a mark every 5 m at the edge
            y = int(pixels / 2 - step * 5 * pixels / metres)
            cv2.line(picture, (0, y), (14, y), (0, 255, 255), 2)
        cv2.putText(picture, f"{along[i]:.0f} m", (20, 30), cv2.FONT_HERSHEY_SIMPLEX, 0.8, (0, 255, 255), 2, cv2.LINE_AA)
        squares.append(picture)
        squares.append(np.full((pixels, 8, 3), 255, np.uint8))
    cv2.imwrite(os.path.join(out, "road.jpg"), np.hstack(squares[:-1]), [cv2.IMWRITE_JPEG_QUALITY, 92])


def replay(trainer, scene, views, kept, out):
    """replay.mp4: the front camera's real picture beside the splat world from the same place."""
    front = next(v for v in views if v.name == "front_l")
    frames = dict(kept)
    video = Video(os.path.join(out, "replay.mp4"), rigs.VIEW_W * 2, rigs.VIEW_H, fps=8)
    device = trainer.K.device
    for frame in sorted(scene.car_path):
        world_from_car = scene.car_path[frame]
        viewmat = front.cam_from_car @ np.linalg.inv(world_from_car)
        image = trainer.picture(torch.tensor(viewmat, dtype=torch.float32, device=device), trainer.K, rigs.VIEW_W, rigs.VIEW_H)
        drawn = cv2.cvtColor((image.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
        video.add(np.hstack([rigs.render_view(front, frames[frame]), drawn]))
    video.close()


def save_ply(params, path):
    """The splats in the usual 3D Gaussian splatting .ply layout, which web viewers open."""
    c0 = 0.28209479177387814  # spherical harmonics, order 0
    n = len(params["means"])
    colour = torch.sigmoid(params["colors"].detach())
    export_splats(
        params["means"].detach(),
        params["scales"].detach(),
        params["quats"].detach(),
        params["opacities"].detach(),
        ((colour - 0.5) / c0)[:, None, :],
        torch.zeros((n, 0, 3), device=colour.device),
        format="ply",
        save_to=path,
    )


def write(path, numbers):
    with open(path, "w") as f:
        json.dump(numbers, f, indent=1)
