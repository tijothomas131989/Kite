# V3.0 feasibility: flat views of each fisheye -> Depth Anything V2 Small -> metric by road plane -> points.
import os, sys, numpy as np, onnxruntime as ort
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import rig
D = np.pi/180
TFL = os.environ.get('KITE_DEPTH_TFLITE')  # a LiteRT model at the view's own size (the app's file), else ONNX
if TFL:
    from ai_edge_litert.interpreter import Interpreter
    _it = Interpreter(model_path=TFL, num_threads=4); _it.allocate_tensors()
    _ti, _to = _it.get_input_details()[0], _it.get_output_details()[0]
    sess = None
else:
    sess = ort.InferenceSession(os.environ.get('KITE_DEPTH_ONNX', 'model/dav2s_q.onnx'), providers=['CPUExecutionProvider'])
    INP = sess.get_inputs()[0].name
VW, VH, HFOV = int(os.environ.get('KVW', '280')), int(os.environ.get('KVH', '210')), 80.0  # D104 (was 364 x 266)
# Input scaling: 'imagenet' (mean and spread) or 'pm1' (-1..1, the student, D107).
INNORM = os.environ.get('KITE_DEPTH_IN', 'imagenet')
MEAN = np.array([0.485, 0.456, 0.406]); STD = np.array([0.229, 0.224, 0.225])

def view_rays(c, dyaw, dpitch):
    """Unit rays (VH,VW,3) of a pinhole view turned dyaw right / dpitch down from camera c's axis."""
    d, r, u = rig.basis(c)
    cy, sy = np.cos(dyaw*D), np.sin(dyaw*D)
    d1 = d*cy + r*sy; r1 = r*cy - d*sy
    cp, sp = np.cos(dpitch*D), np.sin(dpitch*D)
    d2 = d1*cp - u*sp; u2 = u*cp + d1*sp
    fx = VW/2/np.tan(HFOV/2*D)
    xs = (np.arange(VW)+0.5-VW/2)/fx; ys = (np.arange(VH)+0.5-VH/2)/fx
    X, Y = np.meshgrid(xs, ys)
    R = d2[None,None]+X[...,None]*r1[None,None]-Y[...,None]*u2[None,None]
    return R/np.linalg.norm(R,axis=-1,keepdims=True), d2

KIND = os.environ.get('KITE_DEPTH_KIND', 'dav2s')  # 'dav2s', or a fixed-size model such as MiDaS small (input from the model)
_SHP = sess.get_inputs()[0].shape if sess else [1, 3, VH, VW]
def depth_of(img):
    if TFL:
        x = img/127.5-1.0 if INNORM == 'pm1' else (img/255.0-MEAN)/STD
        _it.set_tensor(_ti['index'], x[None].astype(np.float32)); _it.invoke()
        return _it.get_tensor(_to['index']).reshape(VH, VW).astype(np.float32)
    if isinstance(_SHP[2], int) and (_SHP[2], _SHP[3]) != img.shape[:2]:
        # A model with a fixed input: stretch the view to it and the answer back.
        h, w = _SHP[2], _SHP[3]
        im = np.asarray(Image.fromarray(img.astype(np.uint8)).resize((w, h), Image.BILINEAR))
        x = ((im/255.0-MEAN)/STD).transpose(2,0,1)[None].astype(np.float32)
        out = sess.run(None, {INP: x})[0].reshape(h, w).astype(np.float32)
        return np.asarray(Image.fromarray(out).resize((img.shape[1], img.shape[0]), Image.BILINEAR))
    x = ((img/255.0-MEAN)/STD).transpose(2,0,1)[None].astype(np.float32)
    return sess.run(None, {INP: x})[0][0]

PITCH = {'front': 5, 'rear': -14, 'left': -28, 'right': -32}
RNG = np.random.default_rng(1)
def fit_road(invz, dd, tries=200):
    """disparity = s / z + b on the road pixels. Things standing up sit above that line (nearer than the
    road behind them), so the road is the largest consensus of a line with positive slope. RANSAC, then refine."""
    n = len(dd)
    if n < 200: return 0, 0, None
    tol = 0.03*(np.percentile(dd,95)-np.percentile(dd,5)+1e-6)
    best = (0, None)
    for _ in range(tries):
        i, j = RNG.integers(0, n, 2)
        if abs(invz[i]-invz[j]) < 0.05: continue
        s = (dd[i]-dd[j])/(invz[i]-invz[j])
        if s <= 0: continue
        b = dd[i]-s*invz[i]
        k = np.abs(dd-(s*invz+b)) < tol
        if k.sum() > best[0]: best = (k.sum(), k)
    if best[1] is None or best[0] < 0.2*n: return 0, 0, None
    k = best[1]
    for _ in range(2):
        A = np.stack([invz[k], np.ones(k.sum())],1)
        s, b = np.linalg.lstsq(A, dd[k], rcond=None)[0]
        k = np.abs(dd-(s*invz+b)) < tol
    return s, b, k

def points(frame, mask=None, yaws=(-50,0,50)):
    """All cameras' metric points (N,3) car frame, colours (N,3), per-view fit stats."""
    P=[]; C=[]; stats=[]
    for name, c in rig.CAMS.items():
        for dy in yaws:
            dp = PITCH[name]
            R, ax = view_rays(c, dy, dp)
            x, y, th, ok = rig.project(c, np.array(c['pos'])+R*10)
            ok &= ~rig.blocked(c['pos'], np.array(c['pos'])+R*10)
            img = rig.sample(frame, x, y)
            if mask is not None: ok &= rig.sample(mask[...,None].repeat(3,-1), x, y)[...,0] < 0.5
            if ok.mean() < 0.3: continue
            disp = depth_of(np.where(ok[...,None], img, 128))
            if disp.shape != R.shape[:2]:
                disp = np.asarray(Image.fromarray(disp).resize((VW,VH), Image.BILINEAR))
            cosax = R@ax
            # Road-plane candidates: ray meets the road 1.2-9 m from the camera, outside our car.
            t = np.where(R[...,2] < -0.05, c['pos'][2]/np.maximum(-R[...,2],1e-6), np.inf)
            G = np.array(c['pos'])+R*t[...,None]
            cand = ok & (t<9) & (np.hypot(G[...,0]-c['pos'][0],G[...,1]-c['pos'][1])>1.2) & ~((np.abs(G[...,0])<1.0)&(np.abs(G[...,1])<2.0))
            if cand.sum() < 200: continue
            invz = 1/(t[cand]*cosax[cand]); dd = disp[cand]
            s, b, keep = fit_road(invz, dd)
            if keep is None: continue
            res = dd - (s*invz+b)
            frac = keep.mean()
            rel = np.median(np.abs(res[keep]))/max(np.median(dd[keep]),1e-6)
            stats.append((name, dy, int(ok.mean()*100), round(float(s),2), round(float(b),3), round(float(frac),2), round(float(rel),3)))
            if s <= 0: continue
            iz = (disp-b)/s
            good = ok & (iz > 1/40.0)
            z = 1/np.maximum(iz, 1e-6)
            rng = z/np.maximum(cosax,1e-3)
            Pv = np.array(c['pos'])+R*rng[...,None]
            # Keep near-field only, and the centre of each view (edges overlap the next view).
            good &= (rng < 25)
            P.append(Pv[good]); C.append(img[good])
    return np.concatenate(P), np.concatenate(C), stats
