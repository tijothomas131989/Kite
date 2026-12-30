"""Fit the four cameras to road points matched between them and as the car drives (D134).

Run from a folder holding <clip>/frames/f0001.jpg…, <clip>/track.csv (Track.kt) and
<clip>/mask.png for the clips real, clipb and clipc:  python calib.py <rounds> [nok]
Each round matches again with the last solution (about 90 s), then solves every camera's
position, angles, focal length and lens centre ("nok": without bend terms, as the app's lens
model has none). The result goes to calib.json. Needs numpy, scipy, opencv and pillow (this
tool only; nothing of it is in the app)."""
import csv, glob, json, multiprocessing, os, re, sys
import cv2
import numpy as np
from PIL import Image
from scipy.optimize import least_squares
from scipy.sparse import lil_matrix

NAMES = ['front', 'rear', 'left', 'right']
OFF = [(0, 0), (640, 0), (0, 360), (640, 360)]
CLIPS = tuple(os.environ.get('KCLIPS', 'real,clipb,clipc').split(','))
# Use every STRIDE-th pair of pictures (KSTRIDE=1: all of them).
STRIDE = int(os.environ.get('KSTRIDE', '1'))
rigkt = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../app/src/main/java/app/kite/probe/domain/usecase/QuadRig.kt')).read()


def current():
    P = []
    for m in re.findall(r'Cam\("\w+", ([^)]*)\)', rigkt):
        v = [float(x.strip().rstrip('f')) for x in m.split(',')]
        if len(v) < 11: v.append(0.0)
        _, _, cx, cy, f, px, py, pz, yaw, pitch, roll = v[:11]
        P.append(dict(cx=cx, cy=cy, f=f, px=px, py=py, pz=pz, yaw=yaw, pitch=pitch, roll=roll, k1=0.0, k2=0.0))
    return P
def basis(c):
    y, p, ro = np.radians([c['yaw'], c['pitch'], c['roll']])
    d = np.array([np.sin(y)*np.cos(p), np.cos(y)*np.cos(p), -np.sin(p)])
    r0 = np.array([d[1], -d[0], 0]) / np.hypot(d[0], d[1])
    u0 = np.cross(r0, d)
    return d, r0*np.cos(ro) + u0*np.sin(ro), u0*np.cos(ro) - r0*np.sin(ro)
def project(c, P):
    """Car-frame points (..., 3) to quarter pixels, and the angle off the axis."""
    d, r, u = basis(c)
    v = P - np.array([c['px'], c['py'], c['pz']])
    a, b, z = v @ r, v @ u, v @ d
    th = np.arctan2(np.hypot(a, b), z); ph = np.arctan2(b, a)
    t2 = th*th
    rad = c['f']*th*(1 + c['k1']*t2 + c['k2']*t2*t2)
    return np.stack([c['cx'] + rad*np.cos(ph), c['cy'] - rad*np.sin(ph)], -1), th
def unproject(c, q):
    """Quarter pixels (n, 2) to unit rays, car frame."""
    d, r, u = basis(c)
    x = q[..., 0] - c['cx']; y = c['cy'] - q[..., 1]
    rd = np.hypot(x, y) / c['f']
    th = rd.copy()
    for _ in range(12):
        t2 = th*th
        g = th*(1 + c['k1']*t2 + c['k2']*t2*t2) - rd
        th = th - g/np.maximum(1 + 3*c['k1']*t2 + 5*c['k2']*t2*t2, 0.3)
    ph = np.arctan2(y, x)
    return (np.sin(th)*np.cos(ph))[..., None]*r + (np.sin(th)*np.sin(ph))[..., None]*u + np.cos(th)[..., None]*d
def ground(c, q):
    """Where the rays of quarter pixels q meet the road, (n, 2); nan when they do not."""
    v = unproject(c, q)
    t = np.where(v[..., 2] < -0.02, c['pz']/np.maximum(-v[..., 2], 1e-6), np.nan)
    return np.stack([c['px'] + v[..., 0]*t, c['py'] + v[..., 1]*t], -1)
def frame(clip, i):
    return np.asarray(Image.open(f'{clip}/frames/f{i+1:04d}.jpg').convert('L'), np.uint8)


