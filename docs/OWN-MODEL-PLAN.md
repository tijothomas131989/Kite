# Kite's own model: filled space first, then names

Status: **detailed plan, 26 Dec 2026. Nothing here is built.**
The whole 3D pipeline around it is `WORLD3D-PLAN.md`.
Owner's request: no outside model; a new model of Kite's own that learns by itself; first a cube or box for each thing the cameras see, standing where it is; only when that works exactly, roads, buildings and trees; then vehicles and people.

## 1. What we take from the video

*The 3D World Inside Teslas That Their Screens Didn't Show* (Lore Behind Tech, <https://youtu.be/SJ04eLIfl90>), from the owner's written summary of it. Its story: the screen drew a freight train as a line of buses, because it could only pick from a shelf of ready-made shapes, while the model inside held a map of filled space.

| From the video | Take it? | In Kite |
|---|---|---|
| **The shelf and the brush** (00:42): ready-made models fail on anything not on the shelf | Yes, as a warning | Draw filled space. Use a car or person shape only when the name is sure and the shape fits the cubes |
| **Virtual common camera** (02:58): every picture is straightened into one ideal camera before the model | Yes | All four fisheye views become the same flat camera first (calibration exists, D134). One small network serves all four, and any other car |
| **One picture of the world from all cameras** (02:58) | Yes | The model answers in car-centred cubes, not picture by picture, so one car seen by two cameras is one box |
| **Memory in time and in distance** (04:11): remember behind a truck (time), remember while waiting at a signal (distance) | Yes, both | Cubes are kept by seconds and, separately, by metres driven. Waiting at a signal forgets nothing |
| **Space as a chance** (05:38): each cube has a chance of being filled, a meaning, and a movement | Yes, the heart of it | Sections 3 and 4 |
| **The bending bus** (08:40): one stiff box cannot hold a bending bus, cubes can | Yes | Autos, handcarts, cows, loaded two-wheelers stay right even without a name. A box is only a summary of its cubes |
| **Hidden areas and "ghost" cars** (05:38) | Half | Show unseen space as unseen (shaded). Never draw imagined cars |
| **The painter** (06:58): a second, very large network invents the screen picture | **No** | The video reports vanished poles, phantom cars and lag. Kite draws only what its data supports |
| Raw 12-bit light, 8 cameras, a driving chip, millions of clips | No | We have one ready 2×2 video (640×360 a view), a budget tablet (MT6768) and hours, not years, of video |

Not in the video description but in Tesla's AI Day talks: **labels made from whole drives by computer, not by hand.** That is our self-learning (section 5).

## 2. Where Kite is today

| Have | In this plan |
|---|---|
| Four fisheye cameras in one 2×2 video, 1280×720, 25 frames/s, calibrated | the input |
| Car movement read from the video (`FootageMotion`), rough | first source of movement; OBD speed and GPS later |
| `StandingFinder` | replaced by step 1 |
| Depth model (D107): learned from Depth Anything V2 Small, started from pretrained MobileNetV2 weights | **not "own"**. Stays until step 3 beats it, then removed |
| Offline map (roads, buildings, ground height) | a free teacher for roads and buildings |
| No time, speed or place printed on the car unit's recordings | step 1 works from the picture alone |

## 3. The design

```
2×2 video ─► 4 flat virtual views ─► evidence this moment ─► cube grid with memory ─► boxes ─► names ─► screen
                                      (geometry, later          ▲
                                       Kite's own model)     car movement
```

**The cube grid.** 12 m to every side of the car, 2.5 m high, cubes of 25 cm: 96 × 96 × 10, about 92,000 cubes. Each holds: chance filled, movement (speed and direction), when and from how far it was last seen, height and colour. About 1 MB in all. It slides along as the car moves. The range widens only if the marked tests show the distances are good further out.

**Memory rules.** A cube seen again gets surer. A moving cube fades in about 2 seconds after it was last seen. A still cube stays until the car is 30 m past it, however long that takes. A cube seen to be empty is cleared at once.

**Boxes.** Touching filled cubes become one box: place, width, length, height, heading, speed. It keeps its number while it is in view.

**Screen.** Still things grey, moving things coloured with an arrow, unseen ground shaded. A name appears only when sure. Nothing asks for the driver's attention (rule 4).

## 4. Steps

Each step starts only when the one before passes. Pass marks are proposals; the owner may change them.

### Step 0. Recordings and a measured test (helper)
- About ten short clips (list in section 7) and one **tape-measured scene**: things at known places around the parked car. The measured scene is the exam: it needs no hand marking and is never used for learning.
- I mark about 100 further frames from the pictures; the owner checks a sample.
- **Pass:** every clip opens; the measured places are written down.

### Step 1. Cubes and boxes by geometry (no network)
Built and measured on the computer first, then shown in the test app as a "Boxes" view.

| Way of seeing | Finds | When |
|---|---|---|
| Road check: slide the last picture along the ground by the car's movement; what does not fit is standing | walls, parked vehicles, poles | car moving |
| Follow points over several frames and work out their place from two positions | distance and height | car moving |
| Two cameras at a corner see the same thing from two places | near things | any time |
| Difference between frames | people, vehicles, animals | car standing |

