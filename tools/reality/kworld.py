# Python twin of the app's world builder (D93, V3.3: WorldBuilder, WorldGrid, KeyPicker, RoadScale),
# for the shader harness: builds a clip's measured world and writes <clip>/world.bin.
#   python kworld.py <clip>          (run from the work folder: <clip>/frames, <clip>/track.csv, model/)
# world.bin: 4-byte little-endian header length, a JSON header {x0, y0, nx, ny, cell, max_h},
# then nx*ny height bytes (0 = nothing, else h / max_h * 254 + 1), nx*ny*3 side RGB bytes of those
# things and nx*ny*4 road RGBA bytes,
# rows from y0 upwards. The same numbers as the Kotlin code (see the constants below).
# Also <clip>/splats.bin (D95, SplatBuilder + SplatCloud): what stands, as discs, 24 bytes each in
# SplatCloud.pack's layout (little-endian f32 x, y, z, radius; i8 facing x, y, z, 0; u8 R, G, B, sure).
import json, os, struct, sys, time
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import depth, rig

CELL, GROUND_TOL, UP_MIN, SOLID_HITS, SOLID_RATIO, MIN_H = 0.1, 0.12, 0.25, 12, 0.6, 0.3
TOP_Q, TOP_STEP, SURE_W, MAX_RANGE, MAX_BELOW, STRIDE, MAX_H = 0.85, 0.05, 1.0, 12.0, 0.3, 2, 5.0
KEY_M, KEY_DEG = 1.0, 10.0
S_RANGE, S_GROUND, S_EDGE, S_FILL, S_STRETCH, S_MAX_R, S_VOXEL, S_LEVELS = [float(v) for v in os.environ.get('KSPLAT', '8,0.15,0.08,1.6,3,0.35,0.04,4').split(',')]
S_LEVELS = int(S_LEVELS); S_MAX_Z = 3.5; S_SEEN = int(os.environ.get('KSEEN', '2')); S_SKY_UP, S_SKY_LUMA = 0.2, 170
S_NOISE = float(os.environ.get('KNOISE', '0.03'))  # SplatBuilder.DEPTH_NOISE: a disc is at least this share of its distance
# Trying splat settings: SPLATS_ONLY=1 skips the grid (fast with the depth cache), ONLY_KEYS=3,4 keeps those key moments.
SPLATS_ONLY = bool(os.environ.get('SPLATS_ONLY')); ONLY_KEYS = {int(k) for k in os.environ.get('ONLY_KEYS', '').split(',') if k}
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
    splats = []  # per view: x, y, z, nx, ny, nz, radius, r, g, b, w (track frame)
    foot = STRIDE / (vw / 2 / np.tan(np.radians(depth.HFOV / 2)))
    for fi in range(min(len(frames), len(tr))):
        x, y, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]
        if last is not None:
            dh = abs(hd - last[2]) % 360; dh = 360 - dh if dh > 180 else dh
            if np.hypot(x - last[0], y - last[1]) < KEY_M and dh < KEY_DEG: continue
        last = (x, y, hd); keys += 1
        if ONLY_KEYS and keys not in ONLY_KEYS: continue
        frame = np.asarray(Image.open(f'{clip}/frames/{frames[fi]}').convert('RGB'), np.float32)
        h = np.radians(hd); ch, sh = np.cos(h), np.sin(h)
        pts = []
        for name, c in rig.CAMS.items():
            for dy in (-50, 0, 50):
                R, ax = depth.view_rays(c, dy, depth.PITCH[name])
                px, py_, th, ok = rig.project(c, np.array(c['pos']) + R * 10)
                ok &= ~rig.blocked(c['pos'], np.array(c['pos']) + R * 10)
                img = rig.sample(frame, px, py_)
                cache = f'{clip}/depthcache/{fi:04d}_{name}_{dy}.npy'  # the model's output, kept to try settings quickly
                if os.path.exists(cache): disp = np.load(cache)
                else:
                    disp = depth.depth_of(np.where(ok[..., None], img, 128)); os.makedirs(os.path.dirname(cache), exist_ok=True); np.save(cache, disp)
                runs += 1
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
                    nrm = np.cross(P[R_] - P[L_], P[D_] - P[U_])[m]
                    ln = np.linalg.norm(nrm, axis=1); good = ln > 1e-9
                    nrm = nrm[good] / ln[good, None]
                    ray = R[ys, xs][C][m][good]
                    cv = (nrm * ray).sum(1); flip = cv > 0; nrm[flip] *= -1; cv = np.where(flip, -cv, cv)
                    rr = rc[m][good]
                    rad = np.minimum(np.maximum(rr * foot * 0.5 * S_FILL / np.maximum(np.abs(cv), 1 / S_STRETCH), rr * S_NOISE), S_MAX_R)
                    Pc = P[C][m][good]; col = img[ys, xs][C][m][good]
                    splats.append(np.column_stack([
                        x + Pc[:, 0] * ch + Pc[:, 1] * sh, y - Pc[:, 0] * sh + Pc[:, 1] * ch, Pc[:, 2],
                        nrm[:, 0] * ch + nrm[:, 1] * sh, -nrm[:, 0] * sh + nrm[:, 1] * ch, nrm[:, 2],
                        rad, col, 1 / (0.5 + rr) ** 2, np.full(len(rr), keys)]))
        if not pts: continue
        Q = np.concatenate(pts)
        if SPLATS_ONLY: continue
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
    if SPLATS_ONLY:
        write_splats(clip, np.concatenate(splats) if splats else np.zeros((0, 12)), {k for k, a in cells.items() if a['driven']}); return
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
    write_splats(clip, np.concatenate(splats) if splats else np.zeros((0, 12)), {k for k, a in cells.items() if a['driven']})