def nframes(clip):
    return len(glob.glob(f'{clip}/frames/*.jpg'))


def track(clip):
    rows = list(csv.DictReader(open(f'{clip}/track.csv')))
    return np.array([[float(r['x']), float(r['y']), float(r['h'])] for r in rows])


def car_mask(clip):
    """Our own car, 1280 × 720: the clip's mask and the outlines measured for the app (outline.py)."""
    m = np.asarray(Image.open(f'{clip}/mask.png').convert('L').resize((1280, 720))) > 90
    out = np.zeros((720, 1280), np.uint8)
    for cam, pts in re.findall(r'(\d) to intArrayOf\(([^)]*)\)', rigkt):
        v = [int(x) for x in pts.split(',')]
        ox, oy = OFF[int(cam)]
        poly = [(x + ox, y - 4 + oy) for x, y in zip(v[::2], v[1::2])]
        poly += [(v[-2] + ox, 360 + oy), (v[0] + ox, 360 + oy)]
        cv2.fillPoly(out, [np.array(poly, np.int32)], 255)
    return m | (out > 0)


def grid(x0, x1, y0, y1, res):
    xs = np.arange(x0, x1, res) + res/2
    ys = np.arange(y1, y0, -res) - res/2
    X, Y = np.meshgrid(xs, ys)
    return np.stack([X, Y, np.zeros_like(X)], -1)


RES = 0.025
G = grid(-5, 5, -6, 6, RES)
KEYS = ['px', 'py', 'pz', 'yaw', 'pitch', 'roll', 'f', 'cx', 'cy', 'k1', 'k2']
PRIOR_SIG = dict(px=0.08, py=0.12, pz=0.12, yaw=5.0, pitch=8.0, roll=5.0, f=5.0, cx=5.0, cy=5.0, k1=0.04, k2=0.015)
BASE = current()
# What is known about the car: the front camera sits in the middle of the nose looking ahead,
# the tail camera in the middle above it, the two mirror cameras level with each other.
for c, fix in zip(BASE, (dict(px=0.0, py=1.85, pz=0.62, yaw=0.0), dict(px=0.0, py=-1.85, pz=0.95), dict(px=-0.97, py=0.9, pz=1.05), dict(px=0.97, py=0.9, pz=1.05))):
    c.update(fix)
TIGHT = {(0, 'px'): 0.02, (0, 'py'): 0.03, (0, 'pz'): 0.02, (0, 'yaw'): 0.7}
MASK = {}


def carT(tr, a, b):
    """(dx, dy, dh): car frame a to car frame b: pb = R(dh) pa + (dx, dy)."""
    xa, ya, ha = tr[a]; xb, yb, hb = tr[b]
    def rot(h):
        c, s = np.cos(np.radians(h)), np.sin(np.radians(h)); return np.array([[c, s], [-s, c]])
    t = rot(hb).T @ np.array([xa-xb, ya-yb])
    return np.array([t[0], t[1], ha-hb])
def apply(T, p):
    c, s = np.cos(np.radians(T[..., 2])), np.sin(np.radians(T[..., 2]))
    return np.stack([c*p[..., 0] + s*p[..., 1] + T[..., 0], -s*p[..., 0] + c*p[..., 1] + T[..., 1]], -1)
def inv(T, p):
    c, s = np.cos(np.radians(T[2])), np.sin(np.radians(T[2]))
    x, y = p[..., 0]-T[0], p[..., 1]-T[1]
    return np.stack([c*x - s*y, s*x + c*y], -1)
def view(P, clip, img, i, pts):
    """Camera i's picture of the road at pts (h, w, 3) and where it is good to match."""
    c = P[i]; q, th = project(c, pts); ox, oy = OFF[i]
    ok = (th < 1.45) & (q[..., 0] >= 4) & (q[..., 0] < 635) & (q[..., 1] >= 4) & (q[..., 1] < 355) & (np.hypot(q[..., 0]-c['cx'], q[..., 1]-c['cy']) < 285)
    ok &= np.hypot(pts[..., 0]-c['px'], pts[..., 1]-c['py']) < 4.5
    ok &= ~((np.abs(pts[..., 0]) < 0.9) & (np.abs(pts[..., 1]) < 1.9))
    mx = (q[..., 0]+ox).astype(np.float32); my = (q[..., 1]+oy).astype(np.float32)
    out = cv2.remap(img, mx, my, cv2.INTER_LINEAR)
    car = MASK[clip]
    ok &= ~car[np.clip(my.astype(int), 0, 719), np.clip(mx.astype(int), 0, 1279)]
    ok = cv2.erode(ok.astype(np.uint8), np.ones((15, 15))) > 0
    return out, ok
