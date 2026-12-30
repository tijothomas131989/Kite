# Kite Drive: home screen, live cameras, recording, launcher, directions

Status: **built in one go on 29 Dec 2026 (D151), not yet tried in a car.** Stages 1 to 5 are in the code: recording, home screen app, view buttons with live cameras, directions with level A road check. Not built: Stage 6 (drives by date), Stage 7 (camera road check, other vehicles), turn restrictions in the map files. The car check (Stage 0) is run with the Play build (D152). Asked for by the owner with a reference picture of a driving screen. The picture shows what should be on the screen; **the design stays Kite's own** (its pages, page dots and themes), not the picture's bottom bar.

Five things were asked for:

1. A clean home screen on the car unit that shows everything, like the picture.
2. All the camera views on that screen, with a button to switch between them.
3. Kite as the car unit's home screen at startup, asking for its permissions on first open.
4. Recording all video automatically when the car is on, to the pendrive, in `Kite / Recordings / date`.
5. Directions from the offline map, and checking the real road against it.

## 1. What the picture can be, honestly

| In the picture | In Kite | From |
|---|---|---|
| Your car seen from behind, road ahead | Yes | 3D map view (exists), or the camera bowl view |
| Blue arrows on the road | Yes, Stage 5 | route from the offline map |
| Speed, RPM, coolant | Yes | OBD |
| Fuel %, battery volts | If your car gives them; else "–" | OBD |
| Date and time | Yes | the unit |
| GPS and OBD chips | Yes | exists |
| Speed limit sign and warning | Only where the map has the limit; often missing in India | offline map |
| Weather "28 °C, partly cloudy" | **No.** Kite has no internet. Outside temperature only, if the car gives it | OBD |
| Other cars and bikes in the 3D scene | Later (Stage 7); needs a model that finds them | cameras |
| Photo-like trees and houses, live | **No.** The live 3D view is drawn from the map: clean, not a photo. Photo-like worlds are made after a drive | Studio |
| Name "ROADVERSE" | The app stays **Kite** (D44) unless you say otherwise | |

The **layout** will match the picture. The **scenery** will not look like a photo while you drive.

## 2. The car unit, and what must be checked first

Known from the field reports: FlyAudio head unit (MediaTek MT6768), Android 10, 853×480 dp (the same shape as the picture), 4 GB RAM with about 755 MB free, GPS very good, no motion sensors, a USB port, and Android shows 3 cameras. One of them (id 2) gave a still with all four outside views in one 2×2 picture.

**Stage 0 is a gate. A test build, run once by the helper, answers:**

| # | Question | If the answer is no |
|---|---|---|
| 1 | Can Kite record the 2×2 camera for 10 minutes without gaps? At what size and frame rate? | Plan B below |
| 2 | What happens when the maker's 360 app or reverse gear takes the camera? Does Kite get it back? | Record again when released; gaps are noted |
| 3 | Is the maker's app already recording? Can both run? | Plan B |
| 4 | What are cameras 0 and 1, and can two or three record at once? | Record the 2×2 camera only |
| 5 | Can Kite pick the pendrive and write a `Kite` folder? Which formats does the unit read (FAT32, exFAT, NTFS)? | App folder on the pendrive, or internal storage |
| 6 | Can Kite be the home screen, and is it still after a restart? | Kite opens by itself where the unit allows; else you tap it |
| 7 | When ignition goes off and on, does the unit restart or only sleep? | Picks which "car on" signal we use |
| 8 | Is there an offline speaking voice on the unit? | Chime and on-screen arrow |
| 9 | Record, show a view and draw the map together for 30 minutes: heat, dropped frames, memory? | Lower picture size, or views off while hot |

**Plan B for recording:** if Kite cannot use the camera, it copies the maker's own recordings into `Kite / Recordings / date` and writes its GPS and OBD files beside them.

Nothing after Stage 1 is built until these answers are in.

## 3. Foundation

Kite has no server. "Backend" here means the services and data code on the unit; "frontend" means the screens.

```
 SCREENS      Drive  World  Navigation  Vehicle  Camera  Memory  System  Setup
 (Compose)      |      |        |          |       |       |       |       |
 VIEWMODELS     one per screen; they only read states and send requests
                |
 RULES          CarState · RecordingPolicy · Gauges · Route · Guidance
 (plain Kotlin, unit-tested, no Android)
                |
 SERVICES       RecorderService ── CameraHub ── FrameSource (live or file)
                TripLogger · PendriveStore · GpsSource · ObdRepository
                MapRepository · RouteRepository · Settings
                |
 ANDROID        Camera2 · hardware video encoder · USB storage · GPS · Bluetooth
```

Rules that keep it free of patchwork:

