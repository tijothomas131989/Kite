"""Fits Gaussian splats to the placed pictures (gsplat). No pretrained network anywhere: the
loss compares pixels only, and the start points come from geometry.

The renderer is passed in, so the loop can be tested without a graphics card.
"""

import math
from dataclasses import dataclass

import cv2
import numpy as np
import torch
import torch.nn.functional as F
from gsplat.strategy import DefaultStrategy
from gsplat.strategy.ops import remove, reset_opa
from scipy.spatial import cKDTree

from . import movers
from . import rig as rigs


@dataclass
class Settings:
    steps: int = 20000
    max_splats: int = 1_500_000
    held_out_every: int = 8  # every 8th moment is kept away from training, to test with
    road_spacing: float = 0.10  # start points on the road, metres apart
    road_reach: float = 6.0  # how far from the car's path the road starts out filled
    sky_size: int = 256  # height of the sky picture
    seed: int = 1
    refine_from: int = 500
    refine_every: int = 100
    reset_share: float = 0.15  # fade every splat this often, as a share of all steps
    body_margin: float = 0.05  # no splats this close to the car's body, anywhere it drove
    lens_clear: float = 0.45  # nor this close to where a lens has been
    least_seen: float = 0.05  # a picture with less of it left to learn from than this is not used
    # Metres. How far a splat moves in a step, and at what size it is split or removed, follow from
    # this. It is about the street around the car, not the drive: taken from the drive's length, a
    # 300 m drive threw splats about and ended as a blur.
    extent: float = 22.0

    @classmethod
    def for_drive(cls, pictures, metres, steps=None):
        """A longer drive has more road and more pictures: more room for splats, more steps.

        The limits are what a 16 GB graphics card holds, and about two hours of its time.
        """
        return cls(
            steps=steps or int(min(60000, max(20000, 28 * pictures))),
            max_splats=int(min(4_000_000, max(1_500_000, 30_000 * metres))),
        )


@dataclass
class Sample:
    name: str
    view: str
    frame: int
    viewmat: torch.Tensor  # 4x4, world -> camera
    image: torch.Tensor  # HxWx3, RGB 0..1
    mask: torch.Tensor  # HxW bool
    ground: torch.Tensor = None  # the road under the car then: a point on it and its upward direction


def gsplat_render(params, viewmat, K, width, height):
    """RGB (premultiplied), coverage and what densification needs, for one camera."""
    from gsplat import rasterization

    rgb, alpha, info = rasterization(
        params["means"],
        params["quats"],
        torch.exp(params["scales"]),
        torch.sigmoid(params["opacities"]),
        torch.sigmoid(params["colors"]),
        viewmats=viewmat[None],
        Ks=K[None],
        width=width,
        height=height,
        packed=False,
        near_plane=0.05,
        far_plane=300.0,
    )
    return rgb[0], alpha[0], info


def load_samples(scene, views, kept, device, hidden=None):
    """The placed pictures, split into those to learn from and those held out."""
    by_view = {v.name: v for v in views}
    frames = dict(kept)
    placed = sorted({s.frame for s in scene.shots})
    held = set(placed[4::Settings.held_out_every])
    train, test = [], []
    for shot in sorted(scene.shots, key=lambda s: s.name):
        view = by_view[shot.view]
        image = cv2.cvtColor(rigs.render_view(view, frames[shot.frame]), cv2.COLOR_BGR2RGB)
        usable = movers.usable(view, shot.frame, hidden or {})
        if usable.mean() < Settings.least_seen:  # a truck alongside, say
            continue
        sample = Sample(
            shot.name,
            shot.view,
            shot.frame,
            torch.tensor(shot.cam_from_world, dtype=torch.float32, device=device),
            torch.tensor(image, dtype=torch.float32, device=device) / 255.0,
            torch.tensor(usable, device=device),
            torch.tensor(scene.car_path[shot.frame][:3, [3, 2]].T, dtype=torch.float32, device=device),
        )
        (test if shot.frame in held else train).append(sample)
    return train, test