clahe = cv2.createCLAHE(2.0, (8, 8))
def match(P, clip, a, b, i, j, T):
    """Road points seen by camera i at frame a and camera j at frame b."""
    va, oka = view(P, clip, frame(clip, a), i, G)
    # The same road grid (car frame of a) seen from frame b.
    pb = apply(T, G[..., :2]); Gb = np.concatenate([pb, np.zeros_like(pb[..., :1])], -1)
    vb, okb = view(P, clip, frame(clip, b), j, Gb)
    both = oka & okb
    if both.sum() < 1500: return None
    va = clahe.apply(va); vb = clahe.apply(vb)
    if a == b:
        p, n = blocks(va, vb, both)
        if len(p) < 6: return None
        return finish(P, i, j, T, p, n)
    pts = cv2.goodFeaturesToTrack(va, 400, 0.01, 7, mask=both.astype(np.uint8)*255)
    if pts is None: return None
    kw = dict(winSize=(31, 31), maxLevel=3, criteria=(3, 30, 0.01))
    nx, st, _ = cv2.calcOpticalFlowPyrLK(va, vb, pts, None, **kw)
    back, st2, _ = cv2.calcOpticalFlowPyrLK(vb, va, nx, None, **kw)
    good = (st[:, 0] == 1) & (st2[:, 0] == 1) & (np.linalg.norm((back-pts)[:, 0], axis=1) < 0.7)
    p, n = pts[good, 0], nx[good, 0]
    if len(p) < 8: return None
    # Template check: the patches must look alike.
    keep = []
    for k in range(len(p)):
        x0, y0 = int(round(p[k, 0])), int(round(p[k, 1])); x1, y1 = int(round(n[k, 0])), int(round(n[k, 1]))
        if min(x0, y0, x1, y1) < 11 or x0 > va.shape[1]-12 or x1 > va.shape[1]-12 or y0 > va.shape[0]-12 or y1 > va.shape[0]-12: continue
        A = va[y0-10:y0+11, x0-10:x0+11].astype(np.float32); B = vb[y1-10:y1+11, x1-10:x1+11].astype(np.float32)
        A -= A.mean(); B -= B.mean()
        if (A*B).sum() / (np.sqrt((A*A).sum()*(B*B).sum())+1e-6) > 0.55: keep.append(k)
    if len(keep) < 8: return None
    return finish(P, i, j, T, p[keep], n[keep])
def blocks(va, vb, both):
    """Patches of one picture searched for in the other (for two cameras, which look unalike)."""
    da = cv2.GaussianBlur(va, (0, 0), 1.2).astype(np.float32); db = cv2.GaussianBlur(vb, (0, 0), 1.2).astype(np.float32)
    da -= cv2.GaussianBlur(da, (0, 0), 12); db -= cv2.GaussianBlur(db, (0, 0), 12)
    P, N = [], []
    R, S_ = 20, 24
    h, w = va.shape
    for y in range(R+S_, h-R-S_, 12):
        for x in range(R+S_, w-R-S_, 12):
            if both[y-R:y+R+1, x-R:x+R+1].mean() < 0.97: continue
            T = da[y-R:y+R+1, x-R:x+R+1]
            if T.std() < 4: continue
            C_ = cv2.matchTemplate(db[y-R-S_:y+R+S_+1, x-R-S_:x+R+S_+1], T, cv2.TM_CCOEFF_NORMED)
            _, mx, _, loc = cv2.minMaxLoc(C_)
            if mx < 0.5 or loc[0] in (0, 2*S_) or loc[1] in (0, 2*S_): continue
            D = C_.copy(); cv2.circle(D, loc, 9, -1, -1)
            if D.max() > mx - 0.06: continue
            P.append((x, y)); N.append((x+loc[0]-S_, y+loc[1]-S_))
    return np.array(P, float).reshape(-1, 2), np.array(N, float).reshape(-1, 2)