- **One owner of the camera.** Only `CameraHub` opens cameras. The recorder, the views and the test screens ask it. No screen opens a camera itself.
- **One frame source.** A view draws frames from a `FrameSource`: the live camera or a video file. The same view code serves the home screen, replay in Memory, and tests on CI.
- **One car state.** `CarState` (off, on, moving, reversing if known) is worked out in one place; recording, locking and screens all read it.
- **One router.** One table of routes; every button goes through it. Back always goes one step up.
- **Recording never depends on a screen.** It runs in a foreground service and keeps going while you use the map, another app or the radio.
- Services are made once in `AppContainer`, as today. No new library.

**Memory and heat:** frames stay on the graphics chip; the hardware encoder does the recording; only one view renders at a time and it frees its memory when you leave; no allocations per frame. If the unit gets hot, views slow down first; recording stops last.

### 3.1 Routes

Kite's pages stay as they are: **Map · Home · Car health · Files · Settings · Expenses**, with page dots. No new bottom bar.

| New thing | Where it lives |
|---|---|
| Camera views and view buttons | Home |
| Recording status | Home status bar; details under Settings |
| Directions and search | Map page; the next turn also shows on Home |
| Past drives and replay | Files page |
| All apps (when Kite is the home screen) | a button on Home |

Forms stay locked while moving, as today. The present home stays reachable until you approve the new one.

## 4. The Home screen (853 × 480)

```
┌ 10:45 Tue 29 Dec ──────────── REC 12:04 · GPS · NE 48° · OBD · 14.1 V · ⚠ 2 ┐
│ ┌──────┐ [speed limit]           road name                 ‹ [ VIEW ] ›     │
│ │Engine│                                                      [Go to]       │
│ │Fuel  │                  THE CHOSEN VIEW, FULL SCREEN                      │
│ │Temps │                                                                    │
│ │  …   │                                                                    │
│ │Codes │  (rpm) (coolant) (fuel)   52 km/h   (battery) (range) (compass)    │
│ └──────┘                        · · • · · ·                                 │
└──────────────────────────────────────────────────────────────────────────────┘
```

Changed on 29 Dec 2026 (D156, D159), from the owner's screenshots:

- The warning strip is gone. The "⚠" count in the top bar says how many warnings there are, red when one is serious, and opens them when parked.
- **Icons only.** No panels, chips or card backgrounds anywhere on Home. Readings are an icon, a number and a thin bar, in a column at the left edge; the view button and the other buttons are bare icons at the right edge. Over the camera or the map they are light with a dark outline.
- One icon on the right shows the view in use; each tap goes to the next one, and its name shows for a moment. In the two camera views an arrow on each side turns the view.
- Every gauge, the compass and the icons follow the chosen theme. Buttons are at least 48 dp.
- The car on Home is Kite's own 3D tall hatchback, in the colour chosen in Car settings (D158).
- Dragging on the view turns the view. Pages change with the dots, or by a swipe from the screen's edge.
- A value the car does not give shows "–". Nothing is invented.

**The view button**, in the order it goes round:

| View | What you see | Arrows | Exists today in |
|---|---|---|---|
| 3D map | drawn world from the offline map, car behind, route | – | WorldView |
| Fisheye | the raw camera picture | All, Front, Right, Back, Left | Reality view "as recorded" |
| Corrected | lens curve removed, drag to look | Front, Right, Back, Left | Reality view "Real" |
| Bowl | the four pictures wrapped round the car | – | Reality view "3D drone" |
| My car | the car in its colour; arrows turn it | Around the car | Home (D158) |
| Dials | two large dials and the readings | – | Home |

The measured depth world (the "3D test") is no longer on the wide Home; it is opened from the Files page.

All but "3D map" work today on a saved video. The work is to feed them the live camera through `FrameSource`, with speed from GPS or OBD in place of speed read from the video. The camera calibration must be checked against the live picture size.

## 5. Kite as the home screen

