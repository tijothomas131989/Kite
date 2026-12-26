# Kite's own model: boxes first, then the world

Status: **plan, 26 Dec 2026** (owner's request: analyse a video, make a plan, do not start building). Nothing here is built.
The video is analysed in section 7 **from its description and chapter list only**: its pictures and subtitles were not available.

## 1. What the owner asked for

1. No outside model. A new model of Kite's own that learns by itself.
2. First: a cube or box for each thing the cameras see, standing where the thing is.
3. Only when that works exactly: roads, buildings, trees and other fixed things.
4. Then vehicles, pedestrians and so on, one step at a time.

## 2. Where Kite is today

| Have | State | In this plan |
|---|---|---|
| 4 fisheye cameras in one 2×2 picture, 640×360 each, calibrated (D134) | works | the input |
| Car movement read from the video (`FootageMotion`) | works, rough | backed by OBD speed and GPS |
| Standing-thing finder (`StandingFinder`) | finds some things | replaced by step 1 |
| Kite depth model (D107) | learned from Depth Anything V2 Small, starts from pretrained weights | **not "own"**: dropped when the new model passes it |
| Offline OpenStreetMap, ground height | works | free teacher for roads and buildings |
| Recorder (R1) | not built | needed: learning needs hours of video with speed and position |

## 3. What "learns by itself" can and cannot mean

- **Can, with no human:** where things are and how big. Geometry teaches it: when the car moves, a thing above the ground shifts differently from the road. Where the car later drives was free road. What moves against the ground is a moving thing.
- **Cannot:** know the *name* "tree" or "pedestrian". Someone or something has to say it at least a few hundred times. Sources: the offline map (roads, buildings), size and movement (a car is not a person), and the owner or helper tapping a box and naming it, parked.
- **The teacher is hindsight.** After a drive, the computer goes through the whole recording, using what came later as well as before, and works out what was really there. The live model learns to say the same from the moment alone.
- **Where it learns:** the tablet (MT6768) only runs the model and collects examples. Training runs on a computer or in GitHub Actions, from drives the owner exports. Nothing leaves the device by itself (rule 2). Training on the tablet is a later, separate question.
- **Quality:** a small model trained from nothing on our own video will be weaker at first than big ready-made ones. It improves with more drives, on the roads it has seen.

## 4. Steps and pass marks

Each step starts only when the one before passes. Pass marks are proposals, measured on frames marked by hand that the model never learned from.

| Step | Builds | Learns from | Pass mark |
|---|---|---|---|
| 0. Data | Record the 360° video with time, OBD speed, GPS. Marking tool for test frames | — | 2 hours of day drives, 200 marked frames |
| 1. Cubes, then boxes | A grid of small cubes (0.25 m) around the car, each with a chance that it is filled; touching filled cubes make one box with distance, width, height, kept while in view and remembered after. No names needed. **Geometry only, no network** | — | 9 of 10 things within 8 m found; place off by under 0.5 m at 3 m, 1 m at 8 m; under 1 false box per frame |
| 2. Own model v1 | Small network from random start: the four pictures, each first turned into the same virtual camera → filled cubes and "ground" | step 1's sure boxes and the frame-to-frame geometry | beats step 1 on the marked frames; 10 views a second on the tablet |
| 3. Fixed world | Road surface and edges, then walls and buildings, then trees and poles | where the car drove; the map; repeat drives; taps | road edge within 0.3 m up to 8 m; 8 of 10 buildings and trees named right |
| 4. Moving things | Vehicles, two-wheelers, people, animals: box with heading and speed | what moves; size; taps | 9 of 10 near people and vehicles found and named |
| 5. Self-improving | Remembers what stands where (GPS), flags boxes it is unsure of for a tap, each new export retrains; a new model ships only if it beats the old one | all of the above | each release better or equal on every earlier test set |

## 5. Rules for this work

- No pretrained weights, no ready-made model as teacher. The libraries that *run* a model (LiteRT) stay, after the licence check.
- Box first, shape later: a named box is drawn as a simple solid until step 4 passes; fine 3D shapes come after.
- Never shown as a safety aid: nothing needs the driver's eyes while moving (rule 4).
- Faces and number plates are blurred before anything saved is exported (rule 5).

## 6. Risks

- **Too little video.** Today there are under 2 minutes. Step 0 is the bottleneck and needs the helper in India.
- **Distance from low cameras** gets rough past 10–15 m. Far things come from the map, not the cameras.
- **Car standing still** gives no parallax: only moving things can be found then, and remembered ones kept.
- **Night** has few examples. Day first.
- **Training time** on GitHub's machines (no graphics chip) may be too slow from step 3 on; a rented or home computer with one may be needed. Decide then.

## 7. The video

"The 3D World Inside Teslas That Their Screens Didn't Show" (Lore Behind Tech), <https://youtu.be/SJ04eLIfl90>. Its story: a freight train showed on the car's screen as a line of buses, because the screen could only pick from a shelf of ready-made shapes, while the model inside had a 3D map of filled space. The rest of this section rests on the description, the chapter titles and Tesla's AI Day talks as others report them; the film itself was not seen.

| Idea | Take it? | How in Kite |
|---|---|---|
| **Filled space first, names second** (occupancy) | Yes, the main one | Step 1's cubes. An auto-rickshaw, a cow or a handcart shows at its true place and size before anything can name it |
| **Never draw a shape the data does not support** (the train and the buses) | Yes | A car model is drawn only when the name is sure and the model fits the box; otherwise the plain cubes. Unseen space is shown as unknown, not invented |
| **One virtual camera for all** | Yes | Each fisheye picture is turned into the same ideal camera first (the calibration and the real view already do this), so one small network serves all four and any car |
| **Memory by time and by distance** | Yes | Cubes are kept by seconds (waiting at a signal) and by metres driven (what is now behind or under the car) |
| **Space as a chance, not yes or no** | Yes | A cube fills up as more looks agree; one-off flickers fade |
| **Labelling from whole drives, not by hand** (AI Day) | Yes | "The teacher is hindsight" above |
| Raw 12-bit light from the sensor | No | The head unit hands over one ready 2×2 video; there is no raw data |
| Eight cameras, a dedicated chip, millions of clips | No | Four cameras, a budget tablet, hours of our own video |

To check against the film itself: screenshots of the chapters "A memory in time and in distance" (04:11), "Space as a probability" (05:38) and "The hand that draws" (06:58) would do.
