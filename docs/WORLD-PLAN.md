# Kite world from the car's 360° cameras: plan

**Replaced by `WORLD3D-PLAN.md` (D139, 26 Dec 2026).** Kept as history.

Status: **plan, 18 Dec 2026** (owner request, from a still of the car unit's 360° camera). Nothing here is built yet. Per `CLAUDE.md`, 3D and on-device ML wait until the owner has reviewed the field report; this plan says what to build, in which order, and what the helper must do. It follows the product order R1 Recorder → R2 Desktop replay → R3 Calibration → R6 World track → R7 Live 3D.

## 0. Already on Home: the map-based world view (D76)

Before any camera work, Home on tablets, car units and TV shows a basic 3D chase view built only from the
offline map: roads with lane marks, buildings from their outlines, roadside trees, the car in its colour and
blue arrows along the lane (`domain/usecase/WorldScene.kt`, painted by `ui/WorldView.kt`). It is the "far
world" of section 2 in its simplest form. The camera steps below add the real road surface and the near
world on top of it later.

Since D77 the view is drawn on the GPU (OpenGL ES 3): sunlight and shadows, sky and haze, materials painted by shaders (`app/src/main/assets/world/`), the mesh from `domain/usecase/WorldGeometry.kt`. The Canvas view stays as the fallback. Camera pictures will later replace the painted surfaces near the car (W3–W5).

## 1. What the camera gives us (still of 18 Dec, camera id 2, MT6768 car unit)

| Fact | Value | What it means |
|---|---|---|
| Picture | 960 × 1280, one camera id | The 360° system joins its four outside cameras into one picture. Kite cannot open them one by one. |
| Layout | 2 × 2, seams at 50% / 50% (detected by `QuadLayout`, fixed 18 Dec) | Each view is 480 × 640. |
| Each view | fisheye, about 180°, turned 90° | Cameras sit sideways in the picture; each must be turned upright and undistorted. |
| Top left, bottom left | car body with the orange side marker | The two mirror cameras (left and right side), looking down. |
| Top right, bottom right | ground, steps, garden; bumper curve at the edge | Front and rear cameras. Which is which: the helper confirms (step W2). |
| Quality | daylight good, small sensor, ~0.5 MP per view | Good for the ground 0–8 m around the car; poor for anything far. |
| Other cameras | id 0 (single view), id 1 (opens, no picture) | id 0 is likely the reversing or dash camera. |

So the cameras are made for a parking view: they see the ground and close objects very well, and the far world poorly. **The near world (road surface, kerbs, walls, parked cars, people within ~8 m) comes from the cameras; the far world (roads, buildings, hills) comes from the offline map Kite already has** (OpenStreetMap, ground height, Sentinel-2 pictures).

## 2. The pipeline

```
 quad frame ─► split + turn ─► undistort (fisheye model) ─► ground view (bird's-eye) ─┐
     │                                                                                 ├─► world track (.kite)
     └─► time stamp ◄─ OBD speed, GPS, compass, motion sensors ─► car path (pose) ─────┤      │
                                                                  depth near the car ──┘      ▼
                                              offline map tiles (far world) ─────────► 3D player / live dash
```

| Step | What | Where it runs | Built from |
|---|---|---|---|
| W0 | Split the 2×2 picture, turn each view upright, name it (Front, Rear, Left, Right) | tablet | `QuadLayout` (done), naming UI (done, "view 1 named Front") |
| W1 | **Record** the quad stream as one H.264 video, untouched, plus every sensor on the same clock | tablet (R1) | hardware H.264 encoder (report: present), `SessionLog` |
| W2 | **Calibrate** each camera: lens (intrinsics) and where it sits on the car (extrinsics) | tablet captures, desktop/CI solves (R3) | printed board, car size from the catalogue |
| W3 | **Ground view**: the four views projected onto the ground and blended: Kite's own 360° top view | tablet (GPU lookup table) | W2 |
| W4 | **Car path**: where the car is and how it turns, every frame | tablet | OBD speed, GPS, compass, Rust car motion (M5a), plus image motion from W3 |
| W5 | **Near-field 3D**: road surface laid along the path; objects above the ground (walls, kerbs, cars) as depth | desktop first (R2), tablet later | W3 + W4; motion stereo; Depth Anything V2 Small (Apache-2.0) |
| W6 | **World track `.kite`**: path, ground textures, near objects, sensor channels, placed on the offline map | desktop, later tablet | W4, W5, map tiles |
| W7 | **Player**: replay in 3D with a free camera (phone, TV); live 3D dashboard on the tablet | phone/TV (R5), tablet (R7) | Rust core + Filament |

### W1 Recorder: record first, process later
- One 1280 × 960 H.264 stream at the camera's own frame rate, about 4 Mbit/s: about 1.8 GB per hour of driving. Hardware encoder, so the tablet stays cool (stress test numbers will confirm).
- Every frame's time stamp, plus OBD speed and RPM, GPS, compass and motion sensors on the same clock (`SystemClock.elapsedRealtimeNanos`).
- Nothing is changed in the video: calibration and 3D can be redone later on old trips.

### W2 Calibration (one time per car, parked, 15 minutes, done by the helper)
1. **Which view is which**: the helper stands in front of the car; Kite shows the four views and asks "tap the view you appear in". Then behind, left and right.
2. **Lens (intrinsics)**: print one A3 chessboard (Kite makes the PDF). The helper walks it slowly around each camera; Kite keeps about 20 sharp frames per camera where it finds the board. The fisheye model (Kannala–Brandt, 4 numbers, as in OpenCV's fisheye module, Apache-2.0) is solved in CI from those frames, so the tablet needs no new library at first.
3. **Position on the car (extrinsics)**: four boards flat on the ground at marked spots around the parked car (distances from the car's size in the catalogue: WagonR 3655 × 1620 mm). Each camera's height, tilt and direction follow from the board corners.
4. **Check**: the ground view (W3) must join across the seams: a straight line on the ground stays straight, within 5 cm. Kite shows it; the helper confirms with a photo.
5. Saved as `calibration.json` in the car profile and in backups.

### W3 Ground view (the first thing the owner will see)
- For every pixel of a top-view picture (for example 8 × 8 m around the car at 1 cm), a lookup table says which camera pixel to take. Made once from W2; per frame it is one table lookup on the GPU, so it is cheap on the 4 GB tablet.
- Where two cameras overlap, blend by angle; the car itself is drawn as a model in the middle.
- Result: a replayable 360° top view, like the head unit's, but recorded and Kite's own.

### W4 Car path
- Speed from OBD (or GPS), turning from the compass and gyro, position from GPS; the Rust car-motion model (M5a) already joins these.
- Image motion: two following ground views are compared (phase correlation): that gives a precise small shift and turn, better than GPS at walking speed and in car parks.
- Output: the car's position and heading for every frame, in metres on the map.

### W5 Near-field 3D
- **Road surface**: ground views laid down along the path become one long textured strip ("the carpet"): lanes, kerbs, speed bumps, potholes, exactly where they were.
- **Things above the ground**: when the car moves, the same object is seen from two places; with the known path this gives its distance (motion stereo, plane sweep over the four cameras). Depth Anything V2 Small (Apache-2.0; Base, Large and Giant are non-commercial and not allowed) fills in where motion stereo has too little texture; its relative depth is made metric with the known ground plane.
- Result: a coarse 3D grid around the path (voxels or a light mesh), coloured from the cameras. Desktop/CI first; on the tablet only if the stress test says it can.
- Privacy: faces and number plates are blurred before anything is saved in a world track (rule 5).

### W6 World track (`.kite`) and W7 player
- A `.kite` file holds: the path, the ground strip as image tiles, the near 3D objects, sensor channels, and links to the map tiles it sits on.
- The far world comes from the offline map tiles: roads, buildings raised to a typical height, ground height and Sentinel-2 pictures. Near the path, the camera world replaces the map.
- Player: free camera on phone and TV; live 3D dashboard on the tablet (R7), drawn by the Rust core with Filament.

## 2b. The owner's workflow (18 Dec) and how it maps to the plan

Owner's idea: split the one picture into the 4 cameras, improve each (upscale, light, colour grading), split each again into 4 (16 visuals), keep a visual memory by car speed, and build the 3D world from it. All five parts are possible; two are adjusted so the 3D stays correct:

| Owner's step | Kept as | Why the adjustment |
|---|---|---|
| Split into 4 cameras | W0: cut each view and turn it upright, named Front, Rear, Left, Right | none |
| Upscale, light, colour grading | **Colour and brightness matching** between cameras in their overlaps (gain compensation) before anything else. **Upscaling only for display**, at the very end | Each camera sets its own exposure; matching is needed for a clean seam. AI upscaling invents detail that differs from frame to frame and misleads the 3D matching, so geometry uses the original pixels |
| Split each into 4 more (16 visuals) | **4 virtual straight-lens views per camera**, each looking a different way (down, ahead-left, ahead-right, side), computed from the fisheye model of W2: 16 views | Cutting a fisheye into quarters keeps its bending; depth models and stereo need straight-lens views |
| Visual memory by car speed | **Keyframe every 0.5 m driven** (OBD speed × time, GPS as fallback); none while stopped. Each keyframe: the 16 views + the car's position and heading (W4) | Distance, not time, gives the stereo baseline and keeps memory small (no growth at a standstill) |
| Generate the 3D world | W5–W6: distance from motion between keyframes, Depth Anything V2 Small to fill gaps, fused along the path, coloured from the matched views; far world from the map | none |

On the tablet while driving: split, colour matching, keyframes (cheap). The 3D build: desktop first, later the tablet while parked and charging.

## 3. Honest limits

- The cameras see well only about 8 m around the car, and look down. The world is **exact near the car and on the road**, and **from the map further away**. It will not be a photo-real city.
- Night, rain and glare reduce quality; the report will show it.
- Moving things (other cars, people) leave ghosts in the carpet; they are removed by comparing frames over time (later).
- Each car unit packs its cameras its own way; the layout check and calibration handle this per car.

## 4. First steps, in order (each a small change with CI tests on fixed sample pictures)

| # | Step | Gate |
|---|---|---|
| 1 | Layout check reads the 2×2 picture correctly | **Done 18 Dec** (`QuadLayout`, test from this picture's numbers) |
| 2 | Still test saves each view separately, turned upright, with its name; colour and brightness of the four compared in the report | R0 Probe, may start now |
| 3 | 30-second test recording of the quad stream with sensors, in the field-test build | R1, needs the owner's go |
| 4 | Calibration capture screens (view naming, chessboard frames) and the CI solver | R3, after the field report review |
| 5 | Ground view on the tablet | after 4 |
| 6 | Car path from OBD + GPS + image motion | after 5 |
| 7 | Desktop replay of a trip as a 3D carpet on the map | R2, after 6 |
| 8 | Depth near the car, `.kite` world track, players | R5–R7 |

Every library or model is checked with the licence-check skill before use (OpenCV Apache-2.0, Depth Anything V2 Small Apache-2.0, Filament Apache-2.0).
