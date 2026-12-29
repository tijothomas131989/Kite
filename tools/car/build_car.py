"""
Kite's own car model: a tall five-door hatchback of the Wagon R's size and shape,
with no name and no badge anywhere. Everything here is made by this script (no
downloaded model or picture), so the output is Kite's own.

It writes, into app/src/main/assets/car/:
  car.bin            the triangles for the 3D road and camera views
  mask.png           where the windows, black trim and lamps are on the body
  <angle>.webp       a studio picture of the car with black paint
  <angle>_paint.webp what white paint adds; the app tints it with the chosen colour
                     (picture = base + paint x colour, in linear light)

Run (Blender's Python package, a build tool only; nothing of it ships):
  uv venv --python 3.13 .venv && uv pip install --python .venv/bin/python bpy numpy pillow
  .venv/bin/python tools/car/build_car.py            # mesh, mask and all pictures
  .venv/bin/python tools/car/build_car.py --no-render  # mesh and mask only
"""

import argparse
import math
import struct
import sys
import tempfile
from pathlib import Path

import bpy  # first: it puts bmesh and mathutils on the path
import bmesh
import numpy as np
from mathutils import Vector
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parents[2] / "app/src/main/assets/car"

# Car frame, metres: x right, y forward, z up, origin on the ground under the middle.
LENGTH = 3.655
WIDTH = 1.62
FRONT_AXLE = 1.17
REAR_AXLE = -1.265
WHEEL_R = 0.293
ARCH_R = 0.352
TRACK = 1.42

# Material codes, as app/.../domain/usecase/WorldGeometry.kt (Mat) has them.
PAINT, GLASS, TYRE, RIM, TAIL, PLATE, TRIM, HEAD, CHROME = 9, 10, 11, 12, 13, 14, 15, 16, 19
SHELL_FRONT, SHELL_REAR = 100, 101

# The mask picture: side view, front view, rear view next to each other.
ATLAS_W, ATLAS_H = 2048, 512
SIDE = (0, 1024, -1.90, 1.90)  # first column, width, y from, y to
FRONT = (1024, 512, -0.95, 0.95)
REAR = (1536, 512, -0.95, 0.95)
Z0, Z1 = 0.0, 1.80


def curve(points):
    """A smooth curve through (y, value) points (monotone cubic, so it never overshoots)."""
    xs = [p[0] for p in points]
    vs = [p[1] for p in points]
    n = len(xs)
    d = [(vs[i + 1] - vs[i]) / (xs[i + 1] - xs[i]) for i in range(n - 1)]
    m = [d[0]] + [0.0 if d[i - 1] * d[i] <= 0 else 2 * d[i - 1] * d[i] / (d[i - 1] + d[i]) for i in range(1, n - 1)] + [d[-1]]

    def at(x):
        x = min(max(x, xs[0]), xs[-1])
        i = 0
        while i < n - 2 and x > xs[i + 1]:
            i += 1
        h = xs[i + 1] - xs[i]
        t = (x - xs[i]) / h
        t2, t3 = t * t, t * t * t
        return (vs[i] * (2 * t3 - 3 * t2 + 1) + m[i] * h * (t3 - 2 * t2 + t)
                + vs[i + 1] * (-2 * t3 + 3 * t2) + m[i + 1] * h * (t3 - t2))

    return at


# Side and plan outlines of the body.
Z_BOTTOM = curve([(-1.822, 0.50), (-1.78, 0.37), (-1.62, 0.30), (-0.6, 0.27), (1.55, 0.27), (1.74, 0.29), (1.828, 0.40)])
Z_TOP = curve([(-1.822, 1.02), (-1.806, 1.28), (-1.775, 1.50), (-1.72, 1.61), (-1.58, 1.662), (-1.0, 1.678), (-0.3, 1.675),
               (0.12, 1.648), (0.34, 1.600), (0.60, 1.435), (0.86, 1.245), (1.02, 1.108), (1.12, 1.072), (1.40, 1.020),
               (1.62, 0.955), (1.74, 0.885), (1.80, 0.800), (1.828, 0.690)])
Z_BELT = curve([(-1.822, 0.96), (-1.55, 1.13), (-0.6, 1.095), (0.5, 1.065), (0.95, 1.05), (1.828, 1.00)])
W_BODY = curve([(-1.822, 0.655), (-1.79, 0.728), (-1.72, 0.772), (-1.45, 0.800), (0.0, 0.806), (1.15, 0.800),
                (1.50, 0.782), (1.68, 0.748), (1.78, 0.680), (1.828, 0.560)])
W_ROOF = curve([(-1.822, 0.60), (-1.62, 0.655), (-0.5, 0.672), (0.34, 0.660), (0.80, 0.665), (1.10, 0.700), (1.828, 0.45)])


