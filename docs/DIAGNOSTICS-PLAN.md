# Kite diagnostics and Car check: plan

30 December 2026. **Plan only. Nothing here is built yet.**

## In one line

A recorder that runs from the first second on every device, and one Car check button that runs every test, survives a crash, and builds the report.

## Why the last crash left nothing

- The report held only the **newest 3 runs**. The crashing runs were older. They may still be on the car unit.
- The log does not say **which page or Home view** was open.
- Nothing notices a **frozen screen**.
- Android 10 does not say **why** an app was closed, and a graphics or camera driver crash never reaches Kite's crash catcher.

## What it can and cannot promise

- **Will tell you:** when, on which page and view, what happened just before, memory and heat, and the exact line for a freeze or a code crash.
- **May not tell you:** the reason when Android or the car unit closes Kite silently. It will still show what Kite was doing.
- **Stays on the device** until you export it. No internet, no outside service.

---

## 1. The recorder (the foundation)

One recorder. It starts before anything else. There is no second logging system: the app's existing log calls all go through it.

### What it records

- Pages opened and Home view switches.
- App started, left, returned, closed.
- Camera opened, lost, closed. 3D drawing started and stopped.
- Bluetooth and OBD calls, **with how long each took**.
- Map loads, recording, permissions, settings changes, errors.
- Every 5 seconds: page, view, on screen or not, free memory, app memory, heat.

**Never recorded:** number plate, names, VIN, SMS text, papers. The journal holds no places.

### What it catches

| What happens | What you get |
|---|---|
| Code crash | The error and its line (works today) |
| Screen frozen over 3 seconds | The line it is stuck on. This would have named the Bluetooth freeze at once |
| Kite just disappears | At the next start: page, view, last 200 events, memory, heat |
| Camera or graphics driver crash | The driver's error lines, when Android writes them |
| Android 11 or newer | Android's own reason (works today) |

It also tells "the car was switched off" apart from "Kite closed while in use".

Each of these becomes one **problem record**.

### How long it is kept

- Problem records: the last 50. Ordinary logs never push them out.
- Journal: the last 50 MB, weeks of normal use. Written to disk every 2 seconds, so a power cut loses very little.
- GPS and sensor logs: the same 500 MB limit as today.
- "Delete all my data" removes all of it. It is not in Android backup.

---

## 2. Screens

### Settings

- **Car section:** no change.
- **Device checks section:** one wide card, **Car check**, across the whole row.
- **App section:** a new card, **Diagnostics**.

Cards that go away: Report and logs, Run the checks again.
Cards that move inside Car check: Device, Graphics and codecs, Cameras, Sensors and inputs, Location (and Stress test in the test build).

The phone list changes the same way.

### Diagnostics page

```
Diagnostics
2 problems · 12 MB

30 Dec 23:00   Closed · Bowl view      >
30 Dec 22:52   Frozen 57 s · starting  >

[ Run all tests ]   [ Delete records ]
```

Tap a problem to see what happened before it.

### Car check page

```
Car check

[ RUN ALL TESTS AND BUILD REPORT ]
Reduce location precision      ON
Leave out VIN                  ON
Leave out photos and clips     OFF

Device                    done
Graphics and codecs       done
Cameras                   running
360° views                waiting

[ Share ]  [ Save to pendrive ]

Test details
Device · Graphics · Cameras
Sensors · Location

Steps by hand (for the helper)
```

---

## 3. "Run all tests"

In order:

1. Device.
2. Graphics and codecs.
3. Sensors and inputs, with the speed test.
4. Location (waits up to 1 minute for GPS).
5. Cameras: a photo from each, find the 360° camera.
6. **Home views:** Fisheye, Corrected, Bowl and 3D map, 20 seconds each.
7. OBD, if an adapter is set up.
8. Pendrive write test, if a folder is chosen.
9. Build the report.

Rules:

- Only while parked. It stops if the car moves.
- Not while recording.
- Asks for missing permissions once, at the start.
- A skipped test says why.

**It survives a crash.** Each step is saved before it starts. If Kite closes, the next time it opens it goes back to Car check, marks that step **crashed**, continues with the rest, and names the step in the report. This is how the view-switch crash gets found.

**Still by hand**, because a person has to act: choosing the pendrive, the car's 360 button and reverse, car off and on, "did you hear the voice", and the long recordings.

---

## 4. The report

One zip, as today, plus:

- **Problems recorded**, at the top of the readable report.
- All problem records and the journal, **always**. No "include every run" switch needed to get them.
- The result of every test step.

Location precision and VIN removal apply to the new files too, both on by default.

---

## 5. How it is built

Same three layers as the newer parts of the app. The layer check on GitHub enforces them.

| Layer | What goes there |
|---|---|
| `domain` | What an event, problem and test step are. The rules: how a run ended, when old lines roll off, which step runs next. Plain Kotlin with tests |
| `data/diagnostics` | Journal files, problem store, freeze watchdog, driver log copy, and thin adapters round the tests that exist today |
| `presentation` | Diagnostics page and Car check page, each with its own state holder. Car check moves out of the old `ui` folder |
| `di` | Connects them. The app starts the recorder first |

### Routing

| From | Goes to |
|---|---|
| Settings → Diagnostics | New page |
| Settings → Car check | Car check |
| Car check → a test | That test's page; Back returns to Car check |
| Family page → send report | Car check (was Report and logs) |
| Home GPS and camera icons | No change |

The old Report and logs page is removed. Page changes are recorded in **one** place, the app's router, not page by page.

The 0.4.6 "open My car after a crash" rule moves into the recorder, so it can protect any risky step.

Also updated: privacy page (web and in-app copies), report format document, screenshot script.

---

## 6. Build order

Each step can be installed and tried on its own.

| Step | Delivers | How it is checked |
|---|---|---|
| 1 | Recorder, problem records, in the report | On GitHub's test phone: force a freeze and a crash, restart, the record is there |
| 2 | Car check with Run all, resume after crash, new Settings cards | Kill the app in the middle of a run; it resumes and names the step |
| 3 | Diagnostics page | Screenshots on phone, tablet, TV |
| 4 | Only if still unexplained: a crash catcher for native code, in the Rust core | A forced native crash |

Then the helper presses **Run all** in the car.

## One choice made for you

Car check stays visible to everyone during closed testing. Before a public release we can hide it behind a few taps on the version number.