class Road:
    """The height of the road under and beside the path: it climbs, dips and leans."""

    def __init__(self, car_path, device="cpu", reach=12.0, cell=0.5):
        poses = path_between(car_path, cell)
        origin, up = poses[:, :3, 3], poses[:, :3, 2]
        self.low = origin[:, :2].min(0) - reach
        self.cell = cell
        size = np.ceil((origin[:, :2].max(0) + reach - self.low) / cell).astype(int) + 1
        xs, ys = (self.low[i] + cell * np.arange(size[i]) for i in (0, 1))
        grid = np.stack(np.meshgrid(xs, ys), -1).reshape(-1, 2)
        _, nearest = cKDTree(origin[:, :2]).query(grid)
        away = grid - origin[nearest, :2]
        height = origin[nearest, 2] - (up[nearest, :2] * away).sum(1) / up[nearest, 2]
        self.heights = height.reshape(size[1], size[0]).astype(np.float32)
        self.table = torch.tensor(self.heights, device=device)

    def height(self, xy):
        """For an (N, 2) numpy array."""
        i = np.rint((xy - self.low) / self.cell).astype(int)
        rows, cols = self.heights.shape
        return self.heights[i[:, 1].clip(0, rows - 1), i[:, 0].clip(0, cols - 1)]

    def under(self, points):
        """For an (N, 3) tensor: the road's height under each point."""
        low = torch.as_tensor(self.low, dtype=points.dtype, device=points.device)
        i = ((points[:, :2] - low) / self.cell).round().long()
        rows, cols = self.table.shape
        return self.table[i[:, 1].clamp(0, rows - 1), i[:, 0].clamp(0, cols - 1)]


def road_points(scene, samples, K, settings):
    """A carpet of points on the road near the car's path, coloured from the pictures."""
    path = np.array([p[:3, 3] for p in scene.car_path.values()])[:, :2]
    lo = path.min(0) - settings.road_reach
    hi = path.max(0) + settings.road_reach
    xs = np.arange(lo[0], hi[0], settings.road_spacing)
    ys = np.arange(lo[1], hi[1], settings.road_spacing)
    grid = np.stack(np.meshgrid(xs, ys), -1).reshape(-1, 2)
    distance, _ = cKDTree(path).query(grid)
    grid = grid[distance < settings.road_reach]
    points = np.concatenate([grid, Road(scene.car_path).height(grid)[:, None]], 1)
    return colour_points(points, samples, K)


def colour_points(points, samples, K):
    """Colour of each point from the nearest camera that sees it; unseen points are dropped."""
    colours = np.zeros((len(points), 3), np.float32)
    best = np.full(len(points), np.inf)
    k = K.cpu().numpy()
    for sample in samples:
        m = sample.viewmat.cpu().numpy()
        cam = points @ m[:3, :3].T + m[:3, 3]
        z = cam[:, 2]
        h, w = sample.mask.shape
        with np.errstate(divide="ignore", invalid="ignore"):
            u = k[0, 0] * cam[:, 0] / z + k[0, 2]
            v = k[1, 1] * cam[:, 1] / z + k[1, 2]
        inside = (z > 0.1) & (u >= 0) & (u < w) & (v >= 0) & (v < h)
        index = np.nonzero(inside)[0]
        ui, vi = u[index].astype(int), v[index].astype(int)
        seen = sample.mask.cpu().numpy()[vi, ui]
        distance = np.linalg.norm(cam[index], axis=1)
        better = seen & (distance < best[index])
        chosen = index[better]
        best[chosen] = distance[better]
        colours[chosen] = sample.image.cpu().numpy()[vi[better], ui[better]]
    keep = np.isfinite(best)
    return points[keep], colours[keep]


def initial_splats(scene, samples, K, settings, device):
    """Splats to start from: flat ones on the road, round ones on the path's triangulated points."""
    road, road_colour = road_points(scene, samples, K, settings)
    # The road carpet covers the ground; triangulated points are for what stands on it.
    above = np.abs(scene.points[:, 2] - Road(scene.car_path).height(scene.points[:, :2])) > 0.15
    path = np.array([p[:2, 3] for p in scene.car_path.values()])
    near = cKDTree(path).query(scene.points[:, :2])[0] < 100
    other = scene.points[above & near].astype(np.float64)
    other_colour = scene.colours[above & near] / 255.0
    if len(other) > 3:
        distance, _ = cKDTree(other).query(other, k=4)
        size = np.clip(distance[:, 1:].mean(1), 0.02, 0.6)
    else:
        size = np.full(len(other), 0.1)
    means = np.concatenate([road, other])
    colours = np.concatenate([road_colour, other_colour]).clip(0.02, 0.98)
    scales = np.concatenate(
        [
            np.tile([settings.road_spacing * 0.7, settings.road_spacing * 0.7, 0.01], (len(road), 1)),
            np.repeat(size[:, None], 3, 1),
        ]
    )

    def parameter(a):
        return torch.nn.Parameter(torch.tensor(a, dtype=torch.float32, device=device))

    n = len(means)
    quats = np.zeros((n, 4))
    quats[:, 0] = 1
    return torch.nn.ParameterDict(
        {
            "means": parameter(means),
            "scales": parameter(np.log(scales)),
            "quats": parameter(quats),
            "opacities": parameter(np.full(n, math.log(0.1 / 0.9))),
            "colors": parameter(np.log(colours / (1 - colours))),
        }
    )