def section(y, fine):
    """Half of the cross-section at [y], from the middle of the floor to the middle of the top."""
    zb, zt, w = Z_BOTTOM(y), Z_TOP(y), W_BODY(y)
    belt = min(Z_BELT(y), zt - 0.045)
    cabin = min(max((zt - belt - 0.05) / 0.25, 0.0), 1.0)
    belt_w = w - 0.040 - 0.030 * (1 - cabin)
    roof_w = min(W_ROOF(y), belt_w) * cabin + belt_w * 0.90 * (1 - cabin)
    mid = min(0.70, belt - 0.16)
    z7 = max(belt + 0.45 * (zt - belt), zt - 0.105)
    z8 = max(z7 + 0.002, zt - 0.028)
    p = [(0.0, zb), (w * 0.62, zb), (w * 0.86, zb + 0.012), (w * 0.955, zb + 0.075), (w * 0.985, zb + 0.20),
         (w, mid), (w * 0.992, max(mid + 0.02, belt - 0.11)), (belt_w, belt), (roof_w, z7), (roof_w * 0.88, z8),
         (roof_w * 0.52, max(z8, zt - 0.007)), (0.0, zt)]
    steps = [2, 2, 3, 3, 5, 4, 3, 6, 3, 4, 4] if fine else [1, 1, 2, 2, 2, 2, 2, 3, 2, 2, 2]
    out = [p[0]]
    for i in range(len(p) - 1):
        p0 = p[max(i - 1, 0)]
        p1, p2 = p[i], p[i + 1]
        p3 = p[min(i + 2, len(p) - 1)]
        for s in range(1, steps[i] + 1):
            t = s / steps[i]
            t2, t3 = t * t, t * t * t
            # A gentle Catmull-Rom: round corners, no bulges.
            k = 0.32
            m1 = ((p2[0] - p0[0]) * k, (p2[1] - p0[1]) * k)
            m2 = ((p3[0] - p1[0]) * k, (p3[1] - p1[1]) * k)
            x = p1[0] * (2 * t3 - 3 * t2 + 1) + m1[0] * (t3 - 2 * t2 + t) + p2[0] * (-2 * t3 + 3 * t2) + m2[0] * (t3 - t2)
            z = p1[1] * (2 * t3 - 3 * t2 + 1) + m1[1] * (t3 - 2 * t2 + t) + p2[1] * (-2 * t3 + 3 * t2) + m2[1] * (t3 - t2)
            out.append((max(x, 0.0), z))
    return out


def stations(fine):
    ys = [-1.822, -1.814, -1.806, -1.795, -1.78, -1.76, -1.735, -1.705, -1.66, -1.60]
    ys += list(np.arange(-1.52, 1.56, 0.032 if fine else 0.075))
    ys += [1.56, 1.61, 1.66, 1.70, 1.73, 1.755, 1.775, 1.79, 1.802, 1.812, 1.82, 1.828]
    return ys


class Mesh:
    """Triangles with a material each; [smooth] says whether normals are shared across them."""

    def __init__(self):
        self.parts = []  # (name, material, vertices, faces, smooth)

    def add(self, material, verts, faces, smooth=True):
        self.parts.append((material, verts, faces, smooth))

    def box(self, material, centre, size, rot_x=0.0, bevel=0.0, rot_y=0.0):
        bm = bmesh.new()
        bmesh.ops.create_cube(bm, size=1.0)
        bmesh.ops.scale(bm, vec=Vector(size), verts=bm.verts)
        if bevel > 0:
            bmesh.ops.bevel(bm, geom=list(bm.edges), offset=bevel, segments=3, profile=0.6, affect="EDGES")
        ca, sa = math.cos(rot_x), math.sin(rot_x)
        cb, sb = math.cos(rot_y), math.sin(rot_y)
        verts = []
        for v in bm.verts:
            x, y, z = v.co
            x, z = x * cb + z * sb, -x * sb + z * cb
            y, z = y * ca - z * sa, y * sa + z * ca
            verts.append((x + centre[0], y + centre[1], z + centre[2]))
        bm.verts.index_update()
        faces = [[v.index for v in f.verts] for f in bm.faces]
        bm.free()
        self.add(material, verts, faces, smooth=bevel > 0)

    def revolve_x(self, material, centre, profile, segments, smooth=True):
        """A shape turned round the car's left-right axis: [profile] is (radius, x offset) pairs."""
        verts, faces = [], []
        cx, cy, cz = centre
        n = len(profile)
        for k in range(segments):
            a = 2 * math.pi * k / segments
            for r, dx in profile:
                verts.append((cx + dx, cy + r * math.cos(a), cz + r * math.sin(a)))
        for k in range(segments):
            k1 = (k + 1) % segments
            for i in range(n - 1):
                faces.append([k * n + i, k1 * n + i, k1 * n + i + 1, k * n + i + 1])
        self.add(material, verts, faces, smooth)


def body(mesh, fine):
    ys = stations(fine)
    rings = []
    for y in ys:
        half = section(y, fine)
        ring = [(x, y, z) for x, z in half] + [(-x, y, z) for x, z in reversed(half[1:-1])]
        rings.append(ring)
    n = len(rings[0])
    verts = [v for r in rings for v in r]

    # Points inside a wheel opening move out onto its circle, so its edge is clean.
    inside = []
    for i, (x, y, z) in enumerate(verts):
        hit = False
        for a in (FRONT_AXLE, REAR_AXLE):
            d = math.hypot(y - a, z - WHEEL_R)
            if abs(x) > 0.44 and d < ARCH_R:
                hit = True
                if z < WHEEL_R:  # below the hub the opening's sides go straight down
                    half = math.sqrt(ARCH_R ** 2 - (z - WHEEL_R) ** 2)
                    verts[i] = (x, a + math.copysign(half, y - a), z)
                elif d > 1e-6:
                    verts[i] = (x, a + (y - a) * ARCH_R / d, WHEEL_R + (z - WHEEL_R) * ARCH_R / d)
        inside.append(hit)

    front, rear = [], []
    for s in range(len(rings) - 1):
        for k in range(n):
            k1 = (k + 1) % n
            f = [s * n + k, s * n + k1, (s + 1) * n + k1, (s + 1) * n + k]
            if all(inside[i] for i in f):
                continue
            (front if (ys[s] + ys[s + 1]) / 2 > 0 else rear).append(f)
    mesh.add(SHELL_REAR, verts, rear)
    mesh.add(SHELL_FRONT, verts, front)
    # The nose and the tail: the end rings closed by strips across.
    half = len(section(0.0, fine))
    for mat, s, flip in ((SHELL_REAR, 0, False), (SHELL_FRONT, len(rings) - 1, True)):
        ring = rings[s]
        faces = []
        for k in range(half - 1):
            left = lambda i: i if i == 0 or i == half - 1 else n - i
            f = [k, k + 1, left(k + 1), left(k)]
            f = list(dict.fromkeys(f))
            faces.append(f[::-1] if flip else f)
        mesh.add(mat, ring, faces, smooth=False)


