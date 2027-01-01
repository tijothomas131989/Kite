# Kite World: the 3D pipeline, to photorealistic Gaussian splats

Status: **building since 26 Dec 2026 (D140).** Built: the Stage 2 quality trial (`studio/`). First full result on a graphics card (27 Dec, after D141): road 24.3 dB (mark 24, met), whole 22.1 dB (mark 23), SSIM 0.77 (mark 0.80). Close to the video from where the car drove; smeared from other places. The marks are not reset yet.
It replaces `REALITY-PLAN.md` and `WORLD-PLAN.md`. `OWN-MODEL-PLAN.md` stays as the detail of Kite's own model.

## 1. The short picture

| | Live world | Photo world |
|---|---|---|
| When | while driving | after the drive |
| Made on | the car unit | a free online graphics card (section 4.3) |
| Looks like | cubes and boxes, the road, simple colour | photorealistic Gaussian splats |
| Seen on | the car unit | car unit (parked), phone, tablet, TV |

A **splat** is a tiny soft coloured blob. Millions of them, fitted until they reproduce the camera pictures, make a picture that looks like a photo and can be viewed from a new place.

**What cannot be done, so nobody expects it:**
- A photo world cannot be made while driving on this car unit (MT6768, Mali-G52). Making splats means adjusting millions of numbers thousands of times; it needs a far stronger graphics card.
- It looks real **near where the car drove and near camera height**. Far to the side, high above, or behind a wall the cameras never saw, there is nothing to show.
- The cameras give 640×360 a view, compressed. The result looks like good video, not like a DSLR photo.
- Moving people and vehicles are the hardest part and will be the last to look right.
- Whether these cameras can reach photorealism at all is **not yet proven**. Stage 2 proves it early, before the big work.

## 2. Locked

Everything built up to **build 466 (commit `0d9820a`)** is locked: dashboard, car care, maps, OBD, files, the current reality view. Only crash, security and privacy fixes, or changes the owner asks for. The new world is built apart and does not reuse the old view code by copying patches into it. It may use these, through a clear interface: the camera calibration (D134), movement from video, the offline map reader, the video decoder.

## 3. Foundations

### 3.1 The layers

```
 CAR UNIT                                   KITE STUDIO (online GPU)
 recordings ─► IMPORT ─► CHECK ─► POSE ──drive folder──► POSE REFINE ─► MASKS ─► SPLAT TRAIN ─► PACK
 (GPS, OBD)                       │                                                              │
                                  └─► BOXES ─► live world                                        │
                                                                                                 │
 VIEWER ◄────────────── WORLD LIBRARY ◄───────────────── .kite world file ◄──────────────────────┘
```

**Two files are the only connections.** The *drive folder* goes in, the *.kite world* comes out. No part reads another part's insides. That is what keeps it free of patchwork.

### 3.2 Modules

| Module | Language | Does | May depend on |
|---|---|---|---|
| `core/` | Rust | cube grid, boxes, splat reading, culling, sorting, geometry | nothing |
| `world/format` | Kotlin | drive folder and .kite manifest, version checks | nothing |
| `world/engine` | Kotlin + JNI | import, check, pose, boxes, the job queue | format, core |
| `world/view` | Kotlin, OpenGL ES 3.1 | renderer, world screens | format, core |
| `app` | Kotlin, Compose | only joins them: navigation and wiring | all of the above |
| `studio/` | Python | the making of photo worlds | the format spec |

The build system refuses a dependency that is not in this table. `world/view` cannot call `world/engine`: they meet only through files.

### 3.3 One set of units

- World: metres; x east, y north, z up; origin at the start of the drive, with its GPS place kept.
- Car: x forward, y left, z up; origin on the ground at the middle of the car.
- Time: nanoseconds on one clock; every video frame and sensor reading is stamped with it.
- Camera: one fisheye model and one calibration file per car.

Written once in `docs/WORLD-FORMAT.md`; conversions exist in one place only.