def finish(P, i, j, T, p, n):
    xy = lambda u: np.stack([-5 + (u[:, 0]+0.5)*RES, 6 - (u[:, 1]+0.5)*RES, np.zeros(len(u))], -1)
    ga = xy(p); gb = xy(n)  # both in the car frame of a
    qa, _ = project(P[i], ga)
    gbb = apply(T, gb[:, :2]); qb, _ = project(P[j], np.c_[gbb, np.zeros(len(gbb))])
    return qa, qb
def pairs():
    out = []
    for clip in CLIPS:
        tr = track(clip); n = min(nframes(clip), len(tr))
        dist = np.r_[0, np.cumsum(np.hypot(np.diff(tr[:, 0]), np.diff(tr[:, 1])))]
        # Same moment: neighbouring cameras.
        for a in range(6, n-6, 6):
            for i, j in ((0, 2), (0, 3), (1, 2), (1, 3)): out.append((clip, a, a, i, j))
        for a in range(10, n-10, 14):
            # A little later: what one camera saw, this or another sees from a metre or two on.
            for want, cams in ((0.8, ((0, 0), (1, 1), (2, 2), (3, 3))), (1.8, ((0, 2), (0, 3), (2, 1), (3, 1), (2, 2), (3, 3))), (4.0, ((0, 1), (0, 2), (0, 3)))):
                later = np.nonzero(np.abs(dist[a:n]-dist[a]-want) < 0.25)[0]
                if not len(later): continue
                b = a+later[0]
                for i, j in cams: out.append((clip, a, b, i, j))
    return out
def _one(job):
    P, key, T = job
    cv2.setNumThreads(1)
    clip, a, b, i, j = key
    m = match(P, clip, a, b, i, j, T)
    return None if m is None else (key, m[0], m[1])


def collect(P, poses):
    tracks = {clip: track(clip) for clip in CLIPS}
    jobs = []
    for key in pairs()[::STRIDE]:
        clip, a, b, i, j = key
        T = poses.get((clip, a, b))
        if T is None: T = carT(tracks[clip], a, b) if a != b else np.zeros(3)
        jobs.append((P, key, T))
    # Matching is most of the time; every pair is its own job (the masks are shared by fork).
    with multiprocessing.get_context('fork').Pool() as pool:
        return [m for m in pool.map(_one, jobs, chunksize=4) if m is not None]
def unpack(x, cams_free):
    P = [dict(BASE[k]) for k in range(4)]
    for k in range(4):
        for n, key in enumerate(KEYS):
            P[k][key] = BASE[k][key] + x[k*len(KEYS)+n]*TIGHT.get((k, key), PRIOR_SIG[key]) if key in cams_free else BASE[k][key]
    return P