def arches(mesh, fine):
    steps = 36 if fine else 16
    for axle in (FRONT_AXLE, REAR_AXLE):
        for side in (-1.0, 1.0):
            # Black cladding round the opening, lying on the body.
            verts, faces = [], []
            prof = [(ARCH_R - 0.016, -0.050), (ARCH_R - 0.016, 0.008), (ARCH_R + 0.008, 0.018), (ARCH_R + 0.040, 0.012),
                    (ARCH_R + 0.050, -0.012)]
            n = len(prof)
            for k in range(steps + 1):
                a = math.radians(-12) + math.radians(204) * k / steps
                for r, out in prof:
                    y = axle + r * math.cos(a)
                    z = WHEEL_R + r * math.sin(a)
                    x = min(W_BODY(y), 0.806) * 0.992 + out
                    verts.append((side * x, y, z))
            for k in range(steps):
                for i in range(n - 1):
                    f = [k * n + i, (k + 1) * n + i, (k + 1) * n + i + 1, k * n + i + 1]
                    faces.append(f if side > 0 else f[::-1])
            mesh.add(TRIM, verts, faces)
            # The dark wheel well behind the wheel.
            verts, faces = [], []
            for k in range(steps + 1):
                a = math.radians(-10) + math.radians(200) * k / steps
                y = axle + (ARCH_R - 0.008) * math.cos(a)
                z = WHEEL_R + (ARCH_R - 0.008) * math.sin(a)
                verts += [(side * 0.40, y, z), (side * (W_BODY(y) * 0.985), y, z), (side * 0.40, axle, WHEEL_R)]
            for k in range(steps):
                a0, a1 = k * 3, (k + 1) * 3
                faces.append([a0, a0 + 1, a1 + 1, a1])
                faces.append([a0 + 2, a0, a1])
            mesh.add(TRIM, verts, faces, smooth=False)


def wheels(mesh, fine):
    seg = 56 if fine else 20
    r = WHEEL_R
    for axle in (FRONT_AXLE, REAR_AXLE):
        for side in (-1.0, 1.0):
            c = (side * TRACK / 2, axle, r)
            tyre = [(0.190, -0.072), (0.232, -0.086), (0.268, -0.083), (r - 0.010, -0.070), (r, -0.052), (r, -0.030),
                    (r - 0.007, -0.027), (r - 0.007, -0.021), (r, -0.018), (r, 0.018), (r - 0.007, 0.021),
                    (r - 0.007, 0.027), (r, 0.030), (r, 0.052), (r - 0.010, 0.070), (0.268, 0.083), (0.232, 0.086),
                    (0.190, 0.072)]
            if not fine:
                tyre = [(0.190, -0.072), (0.268, -0.083), (r, -0.055), (r, 0.055), (0.268, 0.083), (0.190, 0.072)]
            mesh.revolve_x(TYRE, c, tyre, seg)

            def at(dx, radius, seg_=seg, mat=RIM, profile=None):
                mesh.revolve_x(mat, c, profile, seg_)

            out = side
            # Rim lip, barrel, dark backing, spokes and centre cap.
            at(0, 0, mat=RIM, profile=[(0.192, out * 0.070), (0.190, out * 0.080), (0.176, out * 0.078), (0.170, out * 0.060), (0.168, out * 0.010)])
            at(0, 0, mat=TRIM, profile=[(0.170, out * 0.012), (0.001, out * 0.012)])
            at(0, 0, mat=CHROME if not fine else RIM, profile=[(0.062, out * 0.048), (0.058, out * 0.070), (0.040, out * 0.078), (0.001, out * 0.080)])
            for spoke in range(5):
                base = 2 * math.pi * spoke / 5 + math.radians(18)
                for twin in (-1.0, 1.0):
                    a0 = base + twin * 0.11
                    a1 = base + twin * 0.17
                    w0, w1 = 0.014, 0.011
                    pts = []
                    for radius, a, w, depth in ((0.052, a0, w0, 0.070), (0.172, a1, w1, 0.068)):
                        cy, cz = radius * math.cos(a), radius * math.sin(a)
                        ty, tz = -math.sin(a) * w, math.cos(a) * w
                        pts += [(c[0] + out * depth, c[1] + cy - ty, c[2] + cz - tz),
                                (c[0] + out * depth, c[1] + cy + ty, c[2] + cz + tz),
                                (c[0] + out * (depth - 0.028), c[1] + cy - ty * 1.3, c[2] + cz - tz * 1.3),
                                (c[0] + out * (depth - 0.028), c[1] + cy + ty * 1.3, c[2] + cz + tz * 1.3)]
                    faces = [[0, 1, 5, 4], [2, 0, 4, 6], [1, 3, 7, 5]]
                    mesh.add(RIM, pts, faces if out > 0 else [f[::-1] for f in faces], smooth=False)