- **Pass:** 9 of 10 things within 8 m found; place off by under 0.5 m at 3 m and 1 m at 8 m; a standing thing's box does not jump more than 0.3 m; under 1 false box a moment; day clips.
- **If it does not pass:** say which of the four ways fails and why, before any network is made.

### Step 2. The hindsight teacher (computer only)
After a drive, the computer goes through the whole recording forwards and backwards and builds the best cube grid for every moment, using what came later.
- **Pass:** on the measured scene and marked frames, clearly better than step 1 (at least a third less error). Otherwise there is nothing to learn from it.

### Step 3. Kite's own model
- Starts from random numbers. No pretrained weights, no outside teacher.
- In: the four flat views. Out: for each patch of ground, the chance it is filled, how high, and how it moves.
- Learns from: the hindsight teacher; the rule that the next picture must follow from this one and the car's movement; where the car later drove was empty.
- About a million numbers, small enough for the tablet.
- **Pass:** beats step 1 on the exam and on roads it never saw; 5 or more answers a second on the tablet; delay under 0.3 s. Then the depth model (D107) is removed.

### Step 4. The fixed world
In this order, one at a time:

| Part | Learns from | Pass |
|---|---|---|
| Road surface and edges | where the car drove, the map | edge within 0.3 m up to 8 m |
| Walls, gates, kerbs | step 3's still cubes, taps | 8 of 10 right |
| Buildings | the map's outlines laid over the drive (needs GPS), taps | 8 of 10 |
| Trees and poles | shape of the cubes, taps | 8 of 10 |

### Step 5. Moving things
Two-wheeler, auto, car, bus or truck, person, animal: box with heading and speed, name when sure, plain cubes otherwise.
- Names learn from size, movement and taps: a few hundred taps for each name.
- **Pass:** 9 of 10 near ones found; 8 of 10 named right; a person is never dropped while in view and within 5 m.

### Step 6. Keeps improving
The app keeps the moments it was unsure of. Parked, the owner or helper taps a box and picks a name. An export (faces and plates blurred) goes to training. A new model ships only if it is no worse on every earlier exam and better on at least one.

## 5. How it learns by itself

| What it learns | Teacher | Human needed |
|---|---|---|
| Where things are, how big | geometry and hindsight | no |
| Free road | where the car drove | no |
| What moves | movement against the ground | no |
| Roads and buildings by name | the offline map | no |
| Tree, person, auto, cow | taps, parked | **yes** |

Learning happens on a computer or in GitHub Actions, not on the tablet while driving. The tablet runs the model and collects examples. Nothing leaves it unless someone exports (rule 2).

## 6. Recordings, privacy and computing

- **Steps 1 and 2 need little video:** short clips, sent as before.
- **Step 3 needs about 2 hours**, roughly 2–3 GB (from today's clips, 2.6 Mbit/s; check the first original file).
- **The repository is public.** New recordings must not be put in it. The two clips already in `dev-assets/footage` can be seen by anyone, with faces and number plates.
- **Computing for step 3.** The current model took 10 minutes per pass of 14,000 views on 4 processor cores. Learning from nothing with 2 hours of video is, as a rough estimate, one to three days of that per try. A graphics card turns this into hours. Choices, decided before step 3: (a) a computer with a graphics card at the helper's or a friend's, so the video never leaves it; (b) a rented one (costs money, the video goes to it); (c) no graphics card: a smaller first model, slowly.

## 7. For the helper: what to record

Daytime, camera lenses wiped, each clip 30–60 seconds, the original file from the car unit (send as a *file/document*, not as a "video", so it is not squeezed).

**The measured scene (most important).** Park in an open, flat place. Put 6 things that stand up (buckets, cartons, a chair) around the car: 1 m, 2 m, 3 m, 5 m and 8 m away, on different sides. With a tape, note for each: which side of the car, how far from the car's body, how far along from the front bumper, how high it is. Take a phone photo of the layout.
- Clip A: car standing, 30 s.
- Clip B: drive slowly past the things and back.
- Clip C: car standing, one person walks all round it at about 2 m, then 5 m.

**Ordinary driving**
- D: slowly past parked cars.
- E: past walls, gates, poles and trees.
- F: reversing near a wall or pole.
- G: standing while vehicles and people pass.
- H: a junction.
- I: a narrow lane with a vehicle coming the other way.
- J: waiting about a minute at a signal or gate, then moving off.

Later: night, rain, and longer drives for step 3.

## 8. Risks

- **Low cameras** make distance rough past 10–15 m. Far things come from the map.
- **Small pictures** (640×360 a view): thin wires and far small things may never be seen.
- **Standing still** gives no parallax: only movement and the corner overlaps work; memory covers the rest.
- **Calibration** is from the pictures, not from a chessboard. If the measured scene shows errors, calibrate properly (WORLD-PLAN, W2).
- **A small model from nothing** may not beat geometry. Then Kite keeps geometry and says so.
- **Not a safety aid.** Kite never says a space is safe to move into.
