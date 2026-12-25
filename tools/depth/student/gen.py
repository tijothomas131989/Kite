# Distillation data: random flat views of the 360 frames -> student input (256x192) and the
# teacher's (Depth Anything V2 Small, LiteRT, 280x210 view of the same rays) depth, resized.
import os, sys, numpy as np
from PIL import Image
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'reality')); import rig
from ai_edge_litert.interpreter import Interpreter
D = np.pi/180
PITCH = {'front': 5, 'rear': -14, 'left': -28, 'right': -32}
MEAN = np.array([0.485, 0.456, 0.406], np.float32); STD = np.array([0.229, 0.224, 0.225], np.float32)
SW, SH, TW, TH, HFOV = 256, 192, 280, 210, 80.0

def rays(c, dyaw, dpitch, W, H):
    d, r, u = rig.basis(c)
    cy, sy = np.cos(dyaw*D), np.sin(dyaw*D); d1 = d*cy + r*sy; r1 = r*cy - d*sy
    cp, sp = np.cos(dpitch*D), np.sin(dpitch*D); d2 = d1*cp - u*sp; u2 = u*cp + d1*sp
    fx = W/2/np.tan(HFOV/2*D)
    X, Y = np.meshgrid((np.arange(W)+0.5-W/2)/fx, (np.arange(H)+0.5-H/2)/fx)
    R = d2+X[..., None]*r1-Y[..., None]*u2
    return R/np.linalg.norm(R, axis=-1, keepdims=True)

def view(frame, c, R):
    x, y, th, ok = rig.project(c, np.array(c['pos'])+R*10)
    ok &= ~rig.blocked(c['pos'], np.array(c['pos'])+R*10)
    return np.where(ok[..., None], rig.sample(frame, x, y), 128).astype(np.uint8), ok

def main():
    out, n, seed = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]); clips = sys.argv[4].split(',')
    fixed = os.environ.get('FIXED') == '1'  # the app's 12 views on every 8th frame, for tests
    it = Interpreter(model_path=os.environ['TEACHER'], num_threads=4); it.allocate_tensors()
    ti, to = it.get_input_details()[0]['index'], it.get_output_details()[0]['index']
    rng = np.random.default_rng(seed)
    frames = {cl: sorted(os.listdir(f'{cl}/frames')) for cl in clips}
    jobs = []
    if fixed:
        for cl in clips:
            for fi in range(0, len(frames[cl]), 8):
                for name in rig.CAMS:
                    for dy in (-50, 0, 50): jobs.append((cl, fi, name, dy, PITCH[name], False))
    X = np.zeros((n if not fixed else len(jobs), SH, SW, 3), np.uint8); M = np.zeros(X.shape[:3], bool)
    Y = np.zeros(X.shape[:3], np.float16); k = 0; cache = {}
    while k < len(X):
        if fixed: cl, fi, name, dy, dp, flip = jobs[k]
        else:
            cl = clips[rng.integers(len(clips))]; fi = int(rng.integers(len(frames[cl])))
            name = list(rig.CAMS)[rng.integers(4)]; dy = rng.uniform(-65, 65); dp = PITCH[name]+rng.uniform(-8, 8); flip = rng.random() < 0.5
        key = (cl, fi)
        if key not in cache:
            if len(cache) > 40: cache.clear()
            cache[key] = np.asarray(Image.open(f'{cl}/frames/{frames[cl][fi]}').convert('RGB'), np.float32)
        frame = cache[key]; c = rig.CAMS[name]
        s_img, s_ok = view(frame, c, rays(c, dy, dp, SW, SH))
        if s_ok.mean() < 0.3:
            if fixed: k += 1
            continue
        t_img, _ = view(frame, c, rays(c, dy, dp, TW, TH))
        it.set_tensor(ti, ((t_img/255.0-MEAN)/STD)[None].astype(np.float32)); it.invoke()
        t = it.get_tensor(to).reshape(TH, TW).astype(np.float32)
        t = np.asarray(Image.fromarray(t).resize((SW, SH), Image.BILINEAR))
        if flip: s_img, s_ok, t = s_img[:, ::-1], s_ok[:, ::-1], t[:, ::-1]
        X[k], M[k], Y[k] = s_img, s_ok, t; k += 1
        if k % 500 == 0: print(k, flush=True)
    np.savez(out, X=X, M=M, Y=Y); print(out, X.shape, M.mean())

main()
