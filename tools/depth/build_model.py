#!/usr/bin/env python3
"""Builds Kite's depth model file from pinned sources (D93, REALITY-PLAN V3.2).

Depth Anything V2 Small (Apache-2.0; only Small, the larger sizes are non-commercial), the
ONNX export by onnx-community at a fixed revision, checked by sha256. Converted to LiteRT
(.tflite) with a fixed input of one flat camera view, 280 x 210 RGB, NHWC float32, already
normalised with the ImageNet mean and spread (D104: 364 x 266 was about 1.9 times slower and
the car unit could not keep up; 280 x 210 keeps the road fit, 252 x 182 lost a third of it).
Two files: weights as 8-bit (dynamic range, about 26 MB) for the CPU, and as 16-bit floats
(about 49 MB) for the GPU, whose runtime does not take 8-bit weights with float maths. Both
are compared with the original ONNX model on fixed inputs and the build fails if one differs.

Writes OUT/depth-v2s-280x210.tflite, OUT/depth-v2s-280x210-f16.tflite and
OUT/depth-model.json (sizes, sha256, sources).
CI only (workflow depth-model.yml); nothing here runs in the app.
"""
import argparse, hashlib, json, os, subprocess, sys, urllib.request

REPO = "onnx-community/depth-anything-v2-small"
REVISION = "4472b7362082ad9968fee890ca0f1e5aca36b93d"
ONNX_FILE = "onnx/model.onnx"
ONNX_SHA256 = "afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c"
UPSTREAM = "depth-anything/Depth-Anything-V2-Small"
UPSTREAM_REVISION = "03876f8651c73a60fe4c2c48294e09fcb6838fcf"
W, H = 280, 210
MEAN = [0.485, 0.456, 0.406]
STD = [0.229, 0.224, 0.225]
NAME = f"depth-v2s-{W}x{H}.tflite"
NAME_GPU = f"depth-v2s-{W}x{H}-f16.tflite"
# Synthetic inputs, 8-bit weights: about 0.995 (on camera views it is 0.9998). A broken conversion gives near 0.
MIN_CORR = 0.99


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def run(*cmd, cwd=None):
    print("+", " ".join(cmd), flush=True)
    subprocess.run(cmd, check=True, cwd=cwd)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default="build/depth")
    ap.add_argument("--out", default="dist/depth")
    a = ap.parse_args()
    os.makedirs(a.work, exist_ok=True)
    os.makedirs(a.out, exist_ok=True)
    import numpy as np

    src = os.path.join(a.work, "model.onnx")
    if not os.path.exists(src) or sha256(src) != ONNX_SHA256:
        url = f"https://huggingface.co/{REPO}/resolve/{REVISION}/{ONNX_FILE}"
        print("Downloading", url, flush=True)
        urllib.request.urlretrieve(url, src)
    got = sha256(src)
    if got != ONNX_SHA256:
        sys.exit(f"ONNX model sha256 {got} is not the pinned {ONNX_SHA256}")

    fixed = os.path.join(a.work, "fixed.onnx")
    run(sys.executable, "-m", "onnxsim", src, fixed, "--overwrite-input-shape", f"pixel_values:1,3,{H},{W}")

    # onnx2tf checks its output against sample pictures; give it fixed ones made here
    # (it would otherwise download them), in its own working folder.
    rng = np.random.default_rng(93)
    np.save(os.path.join(a.work, "calibration_image_sample_data_20x128x128x3_float32.npy"),
            rng.random((20, 128, 128, 3), dtype=np.float32))
    tf_out = os.path.abspath(os.path.join(a.work, "tf"))
    # -rtpo Erf: write GELU's erf with built-in operators, so the plain LiteRT runtime runs it
    # (no "select TensorFlow ops" library). -odrqt: 8-bit weights, float maths.
    run(sys.executable, "-m", "onnx2tf", "-i", os.path.abspath(fixed), "-o", tf_out, "-odrqt", "-n", "-rtpo", "Erf",
        cwd=os.path.abspath(a.work))
    dst = os.path.join(a.out, NAME)
    os.replace(os.path.join(tf_out, "fixed_dynamic_range_quant.tflite"), dst)
    dst_gpu = os.path.join(a.out, NAME_GPU)
    os.replace(os.path.join(tf_out, "fixed_float16.tflite"), dst_gpu)

    # The converted models must give the same depth as the original on fixed inputs.
    import onnxruntime as ort
    sess = ort.InferenceSession(src, providers=["CPUExecutionProvider"])
    corr = check(dst, sess, np)
    corr_gpu = check(dst_gpu, sess, np)
    print("Match with the ONNX model (correlation), 8-bit:", [round(c, 5) for c in corr], "16-bit:", [round(c, 5) for c in corr_gpu], flush=True)
    if min(corr) < MIN_CORR or min(corr_gpu) < MIN_CORR:
        sys.exit(f"converted model differs from the original (min correlation {min(corr + corr_gpu):.5f} < {MIN_CORR})")

    meta = {
        "format": 2,
        "file": NAME,
        "bytes": os.path.getsize(dst),
        "sha256": sha256(dst),
        "gpu_file": NAME_GPU,
        "gpu_bytes": os.path.getsize(dst_gpu),
        "gpu_sha256": sha256(dst_gpu),
        "input": {"width": W, "height": H, "layout": "NHWC", "type": "float32", "mean": MEAN, "std": STD},
        "output": {"width": W, "height": H, "meaning": "relative inverse depth (bigger is nearer), unknown scale and offset"},
        "model": "Depth Anything V2 Small",
        "licence": "Apache-2.0",
        "source": {"repo": REPO, "revision": REVISION, "file": ONNX_FILE, "sha256": ONNX_SHA256,
                   "upstream": UPSTREAM, "upstream_revision": UPSTREAM_REVISION},
        "check_correlation": [round(c, 6) for c in corr],
        "gpu_check_correlation": [round(c, 6) for c in corr_gpu],
    }
    with open(os.path.join(a.out, "depth-model.json"), "w") as f:
        json.dump(meta, f, indent=1)
    print(json.dumps(meta, indent=1))


def check(path, sess, np):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=path, num_threads=2)
    it.allocate_tensors()
    i = it.get_input_details()[0]
    o = it.get_output_details()[0]
    if list(i["shape"]) != [1, H, W, 3] or list(o["shape"]) != [1, H, W]:
        sys.exit(f"{path}: unexpected shapes {i['shape']} -> {o['shape']}")
    corr = []
    for k in range(4):
        # Smooth fields with an edge, so the model sees picture-like input.
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        img = np.stack([np.sin(xx / (17 + 5 * k)) * 0.5 + 0.5, (yy / H) ** (1 + k * 0.5), (xx > W * (0.3 + 0.1 * k)).astype(np.float32)], -1)
        x = ((img - np.array(MEAN, np.float32)) / np.array(STD, np.float32))[None].astype(np.float32)
        it.set_tensor(i["index"], x)
        it.invoke()
        y = it.get_tensor(o["index"]).ravel()
        r = sess.run(None, {"pixel_values": x.transpose(0, 3, 1, 2)})[0].ravel()
        corr.append(float(np.corrcoef(y, r)[0, 1]))
    return corr

if __name__ == "__main__":
    main()
