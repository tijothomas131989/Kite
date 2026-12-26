"""A very small splat renderer in plain torch, so the training loop can be tested without a
graphics card. Round splats only, a few hundred of them, tiny pictures. Not for real use."""

import torch


def render(params, viewmat, K, width, height):
    means = params["means"]
    n = len(means)
    cam = means @ viewmat[:3, :3].T + viewmat[:3, 3]
    z = cam[:, 2]
    front = z > 0.2
    safe = torch.where(front, z, torch.ones_like(z))
    means2d = torch.stack([K[0, 0] * cam[:, 0] / safe + K[0, 2], K[1, 1] * cam[:, 1] / safe + K[1, 2]], -1)[None]
    size = torch.exp(params["scales"]).mean(1)
    sigma = (K[0, 0] * size / safe).clamp(0.5, width / 4)
    v, u = torch.meshgrid(torch.arange(height) + 0.5, torch.arange(width) + 0.5, indexing="ij")
    pixels = torch.stack([u, v], -1).reshape(-1, 2)
    d2 = ((pixels[:, None, :] - means2d[0][None]) ** 2).sum(-1)
    alpha = torch.exp(-0.5 * d2 / sigma**2) * torch.sigmoid(params["opacities"]) * front
    order = torch.argsort(z)
    alpha = alpha[:, order].clamp(max=0.999)
    through = torch.cumprod(1 - alpha, 1)
    before = torch.cat([torch.ones_like(through[:, :1]), through[:, :-1]], 1)
    weight = before * alpha
    rgb = weight @ torch.sigmoid(params["colors"])[order]
    coverage = 1 - through[:, -1:]
    radii = torch.where(front, 3 * sigma, torch.zeros_like(sigma)).detach()
    info = {
        "means2d": means2d,
        "radii": radii[None, :, None].expand(1, n, 2),
        "gaussian_ids": None,
        "width": width,
        "height": height,
        "n_cameras": 1,
    }
    return rgb.reshape(height, width, 3), coverage.reshape(height, width, 1), info
