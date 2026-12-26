# Python twin of the app's world builder (D93, V3.3: WorldBuilder, WorldGrid, KeyPicker, RoadScale),
# for the shader harness: builds a clip's measured world and writes <clip>/world.bin.
#   python kworld.py <clip>          (run from the work folder: <clip>/frames, <clip>/track.csv, model/)
# world.bin: 4-byte little-endian header length, a JSON header {x0, y0, nx, ny, cell, max_h},
# then nx*ny height bytes (0 = nothing, else h / max_h * 254 + 1), nx*ny*3 side RGB bytes of those
# things and nx*ny*4 road RGBA bytes,
# rows from y0 upwards. The same numbers as the Kotlin code (see the constants below).
# Also <clip>/splats.bin (D95, D97: SplatBuilder + SplatCloud): every depth sample fused into one
# surface (truncated signed distance, free space carved), given out as splats, 24 bytes each in
# SplatCloud.pack's layout (little-endian f32 x, y, z, radius; i8 facing x, y, z, 0; u8 R, G, B, sure).
import json, os, struct, sys, time
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import depth, rig

CELL, GROUND_TOL, UP_MIN, SOLID_HITS, SOLID_RATIO, MIN_H = 0.1, 0.12, 0.25, 12, 0.6, 0.3
TOP_Q, TOP_STEP, SURE_W, MAX_RANGE, MAX_BELOW, STRIDE, MAX_H = 0.85, 0.05, 1.0, 12.0, 0.3, int(os.environ.get('KSTRIDE', '1')), 5.0
KEY_M, KEY_DEG = float(os.environ.get('KKEY', '1.0')), 10.0
S_RANGE, S_GROUND, S_EDGE, S_MAX_Z, S_SKY_UP, S_SKY_LUMA = 8.0, 0.15, 0.08, 3.5, 0.2, 170  # SplatBuilder
# SplatCloud's fusion; KVOXEL, KSEEN, KWMIN to try others.
F_VOXEL = float(os.environ.get('KVOXEL', '0.08')); S_SEEN = int(os.environ.get('KSEEN', '2')); F_WMIN = float(os.environ.get('KWMIN', '2'))
F_TRS, F_TRMIN, F_CARVE, F_NEAR, F_BLOCK, F_SURE = 0.05, 0.15, 2.0, 0.3, 4, 128
# Trying splat settings: SPLATS_ONLY=1 skips the grid (fast with the depth cache), ONLY_KEYS=3,4 keeps those key moments.
CAMSET = set(os.environ.get('KCAMS', 'front,rear,left,right').split(','))  # KCAMS=left,right: side cameras only
YAWS = tuple(int(v) for v in os.environ.get('KYAWS', '-50,0,50').split(','))  # KYAWS=0: the 4 straight views only
SPLATS_ONLY = bool(os.environ.get('SPLATS_ONLY')); ONLY_KEYS = {int(k) for k in os.environ.get('ONLY_KEYS', '').split(',') if k}
EDGE_JUMP, DRIVE_MARGIN = 0.08, 0.15
DUMP = [] if os.environ.get('KDUMP') else None
LENS = os.environ.get('KLENS', '1') != '0'
T_MIN, T_MAX, OUT = float(os.environ.get('KTMIN', '-1')), float(os.environ.get('KTMAX', '1e9')), os.environ.get('KOUT', '')
MASK_ERODE = int(os.environ.get('KERODE', '4'))
NEAR0, NEAR1, NEAR_MIN = float(os.environ.get('KNEAR0', '0.5')), float(os.environ.get('KNEAR1', '3.0')), 0.02
NEAR_RANGE = float(os.environ.get('KNEARR', '4.0'))
BODY = (0.82, 1.83, 1.55)