def solve(M, P0, poses, free):
    times = sorted({k[:3] for k, _, _ in M if k[1] != k[2]})
    base_T = {t: poses.get(t, carT(track(t[0]), t[1], t[2])) for t in times}
    tidx = {t: n for n, t in enumerate(times)}
    nc = 4*len(KEYS)
    I = np.concatenate([np.full(len(qa), k[3]) for k, qa, _ in M]); J = np.concatenate([np.full(len(qa), k[4]) for k, qa, _ in M])
    TI = np.concatenate([np.full(len(qa), tidx.get(k[:3], -1)) for k, qa, _ in M])
    QA = np.concatenate([m[1] for m in M]); QB = np.concatenate([m[2] for m in M])
    TB = np.array([base_T[t] for t in times])
    sig_t = np.array([0.25, 0.25, 2.5])
    x0 = np.zeros(nc + 3*len(times))
    for k in range(4):
        for n, key in enumerate(KEYS): x0[k*len(KEYS)+n] = (P0[k][key]-BASE[k][key])/TIGHT.get((k, key), PRIOR_SIG[key])
    # Weight: every pair of cameras counts alike, however many points it gave.
    npp = {}
    for k, qa, _ in M: npp[k[:3]+k[3:]] = len(qa)
    W = np.concatenate([np.full(len(qa), np.sqrt(min(1.0, 40/len(qa)))) for _, qa, _ in M])
    def res(x):
        P = unpack(x, free)
        T = TB + x[nc:].reshape(-1, 3)*sig_t
        ga = np.zeros((len(QA), 2))
        for c in range(4):
            s = I == c; ga[s] = ground(P[c], QA[s])
        moved = ga.copy(); s = TI >= 0; moved[s] = apply(T[TI[s]], ga[s])
        r = np.zeros((len(QA), 2))
        for c in range(4):
            s = J == c; q, _ = project(P[c], np.c_[moved[s], np.zeros(s.sum())]); r[s] = q - QB[s]
        r = np.nan_to_num(r, nan=30.0)
        # Robust on the matches only; what is known about the car is not to be outvoted.
        r = np.sign(r)*np.sqrt(2.25*np.log1p((np.clip(r, -60, 60)/1.5)**2))*W[:, None]
        # Priors, weighted so they hold against the many points.
        pri = x[:nc]*np.array([1.0 if KEYS[n % len(KEYS)] in free else 0.0 for n in range(nc)])*6.0
        L, R = P[2], P[3]
        sym = np.array([(L['px']+R['px'])/0.04, (L['py']-R['py'])/0.06, (L['pz']-R['pz'])/0.05])*12.0
        return np.r_[r.ravel(), pri*2.0, sym, x[nc:]*3.0]
    S = lil_matrix((2*len(QA) + nc + 3 + 3*len(times), len(x0)), dtype=np.int8)
    for c in range(4):
        rows = np.nonzero((I == c) | (J == c))[0]
        for d in (0, 1):
            for n in range(len(KEYS)): S[2*rows+d, c*len(KEYS)+n] = 1
    rows = np.nonzero(TI >= 0)[0]
    for d in (0, 1):
        for n in range(3): S[2*rows+d, nc+3*TI[rows]+n] = 1
    for n in range(nc): S[2*len(QA)+n, n] = 1
    for d, key in enumerate(('px', 'py', 'pz')):
        for c in (2, 3): S[2*len(QA)+nc+d, c*len(KEYS)+KEYS.index(key)] = 1
    for n in range(3*len(times)): S[2*len(QA)+nc+3+n, nc+n] = 1
    out = least_squares(res, x0, jac_sparsity=S.tocsr(), max_nfev=80, x_scale=1.0, verbose=0)
    P = unpack(out.x, free)
    T = TB + out.x[nc:].reshape(-1, 3)*sig_t
    poses = {t: T[n] for t, n in tidx.items()}
    r = res(out.x)[:2*len(QA)].reshape(-1, 2)/W[:, None]/1.5
    # Back from the robust form to pixels.
    r = np.sqrt(np.expm1(r**2))*1.5
    e = np.hypot(r[:, 0], r[:, 1])
    return P, poses, e, I, J
def report(e, I, J, M):
    same = np.concatenate([np.full(len(qa), k[1] == k[2]) for k, qa, _ in M])
    for name, s in (('same moment', same), ('across time', ~same)):
        print(f'  {name}: {s.sum()} points, median {np.median(e[s]):.2f} px, within 3 px {100*(e[s] < 3).mean():.0f} %')
if __name__ == '__main__':
    MASK.update({clip: car_mask(clip) for clip in CLIPS})
    P = json.load(open('calib.json')) if os.path.exists('calib.json') else current()
    free = KEYS[:-2] if len(sys.argv) > 2 else KEYS
    poses = {}
    for it in range(int(sys.argv[1])):
        M = collect(P, poses)
        if it == 0:
            _, _, e, I, J = solve(M, current(), poses, [])
            print('the app\'s cameras:')
            report(e, I, J, M)
        P, poses, e, I, J = solve(M, P, poses, free)
        print('round', it, 'pairs', len(M), flush=True)
        report(e, I, J, M)
        json.dump(P, open('calib.json', 'w'), indent=1)
    for k, n in enumerate(NAMES):
        print(n, {key: round(P[k][key], 3) for key in KEYS})
