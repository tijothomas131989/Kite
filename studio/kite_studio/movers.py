"""Finds people, vehicles and animals, so the world is not built from them (D144).

A splat world is built as if nothing moves, so traffic turns into smears. The detector is
YOLOX-s (Apache-2.0) as published by the OpenCV model zoo, run by OpenCV. It is used here only,
never in the app. From one box it cannot be told that a vehicle stayed where it was, so all are left out
while the camera path is solved; those that turn out to have surely been parked are then shown
again (unhide), to be built from the pictures.
"""

import hashlib
import os
import urllib.request

import cv2
import numpy as np

MODEL_URL = (
    "https://huggingface.co/opencv/object_detection_yolox/resolve/"
    "78c368f74ce73ee28fc7a1be418a598c71b58b52/object_detection_yolox_2022nov.onnx"
)
MODEL_SHA256 = "c5c2d13e59ae883e6af3b45daea64af4833a4951c92d116ec270d9ddbe998063"

# Numbers in the COCO list the detector was trained on.
KINDS = {
    0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck",
    15: "cat", 16: "dog", 17: "horse", 18: "sheep", 19: "cow", 20: "elephant",
}

SIZE = 640
SURE = 0.3  # how sure the detector must be; a missed vehicle does more harm than a lost wall


def fetch(folder):
    """The model file, downloaded once and checked against the fingerprint above."""
    path = os.path.join(folder, "yolox_s.onnx")
    if not os.path.exists(path):
        os.makedirs(folder, exist_ok=True)
        urllib.request.urlretrieve(MODEL_URL, path + ".part")
        os.replace(path + ".part", path)
    with open(path, "rb") as f:
        found = hashlib.sha256(f.read()).hexdigest()
    if found != MODEL_SHA256:
        os.remove(path)
        raise RuntimeError("the downloaded detector is not the expected file; run again")
    return path


def decode(raw, scale):
    """The network's output as (x0, y0, x1, y1, score, kind) rows in the picture's pixels."""
    grids, strides = [], []
    for stride in (8, 16, 32):
        side = SIZE // stride
        x, y = np.meshgrid(np.arange(side), np.arange(side))
        grids.append(np.stack((x, y), 2).reshape(-1, 2))
        strides.append(np.full((side * side, 1), stride))
    grids, strides = np.concatenate(grids), np.concatenate(strides)
    centre = (raw[:, :2] + grids) * strides
    size = np.exp(raw[:, 2:4]) * strides
    scores = raw[:, 4:5] * raw[:, 5:]
    kind = scores.argmax(1)
    score = scores[np.arange(len(raw)), kind]
    keep = (score >= SURE) & np.isin(kind, list(KINDS))
    corner = (centre - size / 2)[keep]
    size, score, kind = size[keep], score[keep], kind[keep]
    if not len(score):
        return np.zeros((0, 6))
    boxes = np.concatenate([corner, size], 1)
    chosen = cv2.dnn.NMSBoxesBatched(boxes.tolist(), score.tolist(), kind.tolist(), SURE, 0.5)
    chosen = np.asarray(chosen).reshape(-1)
    out = np.concatenate([corner, corner + size, score[:, None], kind[:, None]], 1)[chosen]
    out[:, :4] /= scale
    return out


class Detector:
    def __init__(self, path):
        self.net = cv2.dnn.readNet(path)

    def __call__(self, bgr):
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        scale = SIZE / max(rgb.shape[:2])
        small = cv2.resize(rgb, (round(rgb.shape[1] * scale), round(rgb.shape[0] * scale)))
        canvas = np.full((SIZE, SIZE, 3), 114.0, np.float32)
        canvas[: small.shape[0], : small.shape[1]] = small
        self.net.setInput(canvas.transpose(2, 0, 1)[None])
        return decode(self.net.forward(self.net.getUnconnectedOutLayersNames())[0][0], scale)


def cover(shape, boxes):
    """True where a box hides the picture. A box is widened a little, and more below, where the
    thing's shadow and wheels are."""
    h, w = shape
    out = np.zeros((h, w), bool)
    for x0, y0, x1, y1 in (b[:4] for b in boxes):
        dx, dy = (x1 - x0), (y1 - y0)
        left, right = max(int(x0 - 0.06 * dx), 0), min(int(np.ceil(x1 + 0.06 * dx)), w)
        top, bottom = max(int(y0 - 0.04 * dy), 0), min(int(np.ceil(y1 + 0.12 * dy)), h)
        out[top:bottom, left:right] = True
    return out


def find(views, kept, detector, render, log=print, every=200, seen=None):
    """{(view name, frame number): True where something that can move is}, and the share of the
    usable picture that this takes away. seen(view, frame number, picture, boxes) is told of each
    picture with something in it."""
    hidden, taken, usable = {}, 0, 0
    total = len(views) * len(kept)
    log(f"looking for people, vehicles and animals in {total} pictures")
    done = 0
    for number, frame in kept:
        for view in views:
            picture = render(view, frame)
            boxes = detector(picture)
            if seen is not None and len(boxes):
                seen(view, number, picture, boxes)
            mask = cover(view.valid.shape, boxes)
            if mask.any():
                hidden[(view.name, number)] = mask
            taken += int((mask & view.valid).sum())
            usable += int(view.valid.sum())
            done += 1
            if done % every == 0:
                log(f"looked at {done} of {total} pictures")
    return hidden, taken / max(usable, 1)


def unhide(hidden, detections, shown):
    """hidden without the boxes that may be learned from after all. detections: {(view, frame):
    boxes}; shown: {(view, frame): set of (x0, y0, x1, y1)}. Whatever another box covers stays
    hidden."""
    out = dict(hidden)
    for key, which in shown.items():
        if key not in out:
            continue
        mask = cover(out[key].shape, [box for box in detections[key] if tuple(float(v) for v in box[:4]) not in which])
        if mask.any():
            out[key] = mask
        else:
            del out[key]
    return out


def usable(view, number, hidden):
    """Where a picture may be learned from."""
    mask = hidden.get((view.name, number))
    return view.valid if mask is None else view.valid & ~mask
