# How true are the splats' stored colours? For frames across the clip and each camera: the splats
# the camera sees clearly (nearest in a z-buffer, as RealityThread.occlusion) and in detail, their
# stored colour against the camera's raw pixel. Usage: colour_eval.py <clip> <splats.bin> [step]
import sys, os, numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rig
clip, path = sys.argv[1], sys.argv[2]; step = int(sys.argv[3]) if len(sys.argv) > 3 else 25
r = np.fromfile(path, dtype=[('p', '<f4', 4), ('n', 'i1', 4), ('c', 'u1', 4)])
P = r['p'][:, :3].astype(float); R = r['p'][:, 3].astype(float); N = r['n'][:, :3] / 127.0; COL = r['c'][:, :3].astype(float)
tr = np.array([[float(v) for v in l.split(',')] for l in open(f'{clip}/track.csv').read().split('\n')[1:] if l])
frames = sorted(os.listdir(f'{clip}/frames'))
errs = []; per = []
for fi in range(0, min(len(frames), len(tr)), step):
    px, py, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]; h = np.radians(hd); cz, sw = np.cos(h), np.sin(h)
    dx = P[:, 0] - px; dy = P[:, 1] - py
    C = np.column_stack([dx * cz - dy * sw, dx * sw + dy * cz, P[:, 2]])
    Nc = np.column_stack([N[:, 0] * cz - N[:, 1] * sw, N[:, 0] * sw + N[:, 1] * cz, N[:, 2]])
    near = np.hypot(C[:, 0], C[:, 1]) < 14
    img = np.asarray(Image.open(f'{clip}/frames/{frames[fi]}').convert('RGB'), np.float32)
    for name, c in rig.CAMS.items():
        idx = np.where(near)[0]
        if not len(idx): continue
        x, y, th, ok = rig.project(c, C[idx])
        ok &= ~rig.blocked(c['pos'], C[idx])
        idx, x, y = idx[ok], x[ok], y[ok]
        v = C[idx] - np.array(c['pos']); L = np.linalg.norm(v, axis=1)
        # z-buffer at half the frame, points 1.5 splats wide, written 2 radii behind (as the app)
        zb = np.full((360, 640), np.inf)
        rad = np.maximum(1, np.round(1.5 * R[idx] / L * c['f'] * 0.5)).astype(int)
        d = L + 2 * R[idx]
        hx, hy = (x * 0.5).astype(int), (y * 0.5).astype(int)
        order = np.argsort(-d)
        for k in order:
            rr = rad[k]; zb[max(hy[k] - rr, 0):hy[k] + rr + 1, max(hx[k] - rr, 0):hx[k] + rr + 1] = np.minimum(zb[max(hy[k] - rr, 0):hy[k] + rr + 1, max(hx[k] - rr, 0):hx[k] + rr + 1], d[k])
        m = 0.15 + 0.04 * L
        clear = L - zb[np.clip(hy, 0, 359), np.clip(hx, 0, 639)] < m
        f = np.abs((Nc[idx] * v).sum(1)) / L
        q = c['f'] / L * np.sqrt(np.maximum(f, 0.03)) / 60
        sel = clear & (q > 0.3)
        if not sel.any(): continue
        pix = rig.sample(img, x[sel], y[sel])
        e = np.abs(COL[idx[sel]] - pix).mean(1)
        errs.append(e)
errs = np.concatenate(errs)
print(f'{os.path.basename(path)}: {len(errs)} clear detailed looks, colour error median {np.median(errs):.1f}, mean {errs.mean():.1f}, under 20: {(errs < 20).mean():.2f}, under 40: {(errs < 40).mean():.2f}')

# The floor: a splat's camera pixel now against its camera pixel a step later (both clear, detailed).
if os.environ.get('FLOOR'):
    def looks(fi):
        px, py, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]; h = np.radians(hd); cz, sw = np.cos(h), np.sin(h)
        dx = P[:, 0] - px; dy = P[:, 1] - py
        C = np.column_stack([dx * cz - dy * sw, dx * sw + dy * cz, P[:, 2]])
        Nc = np.column_stack([N[:, 0] * cz - N[:, 1] * sw, N[:, 0] * sw + N[:, 1] * cz, N[:, 2]])
        img = np.asarray(Image.open(f'{clip}/frames/{frames[fi]}').convert('RGB'), np.float32)
        out = {}
        for name, c in rig.CAMS.items():
            idx = np.where(np.hypot(C[:, 0], C[:, 1]) < 14)[0]
            x, y, th, ok = rig.project(c, C[idx]); ok &= ~rig.blocked(c['pos'], C[idx]); idx, x, y = idx[ok], x[ok], y[ok]
            v = C[idx] - np.array(c['pos']); L = np.linalg.norm(v, axis=1)
            zb = np.full((360, 640), np.inf); rad = np.maximum(1, np.round(1.5 * R[idx] / L * c['f'] * 0.5)).astype(int); d = L + 2 * R[idx]
            hx, hy = (x * 0.5).astype(int), (y * 0.5).astype(int)
            for k in np.argsort(-d):
                rr = rad[k]; s_ = (slice(max(hy[k] - rr, 0), hy[k] + rr + 1), slice(max(hx[k] - rr, 0), hx[k] + rr + 1)); zb[s_] = np.minimum(zb[s_], d[k])
            clear = L - zb[np.clip(hy, 0, 359), np.clip(hx, 0, 639)] < 0.15 + 0.04 * L
            q = c['f'] / L * np.sqrt(np.maximum(np.abs((Nc[idx] * v).sum(1)) / L, 0.03)) / 60
            sel = clear & (q > 0.3)
            pix = rig.sample(img, x[sel], y[sel])
            for k, p in zip(idx[sel], pix): out[k] = p
        return out
    fe = []
    for fi in range(0, min(len(frames), len(tr)) - step, step):
        a = looks(fi); b = looks(fi + step)
        ks = [k for k in a if k in b]
        if ks: fe.append(np.abs(np.array([a[k] for k in ks]) - np.array([b[k] for k in ks])).mean(1))
    fe = np.concatenate(fe)
    print(f'floor (camera now vs a step later): {len(fe)} pairs, median {np.median(fe):.1f}, under 20: {(fe < 20).mean():.2f}, under 40: {(fe < 40).mean():.2f}')