def path_between(car_path, spacing=0.2, gap=8.0):
    """The car's poses along its path, close enough together that it leaves no holes."""
    order = sorted(car_path)
    out = []
    for a, b in zip(order, order[1:]):
        first, second = car_path[a], car_path[b]
        length = np.linalg.norm(second[:3, 3] - first[:3, 3])
        count = max(1, math.ceil(length / spacing)) if length < gap else 1
        for i in range(count):
            t = i / count
            pose = (first if t < 0.5 else second).copy()
            pose[:3, 3] = (1 - t) * first[:3, 3] + t * second[:3, 3]
            out.append(pose)
    out.append(car_path[order[-1]])
    return np.array(out)


class CarSpace:
    """Where the car itself has been. Nothing that stands still can be there, so no splat may be.

    Without this, splats gather just in front of a lens and paint that one camera's picture, and
    every other view looks through them as through fog.
    """

    def __init__(self, car_path, calibration, settings, device):
        body = calibration["body"]
        self.half = (body["x"] + settings.body_margin, body["y"] + settings.body_margin)
        self.z = (body["z0"], body["z1"] + settings.body_margin)  # z0 is above the road
        self.lens_clear = settings.lens_clear
        poses = path_between(car_path)
        lenses = np.array([c["position"] for c in calibration["cameras"]])
        # lens by lens, each along the whole path
        centres = np.concatenate([np.array([p[:3, :3] @ lens + p[:3, 3] for p in poses]) for lens in lenses])
        self.rotations = torch.tensor(poses[:, :3, :3], dtype=torch.float32, device=device)
        self.origins = torch.tensor(poses[:, :3, 3], dtype=torch.float32, device=device)
        self.lenses = torch.tensor(centres, dtype=torch.float32, device=device)

    @torch.no_grad()
    def inside(self, points, stretch=40, reach=3.0):
        """Looks at a stretch of the path at a time, and only at the points near it."""
        out = torch.zeros(len(points), dtype=torch.bool, device=points.device)
        lenses = len(self.lenses) // len(self.origins)
        by_pose = self.lenses.reshape(lenses, len(self.origins), 3)
        for start in range(0, len(self.origins), stretch):
            origins = self.origins[start : start + stretch]
            near = ((points > origins.amin(0) - reach) & (points < origins.amax(0) + reach)).all(1).nonzero()[:, 0]
            if not len(near):
                continue
            here = points[near]
            hit = torch.zeros(len(near), dtype=torch.bool, device=points.device)
            for i in range(start, start + len(origins), 8):
                j = min(i + 8, start + len(origins))
                local = torch.einsum("pni,pij->pnj", here[None] - self.origins[i:j, None], self.rotations[i:j])
                x, y, z = local.unbind(-1)
                hit |= ((x.abs() < self.half[0]) & (y.abs() < self.half[1]) & (z > self.z[0]) & (z < self.z[1])).any(0)
            close = by_pose[:, start : start + stretch].reshape(-1, 3)
            for i in range(0, len(here), 100_000):
                hit[i : i + 100_000] |= torch.cdist(here[i : i + 100_000], close).amin(1) < self.lens_clear
            out[near] |= hit
        return out


class Sky(torch.nn.Module):
    """What lies behind the splats: one picture of the sky and the far distance, all round."""

    def __init__(self, height, device):
        super().__init__()
        self.logits = torch.nn.Parameter(torch.full((1, 3, height, height * 2), 0.5, device=device))

    def forward(self, viewmat, K, width, height):
        device = self.logits.device
        u = torch.arange(width, device=device) + 0.5
        v = torch.arange(height, device=device) + 0.5
        vv, uu = torch.meshgrid(v, u, indexing="ij")
        rays = torch.stack([(uu - K[0, 2]) / K[0, 0], (vv - K[1, 2]) / K[1, 1], torch.ones_like(uu)], -1)
        world = rays @ viewmat[:3, :3]  # camera -> world is the transpose
        world = F.normalize(world, dim=-1)
        azimuth = torch.atan2(world[..., 1], world[..., 0]) / math.pi  # -1..1
        elevation = -torch.asin(world[..., 2].clamp(-1, 1)) / (math.pi / 2)  # -1 is straight up
        grid = torch.stack([azimuth, elevation], -1)[None]
        out = F.grid_sample(torch.sigmoid(self.logits), grid, mode="bilinear", padding_mode="border", align_corners=False)
        return out[0].permute(1, 2, 0)