def main(clip):
    tr = np.array([[float(v) for v in l.split(',')] for l in open(f'{clip}/track.csv').read().split('\n')[1:] if l])
    frames = sorted(os.listdir(f'{clip}/frames'))
    vw, vh = depth.VW, depth.VH
    ys, xs = np.mgrid[STRIDE // 2:vh:STRIDE, STRIDE // 2:vw:STRIDE]
    cells = {}
    def acc(key):
        if key not in cells:
            cells[key] = dict(g=np.zeros(4), ge=0.0, u=np.zeros(4), n=0, top=0.0, driven=False)
        return cells[key]
    hx, hy = BODY[0] - DRIVE_MARGIN, BODY[1] - DRIVE_MARGIN
    for fi in range(len(tr)):  # WorldGrid.drove at every frame
        x, y, hd = tr[fi, 2], tr[fi, 3], np.radians(tr[fi, 4]); r = np.hypot(hx, hy)
        I, J = np.meshgrid(np.arange(np.floor((x - r) / CELL), np.floor((x + r) / CELL) + 1), np.arange(np.floor((y - r) / CELL), np.floor((y + r) / CELL) + 1))
        dx, dy = (I + 0.5) * CELL - x, (J + 0.5) * CELL - y
        inside = (np.abs(dx * np.cos(hd) - dy * np.sin(hd)) <= hx) & (np.abs(dx * np.sin(hd) + dy * np.cos(hd)) <= hy)
        for i, j in zip(I[inside].astype(int), J[inside].astype(int)): acc((i, j))['driven'] = True
    last = None; keys = 0; t0 = time.time(); fits = 0; runs = 0
    splats = []  # per view: x, y, z, nx, ny, nz, radius, r, g, b, w (track frame)
    for fi in range(min(len(frames), len(tr))):
        x, y, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]
        if last is not None:
            dh = abs(hd - last[2]) % 360; dh = 360 - dh if dh > 180 else dh
            if np.hypot(x - last[0], y - last[1]) < KEY_M and dh < KEY_DEG: continue
        last = (x, y, hd); keys += 1
        if ONLY_KEYS and keys not in ONLY_KEYS: continue
        if not (T_MIN <= fi / 25 <= T_MAX): continue  # KTMIN/KTMAX: only what the app had built by then (first play)
        frame = np.asarray(Image.open(f'{clip}/frames/{frames[fi]}').convert('RGB'), np.float32)
        h = np.radians(hd); ch, sh = np.cos(h), np.sin(h)
        pts = []
        for name, c in rig.CAMS.items():
            if name not in CAMSET: continue
            for dy in YAWS:
                R, ax = depth.view_rays(c, dy, depth.PITCH[name])
                px, py_, th, ok = rig.project(c, np.array(c['pos']) + R * 10)
                ok &= ~rig.blocked(c['pos'], np.array(c['pos']) + R * 10)
                img = rig.sample(frame, px, py_)
                cache = f'{clip}/depthcache{depth.VW}{"" if depth.KIND == "dav2s" else depth.KIND}/{fi:04d}_{name}_{dy}.npy'  # the model's output, kept to try settings quickly
                if os.path.exists(cache): disp = np.load(cache)
                else:
                    disp = depth.depth_of(np.where(ok[..., None], img, 128)); os.makedirs(os.path.dirname(cache), exist_ok=True); np.save(cache, disp)
                runs += 1
                if LENS: img = np.minimum(img * np.minimum(np.exp(0.054 * th**2 + 0.0375 * th**4), 1.5)[..., None], 255)  # QuadRig.lensGain (D122); the depth model sees the picture as recorded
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
                # WorldBuilder.clearOfMask (D117): pixels near the picture's edge or our car's mask are mixed with
                # our car's dark body and the lens rim; they would stamp a dark arc on the road at each key moment.
                E = MASK_ERODE; okp_ = np.pad(ok, E, constant_values=False); oke = ok.copy(); hh_, ww_ = ok.shape  # outside the view is unseen
                for e in range(1, E + 1):
                    oke &= okp_[E - e:E - e + hh_, E:E + ww_] & okp_[E + e:E + e + hh_, E:E + ww_] & okp_[E:E + hh_, E - e:E - e + ww_] & okp_[E:E + hh_, E + e:E + e + ww_]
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
                pts.append(np.concatenate([P[okp], img[ys, xs][okp], rng[okp][:, None], oke[ys, xs][okp][:, None]], 1))
                if DUMP is not None: DUMP.append(np.concatenate([P[okp], img[ys, xs][okp], rng[okp][:, None], np.full((int(okp.sum()), 1), list(rig.CAMS).index(name)), np.tile([x, y, hd, keys, dy], (int(okp.sum()), 1))], 1))
                # SplatBuilder.addView: neighbours on the sample grid, depth edges left out, only what stands.
                v = ok[ys, xs] & (iz > 1 / 40.0) & (rng < S_RANGE) & ~on_car & (P[..., 2] > -MAX_BELOW)
                C = (slice(1, -1), slice(1, -1)); L_, R_, U_, D_ = (slice(1, -1), slice(None, -2)), (slice(1, -1), slice(2, None)), (slice(None, -2), slice(1, -1)), (slice(2, None), slice(1, -1))
                rc = rng[C]; lim = rc * S_EDGE
                m = v[C] & v[L_] & v[R_] & v[U_] & v[D_] & (P[C][..., 2] >= S_GROUND) & (P[C][..., 2] <= S_MAX_Z)
                # SplatBuilder: sky seen through leaves (looking up, bright) gets the leaves' depth: left out.
                cc = img[ys, xs][C]; luma = cc @ np.array([0.299, 0.587, 0.114])
                m &= ~((R[ys, xs][C][..., 2] > S_SKY_UP) & (luma > S_SKY_LUMA))
                for nb in (L_, R_, U_, D_): m &= np.abs(rng[nb] - rc) <= lim
                if m.any():
                    # SplatBuilder.addView → SplatCloud.addRay: the camera and the ray in the track frame.
                    ray = R[ys, xs][C][m]; rr = rc[m]; col = img[ys, xs][C][m]
                    cp = c['pos']
                    splats.append(np.column_stack([
                        np.full(len(rr), x + cp[0] * ch + cp[1] * sh), np.full(len(rr), y - cp[0] * sh + cp[1] * ch), np.full(len(rr), cp[2]),
                        ray[:, 0] * ch + ray[:, 1] * sh, -ray[:, 0] * sh + ray[:, 1] * ch, ray[:, 2],
                        rr, col, np.full(len(rr), keys)]))
        if not pts: continue
        Q = np.concatenate(pts)
        if SPLATS_ONLY: continue
        wx = x + Q[:, 0] * ch + Q[:, 1] * sh; wy = y - Q[:, 0] * sh + Q[:, 1] * ch
        cx = np.floor(wx / CELL).astype(int); cy = np.floor(wy / CELL).astype(int)
        w = 1 / (0.5 + Q[:, 6]) ** 2
        # WorldBuilder.shadeShare and WorldGrid.addPoint (D117), for the road only: the road nearer our car is
        # darker (its shade, the lens's fall-off), so every view within NEAR_RANGE counts alike and the ground
        # next to the body hardly at all. With the nearest view winning, each key moment stamped that
        # darker band on the road: chevrons a key apart.
        bd = np.hypot(np.maximum(np.abs(Q[:, 0]) - BODY[0], 0), np.maximum(np.abs(Q[:, 1]) - BODY[1], 0))
        u = np.clip((bd - NEAR0) / (NEAR1 - NEAR0), 0, 1)
        wg = np.maximum(u * u * (3 - 2 * u), NEAR_MIN) / (0.5 + np.maximum(Q[:, 6], NEAR_RANGE)) ** 2 * np.maximum(Q[:, 7], NEAR_MIN)
        # Only the road's colour: how sure the road is, and whether a thing stands there, keep the plain weight w.
        for i in range(len(Q)):
            z = Q[i, 2]; a = acc((cx[i], cy[i]))
            if -GROUND_TOL < z < GROUND_TOL: a['g'] += (Q[i, 3] * wg[i], Q[i, 4] * wg[i], Q[i, 5] * wg[i], wg[i]); a['ge'] += w[i]
            elif z > UP_MIN:
                a['u'] += (Q[i, 3] * w[i], Q[i, 4] * w[i], Q[i, 5] * w[i], w[i])
                a['top'] = z if a['n'] == 0 else a['top'] + TOP_STEP * (TOP_Q - (1 if z < a['top'] else 0))
                a['n'] += 1
        print(f'{clip} {fi / 25:.1f} s: key {keys}, {len(Q)} points, {len(cells)} cells', flush=True)
    if DUMP is not None: np.save(os.environ['KDUMP'], np.concatenate(DUMP).astype(np.float32))
    if SPLATS_ONLY:
        write_splats(clip, np.concatenate(splats) if splats else np.zeros((0, 11)), {k for k, a in cells.items() if a['driven']}); return
    kx = np.array([k[0] for k in cells]); ky = np.array([k[1] for k in cells])
    x0, y0 = kx.min(), ky.min(); nx, ny = kx.max() - x0 + 1, ky.max() - y0 + 1
    H = np.zeros((ny, nx), np.uint8); S = np.zeros((ny, nx, 3), np.uint8); G = np.zeros((ny, nx, 4), np.uint8)
    for (i, j), a in cells.items():
        gw = a['ge']; gc = a['g'][3]
        if gw > 0: G[j - y0, i - x0] = (*(np.clip(np.round(a['g'][:3] / gc), 0, 255) if gc > 0 else (0, 0, 0)), round(min(1, gw / SURE_W) * 254 + 1))
        if a['driven']: continue
        if a['n'] >= SOLID_HITS and a['u'][3] > SOLID_RATIO * gw:
            H[j - y0, i - x0] = int(min(1, max(a['top'], MIN_H) / MAX_H) * 254 + 1)
            S[j - y0, i - x0] = np.clip(np.round(a['u'][:3] / a['u'][3]), 0, 255)
    head = json.dumps(dict(x0=float(x0 * CELL), y0=float(y0 * CELL), nx=int(nx), ny=int(ny), cell=CELL, max_h=MAX_H)).encode()
    with open(f'{clip}/world{OUT}.bin', 'wb') as f:
        f.write(struct.pack('<I', len(head))); f.write(head); f.write(H.tobytes()); f.write(S.tobytes()); f.write(G.tobytes())
    print(f'{clip}: {keys} key moments, road fit in {fits} of {runs} views, {int((H > 0).sum())} cells hold things, {time.time() - t0:.0f} s')
    write_splats(clip, np.concatenate(splats) if splats else np.zeros((0, 11)), {k for k, a in cells.items() if a['driven']})