def details(mesh, fine):
    for side in (-1.0, 1.0):
        # Door mirrors on short black stalks.
        mesh.box(TRIM, (side * 0.815, 0.83, 1.085), (0.11, 0.05, 0.035), bevel=0.01)
        mesh.box(PAINT, (side * 0.905, 0.80, 1.135), (0.115, 0.085, 0.135), bevel=0.035 if fine else 0.02)
        mesh.box(GLASS, (side * 0.905, 0.753, 1.135), (0.092, 0.012, 0.108), bevel=0.004)
        # Door handles.
        for y, z in ((0.02, 0.975), (-0.83, 0.985)):
            mesh.box(TRIM, (side * (W_BODY(y) * 0.988), y, z), (0.018, 0.165, 0.048), bevel=0.008)
            mesh.box(PAINT, (side * (W_BODY(y) * 0.988 + 0.010), y, z + 0.004), (0.022, 0.140, 0.030), bevel=0.01)
        # Fog lamps and rear reflectors.
        mesh.box(CHROME, (side * 0.47, 1.815, 0.455), (0.095, 0.02, 0.055), bevel=0.012)
        mesh.box(TAIL, (side * 0.53, -1.822, 0.55), (0.14, 0.016, 0.038), bevel=0.006)
    # Grille bars, plates, spoiler with its stop lamp, antenna, wipers, exhaust.
    for z, w in ((0.800, 0.64), (0.730, 0.54)):
        mesh.box(CHROME, (0.0, 1.822 if z < 0.75 else 1.806, z), (w, 0.018, 0.016), bevel=0.006)
    mesh.box(PLATE, (0.0, 1.832, 0.575), (0.50, 0.012, 0.115), bevel=0.004)
    mesh.box(PLATE, (0.0, -1.826, 0.875), (0.50, 0.012, 0.125), bevel=0.004)
    mesh.box(CHROME, (0.0, -1.822, 0.962), (0.56, 0.018, 0.022), bevel=0.007)
    mesh.box(PAINT, (0.0, -1.700, 1.628), (0.98, 0.17, 0.034), rot_x=0.16, bevel=0.014)
    mesh.box(TAIL, (0.0, -1.788, 1.612), (0.26, 0.016, 0.020), bevel=0.005)
    mesh.box(TRIM, (0.0, -1.30, 1.715), (0.020, 0.10, 0.055), rot_x=-0.55, bevel=0.006)
    mesh.box(TRIM, (0.0, -1.355, 1.775), (0.008, 0.16, 0.008), rot_x=-0.60)
    for x0, x1 in ((-0.52, -0.02), (0.10, 0.56)):
        mesh.box(TRIM, ((x0 + x1) / 2, 0.985, 1.150), (x1 - x0, 0.022, 0.014), rot_x=-0.66, rot_y=-0.05)
    mesh.box(TRIM, (0.05, -1.812, 1.215), (0.40, 0.016, 0.018), bevel=0.004)
    mesh.revolve_x(CHROME, (0.48, -1.70, 0.315), [(0.030, -0.001), (0.031, 0.0)], 12)
    mesh.box(CHROME, (0.48, -1.755, 0.315), (0.085, 0.10, 0.045), bevel=0.018)
    # The floor, dark.
    mesh.box(TRIM, (0.0, -0.05, 0.285), (0.95, 3.2, 0.03))


def model(fine):
    mesh = Mesh()
    body(mesh, fine)
    arches(mesh, fine)
    wheels(mesh, fine)
    details(mesh, fine)
    return mesh


# ---------------------------------------------------------------- the mask

