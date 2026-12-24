# Python twin of the app's world builder (D93, V3.3: WorldBuilder, WorldGrid, KeyPicker, RoadScale),
# for the shader harness: builds a clip's measured world and writes <clip>/world.bin.
#   python kworld.py <clip>          (run from the work folder: <clip>/frames, <clip>/track.csv, model/)
# world.bin: 4-byte little-endian header length, a JSON header {x0, y0, nx, ny, cell, max_h},
# then nx*ny height bytes (0 = nothing, else h / max_h * 254 + 1), nx*ny*3 side RGB bytes of those
# things and nx*ny*4 road RGBA bytes,
# rows from y0 upwards. The same numbers as the Kotlin code (see the constants below).
import json, os, struct, sys, time
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import depth, rig

CELL, GROUND_TOL, UP_MIN, SOLID_HITS, SOLID_RATIO, MIN_H = 0.1, 0.12, 0.25, 12, 0.6, 0.3
TOP_Q, TOP_STEP, SURE_W, MAX_RANGE, MAX_BELOW, STRIDE, MAX_H = 0.85, 0.05, 1.0, 12.0, 0.3, 2, 5.0
KEY_M, KEY_DEG = 1.0, 10.0
EDGE_JUMP, DRIVE_MARGIN = 0.08, 0.15
BODY = (0.82, 1.83, 1.55)

