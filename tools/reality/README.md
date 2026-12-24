# Photoreal reality view: prototype (D88)

Python (numpy and Pillow only) prototype of the live photoreal 3D view, made from the
360 quad clip in `dev-assets/footage/`. Nothing here goes into the app; the app port is a
GPU shader that does the same maths.

| File | What it does |
|------|--------------|
| `fit.py` | Fits the fisheye circle (centre and radius) in each quarter of the 2×2 frame. |
| `split16.py` | Splits one quad frame into 16 flat (pinhole) views, 4 per camera. |
| `calib.py` | Fits each camera's tilt, turn, roll and height so overlapping cameras agree on the ground (D89). Needs scipy. |
| `rig.py` | The rig: lens of each camera, where it sits on the car and how it is tilted. Projects a 3D point to a pixel. |
| `mask.py` | Finds the pixels that never change while driving (our own car body), so they are not painted on the road. |
| `drone.py` | Drone camera: every screen pixel is a ray hitting a bowl (ground near the car, a wall further out), painted from the best camera. |
| `world.py` | Memory world: lays the ground seen so far into a mosaic, using the footage motion track, then renders the drone video. |
| `depth.py` | Depth Anything V2 Small (ONNX) on flat views of each fisheye, and the road-line fit that makes its depth metric (D93, V3.0). Model path in `KITE_DEPTH_ONNX`. |
| `kworld.py` | The app's world builder (`WorldBuilder`, `WorldGrid`, `KeyPicker`, `SplatBuilder`, `SplatCloud`) in Python: builds a clip's measured world into `<clip>/world.bin` and its splats into `<clip>/splats.bin` for the shader harness (D93, D95). Depth pictures are cached in `<clip>/depthcache/`; `SPLATS_ONLY=1` then rebuilds only the splats in about a minute, `ONLY_KEYS=40` keeps one key moment, `KVOXEL` (fusion cell, default 0.08 m), `KWMIN` (surface weight, default 2) and `KSEEN` (moments that must see a cell, default 2) try other settings; `KPEAK=1` prints the blocks the app's 10 m working set needs at its fullest (D97). |
| `Track.kt` | Runs the app's own `FootageMotion` over the clip and writes `track.csv`. |

Run everything: `tools/reality/run.sh /tmp/kite-reality` (about 5 minutes).

## Shader harness (D90, D92)

`gl/` runs the app's own reality shaders (taken from `RealityGl.kt`) in headless Chromium WebGL2 on clip frames, mirroring `RealityThread`'s passes.

- `python3 tools/reality/gl/glcheck.py`: compile every shader with glslangValidator.
- `python3 tools/reality/gl/prep.py`: export them to `gl/shaders.json` (not committed).
- From a work folder holding `gl/` (a copy or link of this folder) and `<clip>/frames/f0001.jpg…`, `<clip>/track.csv` (from `Track.kt`) and `<clip>/mask.png` (640×360 car mask): `node gl/run.js out <clip> <seconds,…> [orbits,…] [warm-up s]`. With `WORLD=1` it also loads `<clip>/world.bin` (from `kworld.py`) as the measured world, and with `SPLATS=1` `<clip>/splats.bin`, drawn as the app draws its splats.

Keep `gl/page.js` in step with `RealityThread` when a pass changes.

Harness switches (`gl/run.js`): `OCCL=0` renders without the occlusion map (D100), `OCCLSHOW=1` draws the map itself (near = bright) over the faint camera frame.

`colour_eval.py <clip> <splats.bin> [step]` (D101): how true the splats' stored colours are, against the camera pixels where a camera sees them clearly; `FLOOR=1` also prints the floor (a camera now against a step later).
