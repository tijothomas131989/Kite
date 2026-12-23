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
| `Track.kt` | Runs the app's own `FootageMotion` over the clip and writes `track.csv`. |

Run everything: `tools/reality/run.sh /tmp/kite-reality` (about 5 minutes).
