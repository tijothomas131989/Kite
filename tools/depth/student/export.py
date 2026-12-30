# Trained student -> LiteRT: float32, and 8-bit (weights and activations, calibrated on training views,
# float input and output). Checked against the Keras model and the teacher on the held-out clip.
import os, sys, time, json, hashlib, numpy as np
os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
import tensorflow as tf
from ai_edge_litert.interpreter import Interpreter
src, out, train, test = sys.argv[1:5]
model = tf.keras.models.load_model(src, compile=False)
T = np.load(test); TX, TM, TY = T['X'], T['M'], T['Y']
R = np.load(train, mmap_mode='r')['X'] if False else np.load(train)['X']
rng = np.random.default_rng(5); cal = R[rng.choice(len(R), 300, replace=False)]
def rep():
    for x in cal: yield [(x[None].astype(np.float32)/127.5-1.0)]
files = {}
c = tf.lite.TFLiteConverter.from_keras_model(model); files['f32'] = c.convert()
c = tf.lite.TFLiteConverter.from_keras_model(model)
c.optimizations = [tf.lite.Optimize.DEFAULT]; c.representative_dataset = rep
c.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
c.inference_input_type = tf.float32; c.inference_output_type = tf.float32
files['int8'] = c.convert()
K = model.predict(TX.astype(np.float32)/127.5-1.0, batch_size=32, verbose=0)
for k, b in files.items():
    p = f'{out}-{k}.tflite'; open(p, 'wb').write(b)
    it = Interpreter(model_path=p, num_threads=1); it.allocate_tensors()
    i, o = it.get_input_details()[0]['index'], it.get_output_details()[0]['index']
    ck, ct, ts = [], [], []
    for n, x in enumerate(TX):
        it.set_tensor(i, (x[None].astype(np.float32)/127.5-1.0)); t = time.time(); it.invoke(); ts.append(time.time()-t)
        y = it.get_tensor(o)[0]; m = TM[n]
        ck.append(np.corrcoef(y[m], K[n][m])[0, 1]); ct.append(np.corrcoef(y[m], TY[n][m].astype(np.float32))[0, 1])
    print(f'{k}: {len(b)} bytes, {np.median(ts)*1000:.1f} ms 1 thread, vs Keras min {min(ck):.4f}, vs teacher median {np.median(ct):.4f} p10 {np.percentile(ct,10):.4f}, sha256 {hashlib.sha256(b).hexdigest()}')