- Kite offers itself as a home screen only after you switch it on in setup. Other phones and tablets are not forced.
- As home it must not trap you: an **All apps** page (radio, phone, music, maker's 360, Android settings), with up to four pinned on the Drive screen's System page.
- **Safety net:** if Kite crashes 3 times in a row, it starts in a plain mode with the app list and "Stop using Kite as home".

**First open, one setup run.** Android does not let any app give itself permissions, so each is one tap, once.

| Step | Why | Android shows |
|---|---|---|
| Camera | recording and views | permission box |
| Location | speed, map, trip log | permission box |
| Bluetooth adapter | OBD | pairing, as today |
| Pendrive folder | where recordings go | folder picker |
| Keep running | so Android does not stop recording | a settings page |
| Home screen | start Kite when the unit starts | home app chooser |

Each step can be skipped, and System shows what is still missing. No microphone: recordings have no sound unless you ask for it.

## 6. Automatic recording

**When it starts:** the car is on. On this unit that means Kite starting as home after ignition, or the unit waking (Stage 0, question 7). OBD showing the engine running is a second signal. **When it stops:** ignition off or the screen going to sleep, or you press stop.

**Where files go:**

```
Pendrive/
  Kite/
    Recordings/
      2026-12-29/
        140512-360.mp4        2×2 camera, 1-minute pieces
        140612-360.mp4
        140512-front.mp4      other cameras, if Stage 0 allows
        140512-gps.csv        time, place, speed, direction, accuracy
        140512-obd.csv        time, speed, RPM, coolant, fuel, volts
        140512-trip.json      start, end, camera, size, gaps, app version
        140512-log.txt        errors and camera events
```

- **1-minute pieces**, so a sudden power cut loses at most the last one. Each piece is closed and flushed.
- Every row and every video piece carries the same clock. Studio can then place a drive on the map and get its real size.
- About 3.6 GB an hour at 8 Mbit/s; a 64 GB pendrive holds about 16 hours.
- **When the pendrive is nearly full:** you choose in setup: delete the oldest drives, or stop. Kite only ever deletes its own files under `Kite/Recordings`. A drive marked **Keep** is never deleted.
- **No pendrive:** record a short, capped amount inside the unit, show a clear notice, and copy it across when the drive returns.
- The car's VIN is not written to these files. They contain your routes, faces and number plates: they stay on the pendrive, and Kite sends nothing anywhere.

| If this happens | Kite does |
|---|---|
| Camera taken by reverse or the 360 app | notes a gap, starts again when free |
| Pendrive pulled out | says so, records inside, continues on return |
| Write too slow | lowers bit rate, logs it |
| Too hot | stops views first, then recording, with a notice |
| App or service crashes | restarts the service, starts a new piece |

## 7. Directions

All offline, from the district maps Kite already downloads. The maps hold road lines, one-way flags, names, and lanes and speed limits where mapped.

| Part | Work |
|---|---|
| Road graph | join road lines at shared points, across map tiles; car roads only |
| Turn rules | **map files do not hold "no right turn" rules today.** The map builder must add them and the maps be published again |
| Search | places and road names on the downloaded maps; saved places (Home, Work); tap on the map |
| Route | shortest time by road class; runs off the screen thread |
| Follow | snap GPS to the road using position and direction; new route when off it |
| Show | next turn and distance on top, arrows on the road in the 3D view |
| Speak | the unit's offline voice, else a chime |

Destinations are entered while parked or by a passenger (rule 4). While moving, one large arrow and one distance, voice first.

A route is only as good as the map. Kite shows "map data: OpenStreetMap, may be incomplete".

## 8. Checking the real road against the map

| Level | What it does | Needs |
|---|---|---|
| A | GPS track against the map road: off road, wrong road, road not on the map | nothing new; in Stage 5 |
| B | finds painted lines and road edges in the front view; compares direction and width; says "camera agrees" or "not sure" | image code; works poorly where nothing is painted |
| C | a small model that finds road surface, vehicles and people | training or a licensed model, a speed test on this unit, and your own recordings |

The camera only checks and warns. It never overrides the route by itself. It will not reliably tell a main road from a service road beside it.

Recordings from Stage 2 are the material B and C are tested on.

## 9. Stages

Each stage ends with an APK, screenshots from CI's car-unit emulator (853×480, Android 10), and a short list for the helper. A stage starts when the one before passes.

| Stage | Delivers | Done when |
|---|---|---|
| 0 Car unit checks | a test build and a one-page checklist | the 9 answers in section 2 are in |
| 1 Foundation | routes, `CarState`, `FrameSource`, service and store skeletons with fake inputs | CI green; unit tests for car state and folder names; every button leads somewhere |
| 2 Recording | camera hub, recorder service, pendrive, trip files, loop, failure handling | 1 hour in the car: no lost minutes except noted gaps; files open on a computer |
| 3 Home screen app | home switch, setup run, all apps, safety net, start on ignition | restart the unit 5 times: Kite comes up and records each time |
| 4 Home screen | gauges, status bar, view switcher with live views | screenshots match section 4; 30 minutes without heat or memory trouble while recording |
| 5 Directions | graph, search, route, follow, arrows, voice, level A check | 5 known routes correct; a missed turn gives a new route |
| 6 Memory and World | drives by date, replay with any view, keep and delete, photo worlds | a drive from yesterday replays with its map position |
| 7 Road and traffic | levels B and C, other vehicles in 3D | tested on saved drives first; the speed test on the unit passes |

Recording comes before the new screen because it is what you lose each day without it, and it gives the data for Stages 5 to 7.

## 10. Rules this touches

- **R0 only** (CLAUDE.md): automatic recording is R1. Starting Stage 2 means you open R1.
- **Locked app** (D139): these are changes you asked for. New screens are added beside the old ones, which are removed only after you approve.
- **No ML before the field report** (D50): Stage 7 waits for that.
- **Offline:** unchanged. No internet permission is added for any of this.
- **Privacy:** `docs/privacy.html`, the copy in the app, and the Play forms must say that Kite records video and location before this reaches Play. Play also asks why it records from a service.
- **Licences:** Stages 0 to 6 use Android's own parts. Any model in Stage 7 goes through the licence check first.
