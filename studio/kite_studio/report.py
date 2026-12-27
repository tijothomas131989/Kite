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


def fly_through(trainer, scene, out, width=960, height=540, frames_out=None):
    """free.mp4: views from places no camera ever was, behind and above, following the drive."""
    device = trainer.K.device
    K = torch.tensor([[width / 2, 0, width / 2], [0, width / 2, height / 2], [0, 0, 1]], dtype=torch.float32, device=device)
    video = Video(os.path.join(out, "free.mp4"), width, height)
    if frames_out is None:  # about 5 m of road a second
        order = sorted(scene.car_path)
        length = np.linalg.norm(np.diff([scene.car_path[f][:3, 3] for f in order], axis=0), axis=1).sum()
        frames_out = max(150, int(length * 5))
    position, heading = path_poses(scene, frames_out)
    for i, (p, h) in enumerate(zip(position, heading)):
        side = np.cross([0, 0, 1.0], h)
        sway = math.sin(i / frames_out * 2 * math.pi) * 1.2  # drift left and right of the path
        eye = p - h * 2.5 + side * sway + [0, 0, 2.0]
        viewmat = torch.tensor(look_at(eye, p + h * 5 + [0, 0, 0.6]), dtype=torch.float32, device=device)
        image = trainer.picture(viewmat, K, width, height)
        video.add(cv2.cvtColor((image.cpu().numpy() * 255).astype(np.uint8), cv2.COLOR_RGB2BGR))
    video.close()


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