def write_splats(clip, S, driven):
    """SplatCloud.add's voxel merge (weighted means) and drove's drop, then pack's layout."""
    if len(S):
        level = np.zeros(len(S), int); size = np.full(len(S), S_VOXEL)
        for _ in range(S_LEVELS - 1):
            up = size < S[:, 6] * 1.5; level += up; size = np.where(up, size * 2, size)
        S = S.copy(); S[:, 6] = np.maximum(S[:, 6], size * 0.75)  # SplatCloud.VOXEL_COVER
        key = np.column_stack([np.floor(S[:, 0] / size), np.floor(S[:, 1] / size), np.floor(S[:, 2] / size), level]).astype(np.int64)
        # SplatCloud.add: where a finer level already holds the spot, a coarser disc adds nothing.
        # (The app goes in the order seen; here the finer observations are all taken first.)
        fine = set()
        keep = np.ones(len(S), bool)
        for lv in range(S_LEVELS):
            at = level == lv
            if lv > 0 and fine:
                for l2 in range(lv):
                    s2 = S_VOXEL * 2 ** l2
                    k2 = np.column_stack([np.floor(S[at, 0] / s2), np.floor(S[at, 1] / s2), np.floor(S[at, 2] / s2)]).astype(np.int64)
                    hit = np.array([(l2, *t) in fine for t in map(tuple, k2)], bool)
                    idx = np.where(at)[0]; keep[idx[hit]] = False
            fine |= {(lv, *t) for t in map(tuple, key[at & keep][:, :3])}
        S, key = S[keep], key[keep]
        _, inv = np.unique(key, axis=0, return_inverse=True); inv = inv.ravel()
        n = inv.max() + 1; w = S[:, 10]
        sw = np.bincount(inv, w, n)
        mean = lambda col: np.bincount(inv, S[:, col] * w, n) / sw
        M = np.column_stack([mean(c) for c in range(10)] + [sw])
        # SplatCloud: how many moments saw each splat; one alone is not believed (SEEN_MIN, KSEEN).
        pair = np.unique(np.column_stack([inv, S[:, 11]]).astype(np.int64), axis=0)
        seen = np.bincount(pair[:, 0], minlength=n)
        print(f'{clip}: seen by 1/2/3/4+ moments: {[(seen == k).sum() for k in (1, 2, 3)] + [(seen >= 4).sum()]}')
        M = M[seen >= S_SEEN]; sv = seen[seen >= S_SEEN]
        nl = np.linalg.norm(M[:, 3:6], axis=1, keepdims=True); M[:, 3:6] /= np.maximum(nl, 1e-6)
        cx = np.floor(M[:, 0] / CELL).astype(int); cy = np.floor(M[:, 1] / CELL).astype(int)
        gone = np.array([M[i, 2] > UP_MIN and (cx[i], cy[i]) in driven for i in range(len(M))], bool)
        M = M[~gone]; sv = sv[~gone]
    else:
        M = np.zeros((0, 11)); gone = np.zeros(0, bool); sv = np.zeros(0, int)
    rec = np.zeros(len(M), dtype=[('p', '<f4', 4), ('n', 'i1', 4), ('c', 'u1', 4)])
    rec['p'] = M[:, [0, 1, 2, 6]]
    rec['n'][:, :3] = np.round(np.clip(M[:, 3:6], -1, 1) * 127)
    rec['c'][:, :3] = np.clip(np.round(M[:, 7:10]), 0, 255)
    rec['c'][:, 3] = np.minimum(255, sv * 64)  # SplatCloud.SURE_STEP for each moment that saw it
    rec.tofile(f'{clip}/splats.bin')
    print(f'{clip}: {len(S)} discs seen, {len(M)} splats kept, {int(gone.sum())} on our path dropped')

if __name__ == '__main__':
    main(sys.argv[1])