def draw_mask():
    """Red: window glass. Green: black trim and the gaps between doors. Blue: lamps."""
    k = 4
    layers = [Image.new("L", (ATLAS_W * k, ATLAS_H * k), 0) for _ in range(3)]
    pens = [ImageDraw.Draw(i) for i in layers]

    def px(panel, u, z):
        x0, w, u0, u1 = panel
        return ((x0 + (u - u0) / (u1 - u0) * w) * k, (Z1 - z) / (Z1 - Z0) * ATLAS_H * k)

    def poly(layer, panel, pts, value=255):
        pens[layer].polygon([px(panel, u, z) for u, z in pts], fill=value)

    def line(layer, panel, pts, width):
        x0, w, u0, u1 = panel
        pens[layer].line([px(panel, u, z) for u, z in pts], fill=255, width=max(1, int(width / (u1 - u0) * w * k)), joint="curve")

    def rounded(layer, panel, u0, z0, u1, z1, r):
        a, b = px(panel, u0, z1), px(panel, u1, z0)
        rad = r / (panel[3] - panel[2]) * panel[1] * k
        pens[layer].rounded_rectangle([a[0], a[1], b[0], b[1]], radius=rad, fill=255)

    glass, black, lamp = 0, 1, 2
    # Side (u = y): the black window line, then the three windows in it.
    poly(black, SIDE, [(0.95, 1.085), (0.36, 1.585), (-0.20, 1.600), (-1.10, 1.575), (-1.43, 1.50), (-1.50, 1.11),
                       (-1.0, 1.085), (0.5, 1.070)])
    poly(glass, SIDE, [(0.845, 1.125), (0.335, 1.545), (-0.08, 1.560), (-0.10, 1.120)])
    poly(glass, SIDE, [(-0.215, 1.118), (-0.20, 1.560), (-0.90, 1.548), (-1.00, 1.490), (-1.02, 1.118)])
    poly(glass, SIDE, [(-1.13, 1.130), (-1.11, 1.525), (-1.36, 1.470), (-1.425, 1.150)])
    # Door gaps.
    line(black, SIDE, [(0.90, 1.075), (0.86, 0.80), (0.82, 0.52), (0.74, 0.40)], 0.012)
    line(black, SIDE, [(-0.155, 1.09), (-0.165, 0.75), (-0.165, 0.39)], 0.012)
    line(black, SIDE, [(-1.06, 1.09), (-1.055, 0.86), (-0.95, 0.68), (-0.87, 0.54), (-0.84, 0.40)], 0.012)
    line(black, SIDE, [(0.74, 0.40), (-0.84, 0.40)], 0.012)
    # A crease along the doors, and the black sill.
    line(black, SIDE, [(0.80, 0.585), (-0.82, 0.60)], 0.007)
    poly(black, SIDE, [(1.90, 0.0), (1.90, 0.335), (1.60, 0.375), (-1.66, 0.385), (-1.90, 0.44), (-1.90, 0.0)])
    # Lamps seen from the side.
    poly(lamp, SIDE, [(1.90, 0.915), (1.68, 0.915), (1.50, 0.935), (1.57, 0.850), (1.66, 0.790), (1.90, 0.780)])
    poly(lamp, SIDE, [(-1.90, 1.02), (-1.745, 1.03), (-1.700, 1.30), (-1.660, 1.53), (-1.90, 1.53)])

    # Front (u = x): windscreen, grille, headlamps, lower air inlet.
    poly(black, FRONT, [(-0.665, 1.085), (-0.600, 1.605), (0.600, 1.605), (0.665, 1.085)])
    poly(glass, FRONT, [(-0.625, 1.115), (-0.565, 1.570), (0.565, 1.570), (0.625, 1.115)])
    poly(black, FRONT, [(-0.345, 0.840), (0.345, 0.840), (0.285, 0.665), (-0.285, 0.665)])
    for s in (-1, 1):
        lamp_shape = [(s * 0.365, 0.850), (s * 0.62, 0.885), (s * 0.90, 0.915), (s * 0.90, 0.790), (s * 0.66, 0.735), (s * 0.385, 0.745)]
        poly(black, FRONT, lamp_shape)
        poly(lamp, FRONT, lamp_shape)
        pens[lamp].line([px(FRONT, s * 0.39, 0.790), px(FRONT, s * 0.66, 0.800), px(FRONT, s * 0.80, 0.850)], fill=0, width=11 * k // 2)
        rounded(black, FRONT, min(s * 0.43, s * 0.55), 0.405, max(s * 0.43, s * 0.55), 0.505, 0.04)
    poly(black, FRONT, [(-0.34, 0.480), (0.34, 0.480), (0.29, 0.350), (-0.29, 0.350)])
    poly(black, FRONT, [(-0.95, 0.0), (-0.95, 0.345), (0.95, 0.345), (0.95, 0.0)])

    # Rear (u = x): window, tall lamps on the pillars, black lower bumper, the hatch's gap.
    poly(black, REAR, [(-0.570, 1.085), (-0.540, 1.580), (0.540, 1.580), (0.570, 1.085)])
    poly(glass, REAR, [(-0.530, 1.120), (-0.505, 1.548), (0.505, 1.548), (0.530, 1.120)])
    for s in (-1, 1):
        poly(lamp, REAR, [(s * 0.595, 1.000), (s * 0.595, 1.525), (s * 0.90, 1.53), (s * 0.90, 0.99)])
        line(black, REAR, [(s * 0.580, 1.55), (s * 0.585, 0.98), (s * 0.565, 0.72), (s * 0.50, 0.66)], 0.010)
    line(black, REAR, [(-0.50, 0.66), (0.50, 0.66)], 0.010)
    poly(black, REAR, [(-0.95, 0.0), (-0.95, 0.545), (-0.62, 0.575), (0.62, 0.575), (0.95, 0.545), (0.95, 0.0)])

    img = Image.merge("RGB", [i.resize((ATLAS_W, ATLAS_H), Image.LANCZOS) for i in layers])
    return img


PLAIN = (0.002, 0.004)  # a spot of the mask with nothing on it


def panel_of(c):
    """The mask view a body face is drawn from, by where its middle is."""
    x, y, z = c
    if y > 1.66 or (0.25 < y < 1.25 and z > 1.07 and abs(x) < 0.668 - (z - 1.085) * 0.125):
        return FRONT
    if y < -1.70 or (y < -1.45 and z > 1.0 and abs(x) < 0.60):
        return REAR
    if abs(x) > 0.40:
        return SIDE
    return None  # roof and bonnet: plain paint


def projected_uv(p, panel):
    """Where a body vertex looks up the mask (u right, v down, 0..1)."""
    if panel is None:
        return PLAIN
    x, y, z = p
    u = y if panel is SIDE else x
    x0, w, u0, u1 = panel
    uu = (x0 + min(max((u - u0) / (u1 - u0), 0.002), 0.998) * w) / ATLAS_W
    vv = min(max((Z1 - z) / (Z1 - Z0), 0.002), 0.998)
    return (uu, vv)


def middle(verts, f):
    return [sum(verts[i][k] for i in f) / len(f) for k in range(3)]


def face_normal(verts, f):
    n = Vector((0, 0, 0))
    for i in range(len(f)):
        a, b = Vector(verts[f[i]]), Vector(verts[f[(i + 1) % len(f)]])
        n.x += (a.y - b.y) * (a.z + b.z)
        n.y += (a.z - b.z) * (a.x + b.x)
        n.z += (a.x - b.x) * (a.y + b.y)
    return n.normalized() if n.length > 1e-12 else Vector((0, 0, 1))


def oriented(mesh):
    """Every part with its faces turned outward, and each vertex's normal."""
    out = []
    for mat, verts, faces, smooth in mesh.parts:
        bm = bmesh.new()
        bv = [bm.verts.new(v) for v in verts]
        for f in faces:
            ids = list(dict.fromkeys(f))
            if len(ids) >= 3:
                try:
                    bm.faces.new([bv[i] for i in ids])
                except ValueError:
                    pass
        if mat in (SHELL_FRONT, SHELL_REAR):
            # The shell: outward is away from the line along the middle of the car.
            bm.normal_update()
            for f in bm.faces:
                c = f.calc_center_median()
                if len(f.verts) >= 3:
                    end = abs(f.normal.y) > 0.95 and (abs(c.y - (-1.822)) < 0.004 or abs(c.y - 1.828) < 0.004)
                    away = Vector((0, 1 if c.y > 0 else -1, 0)) if end else Vector((c.x, 0.0, c.z - 0.80))
                    if f.normal.dot(away) < 0:
                        f.normal_flip()
        else:
            bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        bm.normal_update()
        bm.verts.index_update()
        v2 = [tuple(v.co) for v in bm.verts]
        f2 = [[v.index for v in f.verts] for f in bm.faces]
        bm.free()
        out.append((mat, v2, f2, smooth))
    return out


def vertex_normals(verts, faces, smooth):
    fn = [face_normal(verts, f) for f in faces]
    if not smooth:
        return [[n] * len(f) for n, f in zip(fn, faces)], fn
    by_vertex = {}
    for n, f in zip(fn, faces):
        for i in f:
            by_vertex.setdefault(i, []).append(n)
    out = []
    for n, f in zip(fn, faces):
        corners = []
        for i in f:
            s = Vector((0, 0, 0))
            for m in by_vertex[i]:
                if m.dot(n) > 0.60:  # a sharper turn than about 53 degrees stays an edge
                    s += m
            corners.append(s.normalized() if s.length > 1e-9 else n)
        out.append(corners)
    return out, fn


def export_bin(mesh, path):
    """KCAR 1: count, then per vertex int16 x y z (mm), int8 normal, uint8 material, uint16 u v."""
    data = bytearray()
    count = 0
    for mat, verts, faces, smooth in oriented(mesh):
        corner, fn = vertex_normals(verts, faces, smooth)
        shell = mat in (SHELL_FRONT, SHELL_REAR)
        code = PAINT if shell else mat
        # Body faces carry their place in the mask; anything else painted points at plain paint.
        for f, n, cn in zip(faces, fn, corner):
            panel = panel_of(middle(verts, f)) if shell else None
            uvs = [projected_uv(verts[i], panel) for i in f]
            for k in range(1, len(f) - 1):
                for j in (0, k, k + 1):
                    x, y, z = verts[f[j]]
                    nn = cn[j]
                    data += struct.pack("<hhhbbbBHH", round(x * 1000), round(y * 1000), round(z * 1000),
                                        round(nn.x * 127), round(nn.y * 127), round(nn.z * 127),
                                        code + (0x80 if mat == SHELL_FRONT else 0),
                                        round(uvs[j][0] * 65535), round(uvs[j][1] * 65535))
                    count += 1
    path.write_bytes(b"KCAR" + struct.pack("<HI", 1, count) + bytes(data))
    return count


# ---------------------------------------------------------------- studio pictures

def principled(name, base, roughness, metallic=0.0, coat=0.0, emission=None, ior=1.5, specular=0.5):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*base, 1)
    b.inputs["Roughness"].default_value = roughness
    b.inputs["Metallic"].default_value = metallic
    b.inputs["IOR"].default_value = ior
    b.inputs["Coat Weight"].default_value = coat
    b.inputs["Coat Roughness"].default_value = 0.03
    b.inputs["Specular IOR Level"].default_value = specular
    if emission:
        b.inputs["Emission Color"].default_value = (*emission, 1)
        b.inputs["Emission Strength"].default_value = 1.0
    return m