def ssim_map(a, b, window=11):
    """Structural similarity at every pixel, for HxWx3 pictures in 0..1."""
    a = a.permute(2, 0, 1)[None]
    b = b.permute(2, 0, 1)[None]
    x = torch.arange(window, dtype=a.dtype, device=a.device) - window // 2
    g = torch.exp(-(x**2) / (2 * 1.5**2))
    g /= g.sum()
    kernel = (g[:, None] * g[None, :]).expand(3, 1, window, window)

    def blur(t):
        return F.conv2d(t, kernel, padding=window // 2, groups=3)

    ma, mb = blur(a), blur(b)
    va = blur(a * a) - ma * ma
    vb = blur(b * b) - mb * mb
    cov = blur(a * b) - ma * mb
    c1, c2 = 0.01**2, 0.03**2
    out = ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
    return out[0].mean(0)


def in_view(means, viewmat, K, width, height, near, wide=2.0):
    """Which splats one camera may draw: in front of the lens, and in or close to its view.

    Splat drawing is only a good approximation there. A splat just beside a lens, level with it,
    comes out stretched over the whole picture as a haze, although it is nowhere near the view.
    """
    cam = means @ viewmat[:3, :3].T + viewmat[:3, 3]
    z = cam[:, 2]
    across = torch.maximum(K[0, 2], width - K[0, 2]) / K[0, 0] * wide
    down = torch.maximum(K[1, 2], height - K[1, 2]) / K[1, 1] * wide
    return (z > near) & (cam[:, 0].abs() < z * across) & (cam[:, 1].abs() < z * down)


def render_full(params, sky, viewmat, K, width, height, render, near):
    with torch.no_grad():
        keep = in_view(params["means"], viewmat, K, width, height, near)
    seen = dict(params)
    seen["opacities"] = torch.where(keep, params["opacities"], torch.full_like(params["opacities"], -30.0))
    rgb, alpha, info = render(seen, viewmat, K, width, height)
    info["radii"] = info["radii"] * keep[None, :, None]  # not drawn, so not counted
    return rgb + (1 - alpha) * sky(viewmat, K, width, height), alpha, info


class Trainer:
    def __init__(self, scene, train, K, settings, render=gsplat_render, device="cuda"):
        torch.manual_seed(settings.seed)
        self.rng = np.random.default_rng(settings.seed)
        self.train_samples = train
        self.K = K
        self.settings = settings
        self.render = render
        self.params = initial_splats(scene, train, K, settings, device)
        self.car_space = CarSpace(scene.car_path, rigs.load(), settings, device)
        self.road = Road(scene.car_path, device)
        keep = ~self.car_space.inside(self.params["means"])
        self.params = torch.nn.ParameterDict({k: torch.nn.Parameter(v[keep].detach()) for k, v in self.params.items()})
        self.sky = Sky(settings.sky_size, device)
        self.scene_scale = settings.extent
        rates = {"means": 1.6e-4 * self.scene_scale, "scales": 5e-3, "quats": 1e-3, "opacities": 5e-2, "colors": 1e-2}
        self.optimizers = {
            k: torch.optim.Adam([{"params": self.params[k], "lr": lr, "name": k}], eps=1e-15) for k, lr in rates.items()
        }
        # Each camera sets its own exposure: learn a brightness per picture.
        self.exposure = torch.nn.Parameter(torch.zeros((len(train), 2, 3), device=device))
        self.other = torch.optim.Adam([{"params": [self.exposure], "lr": 2e-3}, {"params": self.sky.parameters(), "lr": 2e-2}])
        self.strategy = DefaultStrategy(
            refine_start_iter=settings.refine_from,
            refine_stop_iter=int(settings.steps * 0.6),
            refine_every=settings.refine_every,
            verbose=False,
        )
        self.strategy.check_sanity(self.params, self.optimizers)
        self.state = self.strategy.initialize_state(scene_scale=self.scene_scale)
        self.order = []
        self.broken = 0

    def step(self, step):
        if not self.order:
            self.order = list(self.rng.permutation(len(self.train_samples)))
        index = self.order.pop()
        sample = self.train_samples[index]
        h, w = sample.mask.shape
        image, _, info = render_full(
            self.params, self.sky, sample.viewmat, self.K, w, h, self.render, self.settings.lens_clear
        )
        image = image * torch.exp(self.exposure[index, 0]) + self.exposure[index, 1]
        self.strategy.step_pre_backward(self.params, self.optimizers, self.state, step, info)

        mask = sample.mask[..., None]
        count = (mask.sum() * 3).clamp(min=1)  # nothing to see must not mean a division by zero
        l1 = ((image - sample.image).abs() * mask).sum() / count
        both = torch.where(mask, image, sample.image)
        ssim = ssim_map(both, sample.image)[sample.mask].mean() if sample.mask.any() else torch.ones((), device=image.device)
        loss = 0.8 * l1 + 0.2 * (1 - ssim)
        # Splats on the road are kept flat.
        means = self.params["means"].detach()
        road = (means[:, 2] - self.road.under(means)).abs() < 0.12
        if road.any():
            loss = loss + 0.2 * torch.exp(self.params["scales"][road]).min(dim=1).values.mean()
        loss = loss + 0.01 * (self.exposure[index] ** 2).mean()
        if not torch.isfinite(loss):
            # Better to stop with the reason than to go on for an hour and draw black pictures.
            self.broken += 1
            if self.broken > 20:
                raise RuntimeError(f"training broke down at step {step} (picture {sample.name}): the numbers are no longer finite")
            return float(loss.detach()), float(l1.detach())
        loss.backward()
        # One bad number from one splat must not reach the rest.
        for value in [*self.params.values(), self.exposure, *self.sky.parameters(), info["means2d"]]:
            if value.grad is not None:
                value.grad.nan_to_num_(0.0, 0.0, 0.0)

        for optimizer in list(self.optimizers.values()) + [self.other]:
            optimizer.step()
            optimizer.zero_grad(set_to_none=True)
        # Positions settle down towards the end.
        self.optimizers["means"].param_groups[0]["lr"] = 1.6e-4 * self.scene_scale * 0.01 ** (step / self.settings.steps)
        if len(self.params["means"]) >= self.settings.max_splats:
            self.strategy.refine_stop_iter = min(self.strategy.refine_stop_iter, step)
        self.strategy.step_post_backward(self.params, self.optimizers, self.state, step, info, packed=False)
        self.tidy(step)
        return float(loss.detach()), float(l1.detach())

    def tidy(self, step):
        """Takes out fog: splats that drifted into the car's space, and ones no second view needs."""
        last = step == self.settings.steps - 1
        if step % self.settings.refine_every == 0 or last:
            gone = self.car_space.inside(self.params["means"])
            if gone.any():
                remove(self.params, self.optimizers, self.state, gone)
        # Fading every splat now and then lets those that help only one picture die out. The
        # strategy means to do this itself, but in gsplat 1.5.3 its condition is never true.
        every = max(1, int(self.settings.steps * self.settings.reset_share))
        # Not so late that faded splats have no time to show they are needed.
        if step > 0 and step % every == 0 and step + every // 2 <= self.strategy.refine_stop_iter:
            reset_opa(self.params, self.optimizers, self.state, value=self.strategy.prune_opa * 2)

    def run(self, log=print):
        for step in range(self.settings.steps):
            loss, l1 = self.step(step)
            if step % 500 == 0 or step == self.settings.steps - 1:
                log(f"step {step}: loss {loss:.4f}, pixel error {l1:.4f}, {len(self.params['means'])} splats")

    def exposure_for(self, sample, neighbours=8):
        """A held-out picture has no learned brightness: the average of the same view's nearest
        moments. One neighbour's alone can carry a colour cast."""
        near = sorted((abs(s.frame - sample.frame), i) for i, s in enumerate(self.train_samples) if s.view == sample.view)
        return self.exposure[[i for _, i in near[:neighbours]]].mean(0).detach() if near else None

    @torch.no_grad()
    def picture(self, viewmat, K, width, height, exposure=None, near=None):
        """near: splats closer to the camera than this are not drawn (metres)."""
        image, _, _ = render_full(
            self.params, self.sky, viewmat, K, width, height, self.render, near or self.settings.lens_clear
        )
        if exposure is not None:
            image = image * torch.exp(exposure[0]) + exposure[1]
        return image.clamp(0, 1)