def write_splats(clip, S, driven):
    """SplatCloud: addRay's votes moment by moment (blocks made by surface votes only, empty votes
    only into blocks that exist, nothing above the road where we drove), then pack's surface."""
    VX = F_VOXEL
    if not len(S):
        np.zeros(0, dtype=[('p', '<f4', 4), ('n', 'i1', 4), ('c', 'u1', 4)]).tofile(f'{clip}/splats{OUT}.bin'); return
    lo = np.array([S[:, 0].min() - 10, S[:, 1].min() - 10, -0.4]); hi = np.array([S[:, 0].max() + 10, S[:, 1].max() + 10, 3.6])
    lo = np.floor(lo / (VX * F_BLOCK)) * VX * F_BLOCK
    dims = (np.ceil((hi - lo) / (VX * F_BLOCK)) * F_BLOCK).astype(int); N = int(np.prod(dims))
    bd = dims // F_BLOCK
    W = np.zeros(N, np.float32); SD = np.zeros(N, np.float32); CL = np.zeros((N, 3), np.float32); CW = np.zeros(N, np.float32)
    seen = np.zeros(N, np.int16); last = np.full(N, -1, np.int32); alloc = np.zeros(int(np.prod(bd)), bool)
    # Driven cells (SplatCloud.drove) on a 2D grid over the same bounds.
    dlo = np.floor(lo[:2] / CELL).astype(int); dn = np.ceil((hi[:2] - lo[:2]) / CELL).astype(int) + 2
    D = np.zeros(dn, bool)
    for (i, j) in driven:
        a, b = i - dlo[0], j - dlo[1]
        if 0 <= a < dn[0] and 0 <= b < dn[1]: D[a, b] = True
    offs = [(k - 2) * VX * 0.5 for k in range(5)] + [o * VX for o in range(3, 10 ** 6, 2) if o * VX <= F_CARVE]
    for mo in np.unique(S[:, 10]):
        V = S[S[:, 10] == mo]
        cam, ray, r, col = V[:, 0:3], V[:, 3:6], V[:, 6], V[:, 7:10]
        tr = np.maximum(F_TRS * r, F_TRMIN); w0 = 6.25 / (0.5 + r) ** 2
        for band in (True, False):
            for o in offs:
                if (abs(o) <= VX * 1.01) != band: continue
                keep = o < r - F_NEAR
                if not keep.any(): continue
                p = cam[keep] + ray[keep] * (r[keep] - o)[:, None]
                q = np.floor((p - lo) / VX).astype(np.int64)
                ok = np.all((q >= 0) & (q < dims), 1)
                dq = np.floor(p[:, :2] / CELL).astype(int) - dlo
                okd = np.all((dq >= 0) & (dq < dn), 1)
                hit = np.zeros(len(p), bool); hit[okd] = D[dq[okd, 0], dq[okd, 1]]
                ok &= ~((p[:, 2] > UP_MIN) & hit)
                q = q[ok]; kk = np.where(keep)[0][ok]
                bi = ((q[:, 0] // F_BLOCK) * bd[1] + q[:, 1] // F_BLOCK) * bd[2] + q[:, 2] // F_BLOCK
                if band: alloc[bi] = True
                else:
                    inb = alloc[bi]; q, kk = q[inb], kk[inb]
                idx = (q[:, 0] * dims[1] + q[:, 1]) * dims[2] + q[:, 2]
                ww = w0[kk] * (1.0 if band else 0.5)
                np.add.at(W, idx, ww); np.add.at(SD, idx, ww * np.clip(o / tr[kk], -1, 1))
                if abs(o) <= VX * 0.51:
                    wc = w0[kk] ** 3  # SplatCloud: the nearest views' colour counts far more
                    np.add.at(CW, idx, wc); np.add.at(CL, idx, col[kk] * wc[:, None])
                if band:
                    u = np.unique(idx); new = last[u] != mo; seen[u[new]] += 1; last[u[new]] = mo
    if os.environ.get('KPEAK'):  # blocks within SplatCloud's 10 m working set, at its fullest
        B = np.argwhere(alloc.reshape(bd))[:, :2] * VX * F_BLOCK + lo[:2] + VX * F_BLOCK / 2
        cams = np.unique(np.round(S[:, :2], 1), axis=0)[::5]
        print('peak blocks within 10 m:', max(int((np.hypot(B[:, 0] - cx, B[:, 1] - cy) < 10).sum()) for cx, cy in cams))
    T = np.where(W > 0, SD / np.maximum(W, 1e-9), np.nan).reshape(dims); Wg = W.reshape(dims)
    # SplatCloud.emit: a cell seen enough where the mean distance changes sign to its +x/+y/+z
    # neighbour; the point between them, averaged; the facing from central differences.
    acc = np.zeros(dims.tolist() + [3]); cnt = np.zeros(dims, np.int32)
    for ax in range(3):
        a = [slice(None)] * 3; b = [slice(None)] * 3; a[ax] = slice(0, -1); b[ax] = slice(1, None)
        ta, tb, wa, wb = T[tuple(a)], T[tuple(b)], Wg[tuple(a)], Wg[tuple(b)]
        with np.errstate(invalid='ignore'):
            m = (wa >= F_WMIN) & (wb >= F_WMIN) & ((ta < 0) != (tb < 0)) & (np.abs(ta - tb) < 1.5)
        f = np.where(m, ta / np.where(m, ta - tb, 1), 0)
        acc[tuple(a) + (ax,)] += f; cnt[tuple(a)] += m
    Tz = np.nan_to_num(T, nan=0.0); has = ~np.isnan(T)
    g = np.zeros(dims.tolist() + [3])
    for ax in range(3):
        fwd = np.roll(Tz, -1, ax); bwd = np.roll(Tz, 1, ax); hf = np.roll(has, -1, ax); hb = np.roll(has, 1, ax)
        g[..., ax] = np.where(hf & hb, (fwd - bwd) * 0.5, np.where(hf, fwd - Tz, np.where(hb, Tz - bwd, 0)))
    sel = (cnt > 0) & (Wg >= F_WMIN)
    I = np.argwhere(sel); flat = (I[:, 0] * dims[1] + I[:, 1]) * dims[2] + I[:, 2]
    surf = len(I); conf = seen[flat] >= S_SEEN
    I, flat = I[conf], flat[conf]
    P = (I + 0.5 + acc[sel][conf] / cnt[sel][conf][:, None]) * VX + lo
    dq = np.floor(P[:, :2] / CELL).astype(int) - dlo; okd = np.all((dq >= 0) & (dq < dn), 1)
    hit = np.zeros(len(P), bool); hit[okd] = D[dq[okd, 0], dq[okd, 1]]
    k = (P[:, 2] >= S_GROUND) & (P[:, 2] <= S_MAX_Z) & ~((P[:, 2] > UP_MIN) & hit) & (CW[flat] > 0)
    P, flat, I = P[k], flat[k], I[k]
    gg = g[I[:, 0], I[:, 1], I[:, 2]]; gl = np.linalg.norm(gg, axis=1, keepdims=True)
    gg = np.where(gl > 1e-6, gg / np.maximum(gl, 1e-6), [0, 0, 1])
    rec = np.zeros(len(P), dtype=[('p', '<f4', 4), ('n', 'i1', 4), ('c', 'u1', 4)])
    rec['p'][:, :3] = P; rec['p'][:, 3] = VX
    rec['n'][:, :3] = np.round(np.clip(gg, -1, 1) * 127)
    rec['c'][:, :3] = np.clip(np.round(CL[flat] / CW[flat][:, None]), 0, 255)
    rec['c'][:, 3] = np.clip(np.round(W[flat] / F_WMIN * F_SURE), F_SURE, 255)
    rec.tofile(f'{clip}/splats{OUT}.bin')
    print(f'{clip}: {len(S)} depth samples fused, {int(alloc.sum())} blocks, {surf} surface cells, '
          f'{surf - int(conf.sum())} seen by one moment only, {len(P)} splats')

if __name__ == '__main__':
    main(sys.argv[1])