# Windows mirror the studio only faintly: at full strength the windscreen faces the top
# softbox from straight ahead and renders as a white slab.
GLASS_SPECULAR = 0.12


def shell_material(name, mask, lamp_base, lamp_emission, paint_nodes):
    """Paint, with glass, black trim and the lamps put on it where the mask says."""
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = mask
    tex.extension = "EXTEND"
    split = nt.nodes.new("ShaderNodeSeparateColor")
    nt.links.new(tex.outputs["Color"], split.inputs["Color"])

    def bsdf(base, rough, metal=0.0, coat=0.0, emission=None, specular=0.5):
        b = nt.nodes.new("ShaderNodeBsdfPrincipled")
        b.inputs["Base Color"].default_value = (*base, 1)
        b.inputs["Roughness"].default_value = rough
        b.inputs["Metallic"].default_value = metal
        b.inputs["Coat Weight"].default_value = coat
        b.inputs["Coat Roughness"].default_value = 0.03
        b.inputs["Specular IOR Level"].default_value = specular
        if emission:
            b.inputs["Emission Color"].default_value = (*emission, 1)
            b.inputs["Emission Strength"].default_value = 1.0
        return b

    def mix(below, above, factor):
        node = nt.nodes.new("ShaderNodeMixShader")
        nt.links.new(factor, node.inputs["Fac"])
        nt.links.new(below, node.inputs[1])
        nt.links.new(above, node.inputs[2])
        return node.outputs["Shader"]

    paint = bsdf((0.0, 0.0, 0.0), 0.32, metal=0.0, coat=1.0)
    paint_nodes.append(paint)
    black = bsdf((0.006, 0.006, 0.007), 0.30, coat=0.3)
    glass = bsdf((0.012, 0.016, 0.022), 0.02, specular=GLASS_SPECULAR)
    lamp = bsdf(lamp_base, 0.08, metal=0.75 if lamp_emission is None else 0.1, coat=1.0, emission=lamp_emission)
    s = mix(paint.outputs["BSDF"], black.outputs["BSDF"], split.outputs["Green"])
    s = mix(s, glass.outputs["BSDF"], split.outputs["Red"])
    s = mix(s, lamp.outputs["BSDF"], split.outputs["Blue"])
    nt.links.new(s, out.inputs["Surface"])
    return m


