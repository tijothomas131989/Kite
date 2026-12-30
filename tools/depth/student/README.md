# Kite's own small depth model (D107)

Depth Anything V2 Small (Apache-2.0) takes about 0.53 s a view on the car unit's Helio G85, far
too slow to build the 3D world as a video plays (D106). This folder teaches a much smaller network
to give the same depth on views of the car's own cameras (distillation): about 17 times less work
a view (one x86 core in LiteRT: 6.8 ms against 116 ms).

- `student.py`: the network. MobileNetV2 (width 0.5, Keras ImageNet weights, Apache-2.0) and a light
  decoder with skips. In: one 256 × 192 view, RGB scaled to −1..1. Out: 256 × 192 relative inverse
  depth (bigger is nearer; the app finds scale and offset from the road, as before).
- `gen.py`: training views. Random flat views (any camera, turned −65°..65°, tilted ±8°, half
  mirrored) of the 360 frames; the teacher (`depth-v2s-280x210.tflite` from the release "models")
  gives each its depth. `FIXED=1` makes the app's own 12 views of every 8th frame, for testing.
- `train.py`: scale-and-shift invariant L1 and gradient matching on the valid pixels (not our car
  or outside the lens), colour, light and noise changes for day and night. Cosine learning rate.
- `export.py`: to LiteRT (float32, and an 8-bit try) and checks against the Keras model and the
  teacher on the held-out clip.

## How the shipped file was made

```
# frames: ffmpeg -i <clip>.mp4 -q:v 2 <clip>/frames/f%04d.jpg   (1280x720, 2x2 fisheyes)
TEACHER=depth-v2s-280x210.tflite python gen.py train.npz 14000 7 clipa,clipc
FIXED=1 TEACHER=depth-v2s-280x210.tflite python gen.py test_b.npz 0 1 clipb
python train.py s50 0.5 14 train.npz test_b.npz
python export.py s50.keras kite-depth-s50-256x192 train.npz test_b.npz
```

Clips: A is `dev-assets/footage/360-quad-19s.mp4`; B and C are two more ~20 s clips from the same
car (the owner's, not in the repository). B is never trained on: it is the test. Python 3.12 with
`../requirements.txt` and pillow. CPU training, about 10 minutes a pass of 14,000 views on 4 cores.

The float32 result is the app's `app/src/main/assets/depth/kite-depth-s50-256x192.tflite`;
`DepthModelFileTest` checks it against `app/depth-model.sha256`. `kite-depth-model.json` lists its
checks. The teacher file comes from the Release "models" (workflow "Depth model").
