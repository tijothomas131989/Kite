# Kite — instructions for Claude Code

Kite is an offline-first app for phone, tablet and TV. It turns a car's cameras and sensors into a replayable, interactive 3D world. Android first. Owner: Thomas K, who lives in Montenegro; the car is in India. Vision and plan live in `docs/`.

## Where we are

**Phase 1 only: R0, the Kite Probe.** A small pilot app that reads everything the tablet can see: cameras, lens data, GPS, sensors, OBD-II, video codecs, GPU, thermals. It shows the readings on a standard car-style dashboard so a person can compare them with the real car cluster. It logs everything and exports a report.

Spec: `docs/PROBE-SPEC.md`. Report format: `docs/PROBE-REPORT-SCHEMA.md`.

Do not build anything beyond R0 (no 3D, no ML, no maps, no iOS) until the owner says the first field report has been reviewed. **Exception (D50):** the UI and daily-feature work in Phases 1–4 of `docs/V2-PLAN.md` may go ahead now; Phases 5–6 (on-device ML, maps) wait for the field report, except the map work the owner approved in D56–D58 (`docs/MAP-PLAN.md`).

**Exception the owner approved (D38): daily car-care features** on top of the Probe: dashboard themes, car papers and reminders (PUC, insurance, RC, licence, FASTag, service), Parivahan links, expenses with FASTag and fuel SMS paste, and vehicle issues (fault codes explained, health verdict). Plan and progress: `docs/DAILY-FEATURES.md`. All rules below still apply: no INTERNET permission (official sites open in the browser), no SMS permission (paste or share only), OBD stays read-only.

**Play release (D41):** the owner approved a first Google Play release. Two flavors: `play` (`app.kite.drive`, "Kite", D44, daily features, cameras, report export) and `fieldtest` (`app.kite.probe`, also named "Kite", icon with a TEST tag (D46), all Probe tests). Probe-only tools stay behind `BuildConfig.FIELD_TEST`. Play checklist and Console answers: `PLAY_READINESS.md`, `store/PLAY-CONSOLE.md`. Privacy policy: `docs/privacy.html` (web, for Play) and the same file in `app/src/main/assets/privacy.html` (shown offline in the app; CI fails if they differ); change both whenever data handling changes.

## How we work

- The owner uses Claude Code on a phone only. There is no laptop, no emulator and no ADB.
- You cannot run Android in your sandbox. **GitHub Actions is the build machine.** Loop: small change, push a branch, wait for CI, fix, open a PR. See `.claude/skills/ci-build-loop/SKILL.md`.
- The owner cannot test in the car. A helper in India runs field tests (`docs/FIELD-TEST-GUIDE.md`). So:
  - Pure logic (OBD parsers, unit conversions, report builder) gets unit tests with fixed sample data.
  - Real-device behaviour is logged generously, so a failed field test still explains itself in the report.
- Write short, plain messages for a phone screen. Lead with the result. Ask one question at a time, and only when truly blocked. Otherwise decide, and record it in `docs/DECISIONS.md`.

## Non-negotiable rules

1. **Offline by design.** The manifest must NOT contain the INTERNET permission. Only exception (D45, from Phase 6 of `docs/V2-PLAN.md`): the Play build may use the internet for exactly offline map/data downloads (Wi-Fi, with the user's permission), the setup AI fallback, and Wi-Fi OBD adapters. Map downloads may start now (D57); the other two wait for Phase 6. The field-test build stays offline. Never add analytics, crash-reporting SDKs, ads or remote config.
2. **No cloud accounts.** All data stays on the device until the user exports it.
3. **OBD-II is read-only.** Only Mode 01 (live data), Mode 03 (stored fault codes), Mode 09 (VIN) and `AT` adapter commands. Never send Mode 04 (clear codes), Mode 08, Mode 0A, or any write or actuator command.
4. **Safety.** Nothing in the UI needs the driver's attention while the car moves. Cross-check entries are for a parked car or a passenger.
5. **Privacy.** Reports can contain GPS tracks and the VIN. Export must offer "reduce location precision" and "leave out VIN". Both are on by default.
6. **Licences.** Before adding any library or model, follow `.claude/skills/licence-check/SKILL.md` and add it to the register in `docs/LICENCES-AND-LEGAL.md`. No non-commercial licences. Depth Anything V2 Small only (Apache-2.0); Base, Large and Giant are non-commercial.
7. **Small and boring.** Kotlin, Jetpack Compose, kotlinx-serialization, coroutines. Rust only in the world core `core/` (D58). Few dependencies. Avoid allocations in per-frame or per-sample loops (preallocate buffers), because the target is a 4 GB budget tablet.
8. **Never commit secrets** (keystores, tokens, `local.properties`).

## Locked, and what comes next (D139)

The app as of build 466 (commit `0d9820a`) is **locked**: change the existing screens and code only to fix crashes, security or privacy faults, or when the owner asks for that change. The new 3D world is built apart from it, to `docs/WORLD3D-PLAN.md`. The owner said start on 26 Dec 2026 (D140): build it stage by stage, each behind its gate. `studio/` (Python) is its off-device part; it never ships in the app, and the app stays offline.

## Build order (whole product, for context)

R0 Probe → R1 Recorder → R2 Desktop replay → R3 Calibration → R4 Export → R5 In-app player → R6 World track and player (`.kite`) → R7 Live 3D dashboard. Only R0 is open.

## Repo layout

```
app/                    Android app (module `app`)
docs/                   spec, decisions, legal notes, field guide, prompts
.github/workflows/      CI (build the APK)
.claude/skills/         project skills for you
```

Application id: `app.kite.drive` (play, D44) and `app.kite.probe` (fieldtest). Kotlin package and namespace: `app.kite.probe`. minSdk 26, compileSdk and targetSdk 36. Check against the first device report and record the final minSdk in `docs/DECISIONS.md`.

## Definition of done for any task

- CI is green (build, lint, unit tests).
- The APK is attached to the run as an artifact.
- `docs/PROBE-SPEC.md` checkboxes updated for what now works.
- A two-line summary for the owner: what changed, and what to look at on the tablet.

## Settled decisions (details in `docs/DECISIONS.md`)

One app with roles (car, phone, viewer). The TV only replays, over the home network. Android first. India first, then the world. Up to 6 family members. Baseline hardware is "a common budget Android tablet", and the Probe will tell us exactly what that means.