def main(clip):
    tr = np.array([[float(v) for v in l.split(',')] for l in open(f'{clip}/track.csv').read().split('\n')[1:] if l])
    frames = sorted(os.listdir(f'{clip}/frames'))
    vw, vh = depth.VW, depth.VH
    ys, xs = np.mgrid[STRIDE // 2:vh:STRIDE, STRIDE // 2:vw:STRIDE]
    cells = {}
    def acc(key):
        if key not in cells:
            cells[key] = dict(g=np.zeros(4), u=np.zeros(4), n=0, top=0.0, driven=False)
        return cells[key]
    hx, hy = BODY[0] - DRIVE_MARGIN, BODY[1] - DRIVE_MARGIN
    for fi in range(len(tr)):  # WorldGrid.drove at every frame
        x, y, hd = tr[fi, 2], tr[fi, 3], np.radians(tr[fi, 4]); r = np.hypot(hx, hy)
        I, J = np.meshgrid(np.arange(np.floor((x - r) / CELL), np.floor((x + r) / CELL) + 1), np.arange(np.floor((y - r) / CELL), np.floor((y + r) / CELL) + 1))
        dx, dy = (I + 0.5) * CELL - x, (J + 0.5) * CELL - y
        inside = (np.abs(dx * np.cos(hd) - dy * np.sin(hd)) <= hx) & (np.abs(dx * np.sin(hd) + dy * np.cos(hd)) <= hy)
        for i, j in zip(I[inside].astype(int), J[inside].astype(int)): acc((i, j))['driven'] = True
    last = None; keys = 0; t0 = time.time(); fits = 0; runs = 0
    for fi in range(min(len(frames), len(tr))):
        x, y, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]
        if last is not None:
            dh = abs(hd - last[2]) % 360; dh = 360 - dh if dh > 180 else dh
            if np.hypot(x - last[0], y - last[1]) < KEY_M and dh < KEY_DEG: continue
        last = (x, y, hd); keys += 1
        frame = np.asarray(Image.open(f'{clip}/frames/{frames[fi]}').convert('RGB'), np.float32)
        h = np.radians(hd); ch, sh = np.cos(h), np.sin(h)
        pts = []
        for name, c in rig.CAMS.items():
            for dy in (-50, 0, 50):
                R, ax = depth.view_rays(c, dy, depth.PITCH[name])
                px, py_, th, ok = rig.project(c, np.array(c['pos']) + R * 10)
                ok &= ~rig.blocked(c['pos'], np.array(c['pos']) + R * 10)
                img = rig.sample(frame, px, py_)
                disp = depth.depth_of(np.where(ok[..., None], img, 128)); runs += 1
                cosax = R @ ax
                t = np.where(R[..., 2] < -0.05, c['pos'][2] / np.maximum(-R[..., 2], 1e-6), np.inf)
                G = np.array(c['pos']) + R * t[..., None]
                cand = ok & (t < 9) & (np.hypot(G[..., 0] - c['pos'][0], G[..., 1] - c['pos'][1]) > 1.2) & ~((np.abs(G[..., 0]) < 1.0) & (np.abs(G[..., 1]) < 2.0))
                cand[1::4, :] = False; cand[2::4, :] = False; cand[3::4, :] = False  # stride-4 road table as in the app
                cand[:, 1::4] = False; cand[:, 2::4] = False; cand[:, 3::4] = False
                if cand.sum() < 200: continue
                s, b, keep = depth.fit_road(1 / (t[cand] * cosax[cand]), disp[cand])
                if keep is None or s <= 0: continue
                fits += 1
                iz = (disp[ys, xs] - b) / s
                okp = ok[ys, xs] & (iz > 1 / 40.0)
                rng = (1 / np.maximum(iz, 1e-6)) / np.maximum(cosax[ys, xs], 1e-3)
                okp &= rng < MAX_RANGE
                izf = (disp - b) / s  # WorldBuilder.onEdge, on the full view
                Z = np.where(izf > 1 / 40.0, 1 / np.maximum(izf, 1e-6), 0)
                Zp = np.pad(Z, 1, mode='edge')
                yy, xx = ys + 1, xs + 1
                for dyy, dxx in ((0, -1), (0, 1), (-1, 0), (1, 0)):
                    zn = Zp[yy + dyy, xx + dxx]
                    okp &= (zn > 0) & (np.abs(zn - Z[ys, xs]) <= Z[ys, xs] * EDGE_JUMP)
                P = np.array(c['pos']) + R[ys, xs] * rng[..., None]
                on_car = (np.abs(P[..., 0]) < BODY[0] + 0.1) & (np.abs(P[..., 1]) < BODY[1] + 0.1) & (P[..., 2] < BODY[2] + 0.1)
                okp &= ~on_car & (P[..., 2] > -MAX_BELOW)
                pts.append(np.concatenate([P[okp], img[ys, xs][okp], rng[okp][:, None]], 1))
        if not pts: continue
        Q = np.concatenate(pts)
        wx = x + Q[:, 0] * ch + Q[:, 1] * sh; wy = y - Q[:, 0] * sh + Q[:, 1] * ch
        cx = np.floor(wx / CELL).astype(int); cy = np.floor(wy / CELL).astype(int)
        w = 1 / (0.5 + Q[:, 6]) ** 2
        for i in range(len(Q)):
            z = Q[i, 2]; a = acc((cx[i], cy[i]))
            if -GROUND_TOL < z < GROUND_TOL: a['g'] += (Q[i, 3] * w[i], Q[i, 4] * w[i], Q[i, 5] * w[i], w[i])
            elif z > UP_MIN:
                a['u'] += (Q[i, 3] * w[i], Q[i, 4] * w[i], Q[i, 5] * w[i], w[i])
                a['top'] = z if a['n'] == 0 else a['top'] + TOP_STEP * (TOP_Q - (1 if z < a['top'] else 0))
                a['n'] += 1
        print(f'{clip} {fi / 25:.1f} s: key {keys}, {len(Q)} points, {len(cells)} cells', flush=True)
    kx = np.array([k[0] for k in cells]); ky = np.array([k[1] for k in cells])
    x0, y0 = kx.min(), ky.min(); nx, ny = kx.max() - x0 + 1, ky.max() - y0 + 1
    H = np.zeros((ny, nx), np.uint8); S = np.zeros((ny, nx, 3), np.uint8); G = np.zeros((ny, nx, 4), np.uint8)
    for (i, j), a in cells.items():
        gw = a['g'][3]
        if gw > 0: G[j - y0, i - x0] = (*np.clip(np.round(a['g'][:3] / gw), 0, 255), round(min(1, gw / SURE_W) * 254 + 1))
        if a['driven']: continue
        if a['n'] >= SOLID_HITS and a['u'][3] > SOLID_RATIO * gw:
            H[j - y0, i - x0] = int(min(1, max(a['top'], MIN_H) / MAX_H) * 254 + 1)
            S[j - y0, i - x0] = np.clip(np.round(a['u'][:3] / a['u'][3]), 0, 255)
    head = json.dumps(dict(x0=float(x0 * CELL), y0=float(y0 * CELL), nx=int(nx), ny=int(ny), cell=CELL, max_h=MAX_H)).encode()
    with open(f'{clip}/world.bin', 'wb') as f:
        f.write(struct.pack('<I', len(head))); f.write(head); f.write(H.tobytes()); f.write(S.tobytes()); f.write(G.tobytes())
    print(f'{clip}: {keys} key moments, road fit in {fits} of {runs} views, {int((H > 0).sum())} cells hold things, {time.time() - t0:.0f} s')

if __name__ == '__main__':
    main(sys.argv[1])