def build_scene(mesh, mask_path):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    mask = bpy.data.images.load(str(mask_path))
    mask.colorspace_settings.name = "Non-Color"
    paint_nodes = []
    materials = {
        SHELL_FRONT: shell_material("front", mask, (0.80, 0.82, 0.85), None, paint_nodes),
        SHELL_REAR: shell_material("rear", mask, (0.36, 0.006, 0.008), (0.050, 0.0, 0.0), paint_nodes),
        GLASS: principled("glass", (0.012, 0.016, 0.022), 0.02, specular=GLASS_SPECULAR),
        TYRE: principled("tyre", (0.010, 0.010, 0.011), 0.78),
        RIM: principled("rim", (0.62, 0.63, 0.65), 0.24, metallic=1.0),
        TAIL: principled("tail", (0.36, 0.006, 0.008), 0.10, coat=1.0, emission=(0.05, 0, 0)),
        PLATE: principled("plate", (0.78, 0.78, 0.76), 0.35),
        TRIM: principled("trim", (0.007, 0.007, 0.008), 0.48),
        CHROME: principled("chrome", (0.86, 0.87, 0.89), 0.10, metallic=1.0),
    }
    p = principled("paint", (0, 0, 0), 0.32, coat=1.0)
    materials[PAINT] = p
    paint_nodes.append(p.node_tree.nodes["Principled BSDF"])

    for i, (mat, verts, faces, smooth) in enumerate(oriented(mesh)):
        me = bpy.data.meshes.new(f"part{i}")
        me.from_pydata(verts, [], faces)
        me.materials.append(materials[mat])
        corner, fn = vertex_normals(verts, faces, smooth)
        if mat in (SHELL_FRONT, SHELL_REAR):
            uv = me.uv_layers.new(name="mask")
            li = 0
            for f in faces:
                panel = panel_of(middle(verts, f))
                for i_v in f:
                    u, v = projected_uv(verts[i_v], panel)
                    uv.data[li].uv = (u, 1.0 - v)
                    li += 1
        me.polygons.foreach_set("use_smooth", [True] * len(faces))
        me.normals_split_custom_set([tuple(c) for cn in corner for c in cn])
        ob = bpy.data.objects.new(f"part{i}", me)
        scene.collection.objects.link(ob)

    # The floor only catches the car's shadow; the picture around the car stays clear.
    bpy.ops.mesh.primitive_plane_add(size=40, location=(0, 0, 0))
    floor = bpy.context.object
    floor.is_shadow_catcher = True
    floor.visible_glossy = False
    floor.data.materials.append(principled("floor", (0.18, 0.18, 0.19), 0.6))

    world = bpy.data.worlds.new("studio")
    scene.world = world
    world.use_nodes = True
    nt = world.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputWorld")
    bg = nt.nodes.new("ShaderNodeBackground")
    coord = nt.nodes.new("ShaderNodeTexCoord")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    rng = nt.nodes.new("ShaderNodeMapRange")
    rng.inputs["From Min"].default_value = -0.3
    rng.inputs["From Max"].default_value = 1.0
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    els = ramp.color_ramp.elements
    els[0].position, els[0].color = 0.0, (0.03, 0.03, 0.035, 1)
    els[1].position, els[1].color = 0.22, (0.10, 0.11, 0.12, 1)
    for pos, col in ((0.26, (0.34, 0.36, 0.40, 1)), (0.36, (0.20, 0.22, 0.26, 1)), (1.0, (0.62, 0.66, 0.74, 1))):
        e = els.new(pos)
        e.color = col
    nt.links.new(coord.outputs["Generated"], sep.inputs["Vector"])
    nt.links.new(sep.outputs["Z"], rng.inputs["Value"])
    nt.links.new(rng.outputs["Result"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], bg.inputs["Color"])
    nt.links.new(bg.outputs["Background"], out.inputs["Surface"])

    def area(name, location, energy, size, size_y):
        light = bpy.data.lights.new(name, "AREA")
        light.shape = "RECTANGLE"
        light.size, light.size_y = size, size_y
        light.energy = energy
        ob = bpy.data.objects.new(name, light)
        ob.location = location
        ob.rotation_euler = (Vector((0, 0, 0.8)) - Vector(location)).to_track_quat("-Z", "Y").to_euler()
        scene.collection.objects.link(ob)

    area("top", (0.0, 0.3, 4.6), 230, 3.0, 4.5)
    area("key", (4.2, 3.2, 2.6), 130, 2.2, 0.9)
    area("fill", (-4.6, 0.5, 1.9), 60, 4.0, 0.7)
    area("back", (1.5, -4.5, 2.4), 90, 3.0, 0.8)

    cam = bpy.data.cameras.new("cam")
    cam.lens = 85
    camera = bpy.data.objects.new("cam", cam)
    scene.collection.objects.link(camera)
    scene.camera = camera
    scene.render.engine = "CYCLES"
    scene.cycles.device = "CPU"
    scene.cycles.use_denoising = True
    scene.cycles.max_bounces = 6
    scene.render.film_transparent = True
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGBA"
    # Plain sRGB, so that base + paint x colour is right after undoing it.
    scene.view_settings.view_transform = "Standard"
    return scene, camera, paint_nodes


