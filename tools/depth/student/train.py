# Distil Depth Anything V2 Small into the small student on the car's own views.
# Loss: scale-and-shift invariant (both sides normalised per view on the valid pixels, as the road fit
# finds scale and offset anyway) L1 + multi-scale gradient matching (sharp edges).
import os, sys, math, time, numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import student
import tensorflow as tf
out, alpha, epochs = sys.argv[1], float(sys.argv[2]), int(sys.argv[3]); trains = sys.argv[4].split(','); test = sys.argv[5]
DEC = {0.35: (48, 32, 24, 16), 0.5: (64, 48, 32, 16), 0.75: (96, 64, 40, 24), 1.0: (128, 80, 48, 32)}[alpha]
BS = int(os.environ.get('BS', '16'))
tf.random.set_seed(1); rng = np.random.default_rng(1)
D = [np.load(t) for t in trains]
X = np.concatenate([d['X'] for d in D]); M = np.concatenate([d['M'] for d in D]); Y = np.concatenate([d['Y'] for d in D])
T = np.load(test); TX, TM, TY = T['X'], T['M'], T['Y']
print('train', X.shape, 'test', TX.shape, flush=True)

def norm(v, m):
    n = tf.reduce_sum(m, [1, 2], keepdims=True) + 1.0
    mu = tf.reduce_sum(v * m, [1, 2], keepdims=True) / n
    s = tf.reduce_sum(tf.abs(v - mu) * m, [1, 2], keepdims=True) / n
    return (v - mu) / (s + 1e-6)

def loss_fn(y, p, m):
    d = (norm(p, m) - norm(y, m)) * m
    n = tf.reduce_sum(m) + 1.0
    l1 = tf.reduce_sum(tf.abs(d)) / n
    g = 0.0
    for k in range(4):
        if k: d = d[:, ::2, ::2]; mk = m[:, ::2 ** k, ::2 ** k][:, :d.shape[1], :d.shape[2]]
        else: mk = m
        gx = tf.abs(d[:, :, 1:] - d[:, :, :-1]) * mk[:, :, 1:] * mk[:, :, :-1]
        gy = tf.abs(d[:, 1:] - d[:, :-1]) * mk[:, 1:] * mk[:, :-1]
        g += (tf.reduce_sum(gx) + tf.reduce_sum(gy)) / (tf.reduce_sum(mk) + 1.0)
    return l1 + 0.5 * g

def prep(x, train):
    x = tf.cast(x, tf.float32) / 255.0
    if train:  # light, day and night: brightness, contrast, gamma, saturation, tint, noise
        b = tf.shape(x)[0]
        x = x ** tf.exp(tf.random.uniform([b, 1, 1, 1], -0.5, 0.5))
        mu = tf.reduce_mean(x, [1, 2, 3], keepdims=True)
        x = (x - mu) * tf.random.uniform([b, 1, 1, 1], 0.6, 1.3) + mu * tf.random.uniform([b, 1, 1, 1], 0.5, 1.2)
        g = tf.reduce_mean(x, 3, keepdims=True)
        x = g + (x - g) * tf.random.uniform([b, 1, 1, 1], 0.4, 1.4)
        x = x * tf.random.uniform([b, 1, 1, 3], 0.85, 1.15)
        x = x + tf.random.normal(tf.shape(x), 0, 1, ) * tf.random.uniform([b, 1, 1, 1], 0, 0.04)
        x = tf.clip_by_value(x, 0, 1)
    return x * 2.0 - 1.0  # MobileNetV2's own input range

model = student.build(alpha, DEC)
steps = epochs * (len(X) // BS)
lr = tf.keras.optimizers.schedules.CosineDecay(1e-3, steps, alpha=0.02, warmup_target=None)
opt = tf.keras.optimizers.Adam(lr)

@tf.function(jit_compile=False)
def step(x, y, m):
    with tf.GradientTape() as tape:
        p = model(prep(x, True), training=True)
        l = loss_fn(y, p, m)
    opt.apply_gradients(zip(tape.gradient(l, model.trainable_variables), model.trainable_variables))
    return l

@tf.function
def pred(x): return model(prep(x, False), training=False)

def evaluate():
    cs = []; ls = []
    for i in range(0, len(TX), 32):
        p = pred(TX[i:i+32]).numpy(); y = TY[i:i+32].astype(np.float32); m = TM[i:i+32]
        ls.append(float(loss_fn(tf.constant(y), tf.constant(p), tf.constant(m, tf.float32))))
        for k in range(len(p)):
            v = m[k]; cs.append(np.corrcoef(p[k][v], y[k][v])[0, 1])
    return np.mean(ls), np.median(cs), np.percentile(cs, 10)

t0 = time.time(); best = 1e9
for ep in range(epochs):
    idx = rng.permutation(len(X)); tl = []
    for s in range(len(X) // BS):
        b = np.sort(idx[s*BS:(s+1)*BS])
        tl.append(float(step(X[b], Y[b].astype(np.float32), M[b].astype(np.float32))))
    vl, cmed, c10 = evaluate()
    print(f'epoch {ep+1}/{epochs} train {np.mean(tl):.4f} test {vl:.4f} corr median {cmed:.4f} p10 {c10:.4f} {time.time()-t0:.0f} s', flush=True)
    if vl < best: best = vl; model.save(out + '.keras')
print('best test loss', best)