### 3.4 The drive folder (input)

| File | Holds |
|---|---|
| `drive.json` | format version, car, date, list of files |
| `video/*.mp4` | the original recordings, untouched |
| `sensors.csv` | GPS, OBD speed, compass, if recorded (today's car unit files have none) |
| `calibration.json` | the four cameras |
| `poses.bin`, `boxes.bin` | added by the engine |

### 3.5 The .kite world (output)

A zip file that can be read piece by piece:

| Part | Holds |
|---|---|
| `manifest.json` | version, place, size, what is inside, quality numbers |
| `path.bin` | where the car was at each moment |
| `still/x_y_level.splat` | the fixed world in 10 m squares, each at 3 levels of detail |
| `moving/n.splat`, `n.path` | each moving thing apart: its shape and its path |
| `sky.splat` | the sky |
| `boxes.bin`, `names.json` | what is where |

About 20 bytes a splat (packed place, size, turn, colour), so a million splats is about 20 MB. A newer viewer reads older files; an older viewer says "update Kite" instead of guessing.

### 3.6 Jobs: how work flows and fails

Every piece of work is a job with a visible state: `waiting → running → done` or `failed (reason)`.
- Each stage writes to its own folder, with the version and a fingerprint of its inputs.
- A stopped job continues where it was. A stage runs again only if its inputs or its code changed.
- Failure says what was wrong in plain words and keeps the earlier stages.
- Every stage logs to the same log, which goes into the report export.

## 4. Backend

### 4.1 On the car unit (`world/engine`, `core/`)

| Part | Work |
|---|---|
| Import | copy recordings into a drive folder |
| Check | frames readable, four views in place, sharpness, lens dirt, length |
| Pose | the car's path from video, then OBD speed and GPS when present |
| Boxes | filled cubes and boxes (`OWN-MODEL-PLAN.md`), first by geometry, later by Kite's model |
| Library | list of drives and worlds, space used, delete |

### 4.2 Kite Studio (`studio/`, one command)

| Step | Work |
|---|---|
| 1 Read | check the drive folder, cut out frames where the car moved enough |
| 2 Pose refine | exact camera places, the four cameras held together as one rig (COLMAP) |
| 3 Masks | remove our own car, moving things, sky |
| 4 Start points | points from several positions; a flat road surface from the calibration |
| 5 Train | fit the splats (gsplat), road splats kept flat, each camera's brightness learned |
| 6 Moving things | each one fitted apart, along its own path |
| 7 Pack | squares, levels of detail, the .kite file |
| 8 Report | held-out pictures side by side with the real ones, and the numbers |

One pretrained model is used, in Studio only (D144): a detector that finds people, vehicles and animals so the still world is not built from them. No other. The loss uses only pixel differences (no borrowed "perception" network), and start points come from geometry (not from a depth model).

### 4.3 Where Studio runs

The owner has no computer with an NVIDIA card (26 Dec 2026).

| Way | Cost | Where the video goes | Judgement |
|---|---|---|---|
| **Kaggle notebook** (online, two T4 cards) | free; third-party guides report about 30 hours a week, after phone verification | to Kaggle (Google), as a private dataset | **proposed**; needs the owner's yes |
| Any computer with AMD, Intel or Apple graphics, using Brush instead of gsplat | free | stays on that computer | if someone has one; slower, not yet tried |
| No graphics card at all | free | stays | about 100 times slower (OpenSplat's figure); a tiny trial only, not a product |
| Rented cloud card | paid by the hour | to the company | only if the free one is not enough |

Kaggle works from a phone browser: open the notebook, add the drive folder, press Run all, download the `.kite` file. Studio is written as ordinary scripts with the notebook only calling them, so it can move to another machine without change.

## 5. Frontend

### 5.1 Screens and routes

The app keeps its one router (`Screens.kt`); these routes are added to it:

```
Files ─► worlds                     library: drives and worlds, state, size
            └─► drive/{id}          check results; Make boxes; Send to computer; Bring back world
                    ├─► job/{id}    progress and log
                    └─► world/{id}  the viewer
                            └─► world/{id}/layers
```

Back always goes one step up. A route that no longer exists (deleted drive) goes to the library with a note.

### 5.2 The viewer

| Mode | What it does |
|---|---|
| Follow | behind and a little above our car, moving through the drive |
| Look | from the car, turn any way |
| Free | move the camera, kept inside the zone where the world looks real |
| Compare | the real video beside the world, same moment |

Controls: play, pause, timeline, speed. Layers: boxes, names, map beyond the splats. Unseen places are shown as plain ground and sky, never invented. Big buttons for the car screen; the viewer is for a parked car or a passenger (rule 4).

### 5.3 The splat renderer

- OpenGL ES 3.1, written for Kite, no third-party 3D engine.
- Loads only squares near the camera; picks the level of detail by distance.
- Sorts splats by distance off the drawing thread, into buffers made once (no per-frame allocation).
- Lowers resolution, then splat count, when frames get slow. Stays under a fixed memory limit.
- The car is a simple 3D car in the chosen colour.

## 6. Every element

| Element | How it becomes splats | Stage | Passes when |
|---|---|---|---|
| Road, markings, kerbs, potholes | flat splats on the fitted road | 5a | lines straight, no seams between cameras |
| Walls, gates, fences | still splats, depth from several positions | 5b | upright, no stretching |
| Buildings | same; above the cameras' view, the map's outline in plain colour | 5c | the seen part looks real; the unseen part is clearly plain |
| Trees, plants, poles, signs | still splats, finer where thin | 5d | no floating blobs near the road |
| Overhead wires | likely lost at this resolution | 5d | reported, not promised |
| Sky | a dome from the sky pixels | 5e | no holes, no smears on roofs and trees |
| Parked vehicles | still splats | 5f | recognisably the same vehicle |
| Moving vehicles, two-wheelers | fitted apart along their path; the unseen side stays unfinished | 6a | no ghosts left on the road; the thing moves as one |
| People, animals | hardest: a simple soft figure first, better later | 6b | present and in the right place; never missing while near |
| Far hills and buildings | the offline map, not splats | 5e | lines up with the splats |

Until stage 6, Studio shows moving and parked things as plain solid shapes of their real size (D188).

**"Photorealistic" is measured, not felt.** Every 8th frame is kept away from training; the world is drawn from that camera's place and compared. Also: drive one stretch twice, build from the first, compare with the second (the honest test of new viewpoints).

Proposed marks, to be reset after Stage 2 shows what is possible: road PSNR 24 dB or more; whole still world 23 dB or more; structural match (SSIM) 0.80 or more; and the owner's eye test, side by side, with no holes or floating blobs within 3 m of the path. (PSNR: a number for how close two pictures are; higher is closer.)

## 7. Stages

Each stage has a gate. The next does not start until it passes.

| Stage | Builds | Gate | Needs |
|---|---|---|---|
| **0 Foundations** | modules, the two file formats, routes with empty screens, job queue, test fixtures, CI checks | CI green; a made-up drive goes in and an empty world comes out, through every layer | nothing |
| **1 Viewer** | splat renderer with a test scene Kite generates itself | on the car unit, 200,000 splats at 1280×720 and 20 frames a second (measured, then the budget is fixed) | helper installs a test build |
| **2 Proof of quality** | a rough studio run on the existing clip (already public), then one new slow drive | held-out pictures look like the video; the marks in section 6 are reset to what is real | online GPU, one recording |
| **3 Import and pose** | import, check, path, calibration check, send and bring back | path error under 2% of distance; a .kite world makes the round trip | recordings |
| **4 Boxes** | cubes and boxes by geometry; live world screen | `OWN-MODEL-PLAN.md` step 1 marks | the tape-measured scene |
| **5 Still world** | 5a road → 5b walls → 5c buildings → 5d trees and poles → 5e sky and far → 5f parked vehicles | section 6, one element at a time | online GPU, drives |
| **6 Moving things** | 6a vehicles → 6b people and animals | section 6 | online GPU, drives |
| **7 Own model** | Kite's model and self-learning (`OWN-MODEL-PLAN.md` steps 2–6) | beats geometry on unseen roads | about 2 hours of drives |
| **8 Finished product** | one press to process, long drives, TV, blur for sharing, storage limits | a 10-minute drive from recording to viewing with no manual fix | field tests |
| **9 Better live world** | the live view takes surfaces and colour from the model | 20 frames a second on the car unit, no heat stop | |

Why Stage 2 is so early: it is a throw-away trial that answers the biggest question (are these cameras good enough?) before months of work rest on it. If they are not, the choices are: better cameras on the car (a phone or action camera as a fifth source), a smaller promise, or stop at boxes and simple surfaces.

Why boxes (4) come before the photo world (5): the owner asked for that order, and the boxes are also what removes moving things from the splat training.

## 8. Strong and stable: the rules

1. New code enters only through the module table in 3.2. No copying old view code and patching it.
2. Formats are versioned and specified first. Python writes and Rust reads the same sample files in CI.
3. Every stage has tests with fixed sample data, including broken input (cut video, missing file, wrong version).
4. A stage that is not through its gate stays behind a switch in the field-test build.
5. Budgets are tests: memory, frames a second, file size. CI fails if they slip.
6. Picture tests: the renderer draws fixed scenes in CI and compares them.
7. No silent failure: every error reaches the screen and the log.
8. In Stage 0 also fix two faults of today's CI crash test: it says "ok" when the app has frozen, and a slow memory build-up in long random use is not yet explained.
9. Offline, no accounts, no analytics. New libraries only after the licence check.

## 9. Tools and licences (checked 26 Dec 2026)

| Tool | For | Licence |
|---|---|---|
| gsplat | splat training, Studio only | Apache-2.0 |
| Brush | splat training without NVIDIA, if used | Apache-2.0 |
| COLMAP | camera places, Studio only | BSD (its parts are licensed separately; check the build) |
| fused-ssim | training loss | MIT |
| original Inria gaussian-splatting | **not used** | non-commercial only |

Each goes into `LICENCES-AND-LEGAL.md` when first used.

## 10. What is needed from the owner

1. **A yes or no to Kaggle** (section 4.3), and then a Kaggle account. Without any graphics card, Stages 0, 1, 3 and 4 can still be built, but no photo world.
2. Recordings from the helper: the tape-measured scene and the drives in `OWN-MODEL-PLAN.md` section 7, plus **one slow drive (10–20 km/h) along a short street, then the same street again**.
3. Test builds tried on the car unit at the Stage 1 and 4 gates.

The repository is public: recordings, drive folders and worlds stay out of it. Worlds are not shared from the app until faces and number plates can be blurred (rule 5).

## 11. Risks

| Risk | Found at | Then |
|---|---|---|
| Cameras too soft or too low for photorealism | Stage 2 | better camera as extra source, or a smaller promise |
| Car unit too weak to draw splats | Stage 1 | fewer splats and lower resolution there; full view on phone and TV |
| Camera places wrong (little texture, many moving things) | Stage 3 | OBD speed and GPS; Kite's own recorder with sensors |
| The four cameras differ in exposure and timing | Stage 2 | learn each camera's brightness; calibrate again with a printed board |
| Moving things leave ghosts | Stage 6 | hide them rather than show them wrong |
| Free GPU limits change, or a run is cut off | Stage 2 | training saves as it goes and continues; short drives first; move to another machine |
| Faces and plates leave the owner's hands with Kaggle | Stage 2 | private dataset, delete after the run; the owner decides for each drive |