# Where the camera stands, degrees from straight ahead, turning to the car's right.
ANGLES = {"front_left": 320, "front": 0, "front_right": 40, "right": 90, "back_right": 140, "back": 180, "back_left": 220, "left": 270}


def render(mesh, mask_path, only=None, samples=64, width=1280, height=720):
    scene, camera, paint_nodes = build_scene(mesh, mask_path)
    scene.cycles.samples = samples
    scene.render.resolution_x, scene.render.resolution_y = width, height
    tmp = Path(tempfile.mkdtemp())
    for name, degrees in ANGLES.items():
        if only and name not in only:
            continue
        a = math.radians(degrees)
        dist, elevation = 10.4, math.radians(9.5)
        target = Vector((0.0, 0.0, 0.78))
        camera.location = target + Vector((math.sin(a) * math.cos(elevation), math.cos(a) * math.cos(elevation), math.sin(elevation))) * dist
        camera.rotation_euler = (target - camera.location).to_track_quat("-Z", "Y").to_euler()
        pictures = []
        for tone in (0.0, 1.0):
            for b in paint_nodes:
                b.inputs["Base Color"].default_value = (tone, tone, tone, 1)
            scene.render.filepath = str(tmp / f"{name}_{int(tone)}.png")
            bpy.ops.render.render(write_still=True)
            pictures.append(np.asarray(Image.open(scene.render.filepath).convert("RGBA"), dtype=np.float64) / 255.0)
        save(name, pictures[0], pictures[1])
        print("rendered", name, flush=True)


def lin(c):
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def srgb(c):
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.maximum(c, 0) ** (1 / 2.4) - 0.055)


def soften_shadow(base):
    """
    Ends the floor shadow softly. The shadow catcher leaves a faint veil out to the edges,
    which showed as a box around the car on the card.
    """
    height, width = base.shape[:2]
    alpha = base[..., 3]
    veil = 0.1
    shadow = np.clip((alpha - veil) / (1 - veil), 0, 1)

    def ramp(distance, over):
        t = np.clip(distance / over, 0, 1)
        return t * t * (3 - 2 * t)

    columns, rows = np.arange(width), np.arange(height)
    sides = ramp(np.minimum(columns, columns[::-1]), 0.1 * width)
    foot = ramp(rows[::-1], 0.045 * height)
    base[..., 3] = np.where(alpha > 0.94, alpha, shadow * foot[:, None] * sides[None, :])
    return base


def save(name, black, white):
    """The base picture (black paint, with its see-through edge) and what white paint adds."""
    base = soften_shadow(black.copy())
    base[base[..., 3] < 0.008] = 0.0
    paint = srgb(np.clip(lin(white[..., :3]) - lin(black[..., :3]), 0, 1))
    paint[paint < 0.02] = 0.0
    paint[base[..., 3] < 0.008] = 0.0
    Image.fromarray((base * 255 + 0.5).astype(np.uint8), "RGBA").save(OUT / f"{name}.webp", quality=88, method=6)
    Image.fromarray((paint * 255 + 0.5).astype(np.uint8), "RGB").save(OUT / f"{name}_paint.webp", quality=88, method=6)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-render", action="store_true")
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--samples", type=int, default=64)
    args = ap.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    mask = draw_mask()
    mask.save(OUT / "mask.png", optimize=True)
    count = export_bin(model(fine=False), OUT / "car.bin")
    print(f"car.bin: {count} vertices, {count // 3} triangles", flush=True)
    if not args.no_render:
        render(model(fine=True), OUT / "mask.png", only=args.only, samples=args.samples)


if __name__ == "__main__":
    main()
