# Live depth mesh (D108) for the WebGL bench: the 12 views' depth at the latest key moment <= t, as triangles in the
# track frame, each vertex tagged with its camera (as LiveMesh / MeshGeometry in the app). Out: <out>.bin  float32 x,y,z,cam per vertex, 3 per triangle.
# Usage: KITE_DEPTH_TFLITE=<model> python mesh.py <clip dir> <depth cache dir> <time s> <out>
import os, sys, numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault('KVW', '256'); os.environ.setdefault('KVH', '192')
import depth, rig
clip, cache, t, out = sys.argv[1], sys.argv[2], float(sys.argv[3]), sys.argv[4]
ST = int(os.environ.get('MST', '2'))          # grid step, view pixels
JUMP = float(os.environ.get('MJUMP', '0.05'))  # cut a triangle when its ranges differ more than this share
JINV = float(os.environ.get('MJINV', '0.015'))  # and 1/range jumps more than this per view pixel (1/m): a flat surface's changes evenly
FLAT = float(os.environ.get('MFLAT', '0.7'))  # triangles flatter than this (normal's height) are ground: never cut as edge-on
HOR = float(os.environ.get('MHOR', '0.03')); HORR = float(os.environ.get('MHORR', '12'))
LOW = float(os.environ.get('MLOW', '0.3'))  # flat triangles higher than this (m) are not ground
SKYUP = float(os.environ.get('MSKYUP', '0.0')); SKYL = float(os.environ.get('MSKYL', '165'))
GTOL = float(os.environ.get('MGTOL', '0.15'))
FADE = 3
MAXR = float(os.environ.get('MMAXR', '20'))
GRAZE = float(os.environ.get('MGRAZE', '0.15'))  # cut triangles whose face is this close to edge-on (cos)
tr = np.loadtxt(f'{clip}/track.csv', delimiter=',', skiprows=1)
keys = sorted({int(f[:4]) for f in os.listdir(f'{clip}/{cache}')})
NM = int(os.environ.get('MMOMENTS', '1'))   # the latest this many moments, drawn together
NEAR = float(os.environ.get('MNEAR', '8'))
past = [k for k in keys if k <= round(t * 25)]
now = past[-1]
use = [k for k in past if np.hypot(tr[k, 2] - tr[now, 2], tr[k, 3] - tr[now, 3]) <= NEAR][-NM:]
tris = []; ncut = 0
from PIL import Image
frames = sorted(os.listdir(f'{clip}/frames'))
for fi in use:
  frame = np.asarray(Image.open(f'{clip}/frames/' + frames[fi]).convert('RGB'), dtype=np.float32)
  x, y, hd = tr[fi, 2], tr[fi, 3], tr[fi, 4]; h = np.radians(hd); ch, sh = np.cos(h), np.sin(h)
  for ci, (name, c) in enumerate(rig.CAMS.items()):
      for dy in (-50, 0, 50):
          f = f'{clip}/{cache}/{fi:04d}_{name}_{dy}.npy'
          if not os.path.exists(f): continue
          disp = np.load(f)
          R, ax = depth.view_rays(c, dy, depth.PITCH[name])
          px, py_, th, ok = rig.project(c, np.array(c['pos']) + R * 10)
          ok &= ~rig.blocked(c['pos'], np.array(c['pos']) + R * 10)
          cosax = R @ ax
          tt = np.where(R[..., 2] < -0.05, c['pos'][2] / np.maximum(-R[..., 2], 1e-6), np.inf)
          G = np.array(c['pos']) + R * tt[..., None]
          cand = ok & (tt < 9) & (np.hypot(G[..., 0] - c['pos'][0], G[..., 1] - c['pos'][1]) > 1.2) & ~((np.abs(G[..., 0]) < 1.0) & (np.abs(G[..., 1]) < 2.0))
          sub = np.zeros_like(cand); sub[::4, ::4] = True; cand &= sub
          if cand.sum() < 200: continue
          s, b, keep = depth.fit_road(1 / (tt[cand] * cosax[cand]), disp[cand])
          if keep is None or s <= 0: continue
          iz = (disp - b) / s
          rng = np.where(iz > 1 / 40.0, (1 / np.maximum(iz, 1e-6)) / np.maximum(cosax, 1e-3), np.inf)
          ys = np.arange(ST // 2, depth.VH, ST); xs = np.arange(ST // 2, depth.VW, ST)
          r = rng[np.ix_(ys, xs)]; v = ok[np.ix_(ys, xs)] & (r < MAXR)
          v &= ~((R[np.ix_(ys, xs)][..., 2] > HOR) & (r > HORR))  # far and above the horizon: the model squeezes it
          Rg = R[np.ix_(ys, xs)]
          gx, gy, _, _ = rig.project(c, np.array(c['pos']) + Rg * 10)
          lum = rig.sample(frame, gx, gy) @ np.array([0.299, 0.587, 0.114])
          v &= ~((Rg[..., 2] > SKYUP) & (lum > SKYL))  # sky: bright, looking up (the model gives it some depth)
          P = np.array(c['pos']) + R[np.ix_(ys, xs)] * np.where(np.isfinite(r), r, 0)[..., None]
          v &= ~((np.abs(P[..., 0]) < 0.9) & (np.abs(P[..., 1]) < 1.95) & (P[..., 2] < 1.6)) & (P[..., 2] > -0.5)
          W = np.stack([x + P[..., 0] * ch + P[..., 1] * sh, y - P[..., 0] * sh + P[..., 1] * ch, P[..., 2]], -1)
          keep = []; cnt = np.zeros(v.shape, int)
          for (a, b2, c2) in (((0, 0), (0, 1), (1, 0)), ((0, 1), (1, 1), (1, 0))):
              A = (slice(a[0], len(ys) - 1 + a[0]), slice(a[1], len(xs) - 1 + a[1]))
              B = (slice(b2[0], len(ys) - 1 + b2[0]), slice(b2[1], len(xs) - 1 + b2[1]))
              C = (slice(c2[0], len(ys) - 1 + c2[0]), slice(c2[1], len(xs) - 1 + c2[1]))
              ra, rb, rc = r[A], r[B], r[C]
              m = v[A] & v[B] & v[C]
              lo = np.minimum(np.minimum(ra, rb), rc); hi = np.maximum(np.maximum(ra, rb), rc)
              with np.errstate(invalid='ignore'): cut = m & (hi - lo > JUMP * lo) & (1 / lo - 1 / hi > JINV * ST)
              # Seen almost edge-on from its camera: a skin stretched between a near thing and what is behind.
              PA, PB, PC = P[A], P[B], P[C]
              nrm = np.cross(PB - PA, PC - PA); nrm /= np.linalg.norm(nrm, axis=-1, keepdims=True) + 1e-9
              cen = (PA + PB + PC) / 3 - np.array(c['pos']); cen /= np.linalg.norm(cen, axis=-1, keepdims=True) + 1e-9
              cut |= m & (np.abs((nrm * cen).sum(-1)) < GRAZE) & ((np.abs(nrm[..., 2]) < FLAT) | (np.maximum(np.maximum(PA[..., 2], PB[..., 2]), PC[..., 2]) > LOW))
              ground = m & (np.maximum(np.maximum(PA[..., 2], PB[..., 2]), PC[..., 2]) < GTOL)  # the road: left to the ground memory
              m &= ~ground
              ncut += cut.sum(); m &= ~cut
              for S in (A, B, C): cnt[S] += m
              keep.append((A, B, C, m))
          # Distance to the mesh's edge (an inner vertex has 6 triangles round it): the last FADE cells fade (D111).
          dist = np.where(cnt == 6, FADE, 0)
          for ps in range(1, FADE):
              lo = np.full(dist.shape, 99); lo[1:] = np.minimum(lo[1:], dist[:-1]); lo[:-1] = np.minimum(lo[:-1], dist[1:])
              lo[:, 1:] = np.minimum(lo[:, 1:], dist[:, :-1]); lo[:, :-1] = np.minimum(lo[:, :-1], dist[:, 1:])
              dist = np.where((dist > ps) & (lo < ps), ps, dist)
          wv = ci + 0.5 * dist / FADE
          for (A, B, C, m) in keep:
              T = np.stack([W[A][m], W[B][m], W[C][m]], 1)  # (n,3,3)
              Wc = np.stack([wv[A][m], wv[B][m], wv[C][m]], 1)[..., None]
              tris.append(np.concatenate([T, Wc], -1))
V = np.concatenate(tris).astype(np.float32).reshape(-1, 4)
V.tofile(out + '.bin'); print(f'key frames {use}: {len(V)//3} triangles, {ncut} cut at depth jumps')
