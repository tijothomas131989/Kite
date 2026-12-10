# Decisions

Newest at the bottom of each list. Add a line when you decide something. State the reason in one sentence.

## Settled

| # | Decision | Reason |
|---|----------|--------|
| D1 | One app with roles: car (tablet), phone, viewer (TV). | One codebase, one file format. |
| D2 | The TV is a **viewer only**. It replays trips over the home network and never records. | Owner decision, 2026-12-10. |
| D3 | Android first. Kotlin and Jetpack Compose. iOS later if feasible, sharing the core. | Owner decision, 2026-12-10. |
| D4 | India first, then the rest of the world. | Owner decision, 2026-12-10. |
| D5 | Up to 6 family members per car. | Owner decision, 2026-12-10. |
| D6 | The baseline is "a common budget Android tablet". The Probe measures what that means. | Owner has no specific model yet. |
| D7 | The Probe is pure Kotlin. The Rust core starts at R1. | Fastest way to get facts. |
| D8 | The Probe has no INTERNET permission, and CI checks it. | Proves offline behaviour. |
| D9 | The build machine is GitHub Actions. Claude Code runs on a phone. | No local Android tooling. |
| D10 | Depth model: Depth Anything V2 **Small** only (Apache-2.0). | Base, Large and Giant are non-commercial. |
| D11 | Maps are OpenStreetMap based. Free, no account, credit shown. | Owner asked for free and efficient. See `docs/LICENCES-AND-LEGAL.md`. |
| D12 | The OBD-II connection is read-only. | Safety. |
| D13 | The car tablet is a separate aftermarket unit fitted in the car (an extra fitting), not the car maker's built-in screen. The MoCo cameras connect to it. | Owner answer, 2026-12-10. |
| D14 | Build tools: Gradle 8.10.2 (wrapper committed), Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01, JDK 17. compileSdk 35, targetSdk 35, minSdk 26. | A known-good stable set. Nothing can be tried locally, so no bleeding-edge versions. |
| D15 | No AppCompat or Material Components. A platform theme plus Compose Material 3. | Fewer libraries, smaller APK. |
| D16 | `allowBackup="false"`. | Data stays on the device. Android's automatic backup would copy it to a Google account. |
| D17 | CI runs a licence report over every library in the APK (licence read from its POM) and fails on a forbidden licence. | The sandbox cannot reach Google's Maven, and this also covers indirect libraries. |
| D18 | `versionCode` = the CI run number. `versionName` is set by hand (0.1.0). The Start screen shows the version and the short commit. | Every APK is newer than the last one and can be traced to its commit. |
| D19 | New report fields (`cpu`, `thermalStatus`, `battery.present`, `gles.maxSupported`, codec `maxFps1080p` and `instances*`) are added without bumping `schema`. | No version-1 report exists yet. From the first field report on, any change bumps it. |
| D20 | The codec concurrency test is a separate button, not part of "Run all". It tests only hardware AVC, HEVC and AV1, at 1080p (720p if the codec can't do 1080p), with at most 16 instances and 3 s per step. | Opening codecs until one fails can stall a cheap tablet. It must be a deliberate tap, and it is bounded. |
| D21 | Probe screens use a simple screen switch, not a navigation library. Results live in one in-memory holder (`ProbeRunner`). | Few libraries. The Probe has about 11 flat screens. |
| D22 | OBD adapter: Vgate iCar Pro 2S (owner bought it). Bluetooth Classic SPP first, BLE fallback with GATT discovered at run time. Command allow-list in `docs/OBD-ADAPTER.md`. | It is dual mode and Android uses Classic. No vendor SDK is needed. |
| D23 | Add read-only PIDs `0101` (check-engine light, code count), `010B`, `011C`, `0151`, `0131`, `0121`, and multi-PID requests. | The dashboard needs the check-engine light. The rest describe the car for the report. |
| D24 | The Sensors screen also covers input devices and live motion (tilt, heading, turn rate, gravity). The Device screen gains CPU core types, kernel and build details. | Owner asked for all tablet inputs and motion readings. Tilt also tells us the mount angle for R3 calibration. |
| D25 | The car dashboard goes beyond the spec at the owner's request: trip computer, fuel economy and range, oil-change and service reminders, Kite's own odometer and engine hours, warning lamps. Fuel flow comes from PID `5E`, else air flow (MAF), else a manifold-pressure estimate; the screen says which. Kite's odometer = the owner's reading + distance Kite has measured since. Car settings, trip reset and cross-check are locked while the car moves (OBD speed over 3 km/h or GPS over 5 km/h). | Owner asked for an advanced dashboard. All of it is read-only maths on data we already read, offline, and nothing needs the driver while moving. |
| D26 | Car settings and cross-checks are saved as JSON files in the app's private storage (`car_profile.json`, `crosscheck.json`), written atomically. | Survives restarts without a database library. |
| D27 | The car dashboard is the home screen. The Probe checklist moves into Settings. At start Kite asks for all permissions at once, then runs the tablet checks (including the 5 s sensor rate test), reads camera details, starts GPS and connects to the last used OBD adapter (or the only paired one that looks like OBD). It never starts the demo car by itself. Opening cameras, the codec concurrency test and the stress test still need a tap. | Owner asked for automatic checks and the dashboard as home. Opening cameras and heavy tests stay deliberate (privacy, heat). |
| D28 | The demo car never counts as "ok": the checklist says "demo car", the dashboard shows a banner, and the report marks OBD as demo with a red light. | Owner saw "ok" on a phone with no adapter. |
| D29 | Layout by width: 1000 dp and wider (landscape tablet) puts dials and lamps left, engine and fuel right, trip/service/car data below; 600 dp two columns; narrower one column. | One code path for car tablet, phone and later TV. |
| D30 | Cameras use Camera2 directly (no CameraX), MediaRecorder for clips and the stress test (H.264, no sound, so no microphone permission), USB through UsbManager. UVC formats are read from raw descriptors with our own small parser. | No new libraries. |
| D31 | Stress test recordings are deleted after measuring; only the numbers and thermal.csv are kept. It stops itself at thermal status severe, headroom 1.0, battery over 50 °C or under 500 MB free. Before it starts it needs free space of 2 × cameras × 1.1 MB/s × seconds, or it refuses. Old runs' `stress/` folders are deleted at start. A report built while it runs says "not finished", not "not run". | A 5-minute multi-camera recording is hundreds of MB, too big to send from India. Measured on SM-A546B: one 1080p camera writes about 1.0 MB/s (min 0.88), so 4 cameras × 10 min ≈ 2.6 GB. |
| D32 | The export zip holds every app run's logs (logs/<run>/) and media (media/<run>/), plus report.html, report.json, summary.md, tablet-report.html and manifest.json. A separate one-file tablet report is also offered. A section that never ran is `null` in report.json. Copy in Documents/Kite needs Android 10+; older tablets use Save to. | Owner asked for all logs in one organised file and a separate inputs-and-sensors report. A car tablet restarts with the car, so one run is not enough. |
| D33 | Sensors log to sensors_<type>.csv at most every 50 ms (20 Hz) for as long as the app runs; light, pressure and temperature at most every 200 ms. The app drops events by their own timestamps, because Android treats the asked rate as a hint. The `wall_iso` column stays (the schema requires it). | Spec asks for sensor logs. Measured on SM-A546B: asked for 20 Hz, got about 122 Hz, about 200 MB per hour for all sensors. With the gate it is about 35 MB per hour. |
| D34 | Storage rules. Logs and media stay under 500 MB: at start and every 5 minutes the oldest runs are deleted (never the current one). Below 2 GB free, logging pauses. The export takes the newest 3 runs (a switch adds all) and Documents/Kite keeps the newest 3 zips. OBD: obd_raw.log keeps everything for the first 2 minutes of a connection and every error, then 1 in 20 plain answers; obd.csv at most 2 rows a second per PID. GPS speed under 3 km/h, or under twice its own uncertainty, counts as 0. The codec test skips `.secure` (DRM) codecs. | From the first field report (SM-A546B, 10 Dec 2026): nothing cleaned up, a parked phone added 0.1 km from GPS noise, and the 8 secure decoders always fail without DRM. A car tablet runs for hours every day. |
| D35 | The app icon and the in-app logo are the owner's Kite image with the black cut away to a transparent PNG (the glow fades to clear). The launcher icon is an adaptive icon with a transparent background, the logo filling the whole 72 dp visible area. Samsung One UI paints the empty part of an adaptive icon black and puts old-style icons on a white frame, and there is no way to opt out; filling the shape leaves only small black corners beside the globe on Samsung. A round launcher trims the logo's outer glow. No colour, frame or shadow added by the app. The logo shows at the top of Settings. | Owner asked for the image as is, with nothing behind it, on the home screen and in the app. A legacy (non-adaptive) icon would get a white frame from Pixel and Samsung launchers. |
| D36 | CI keeps one debug signing key in the GitHub Actions cache (`kite-debug-keystore-v2`, made by keytool in CI and passed to Gradle as `KITE_DEBUG_KEYSTORE`), so each new APK installs over the old one and keeps the app data. The APK is named `kite-probe-build<run>-<commit>.apk`. Install from the run started by the push (the pull-request run has its own key). Closes O7 for test builds; a release key is a later decision. | The owner installed a new APK and still saw the old app: a new key each run makes Android refuse the update unless the old app is removed first. A cache needs no secret and no keystore in git (rule 8). |
| D37 | The screen stays on while the stress test or a camera test records. A camera taken away mid-recording is reported with the time and reason, and app.log notes when the app leaves or returns to the screen. The report's traffic lights judge cameras from what happened, even when photos are left out of the zip. | Second phone report: camera 0 recorded 1080p at 30 fps for 200 s, then Android took it away ("disabled by policy", the screen had locked), but the report showed only a low average. Leaving photos out made the cameras light say "no still was taken" although 4 were. |

## Open

| # | Question | Who decides | Needed by |
|---|----------|-------------|-----------|
| O1 | How do the MoCo cameras reach the tablet (USB camera class, capture box, one combined stream)? | The Probe tells us | R1 |
| O2 | Final minSdk (starts at 26). | After the first device report | R1 |
| O3 | iOS start date and the shared-core approach. | Owner | After R4 |
| O4 | Optional Google backup: what is saved and how. | Owner | After R5 |
| O5 | Repository licence (all rights reserved for now). | Owner | Before any public release |
| O6 | Final app id and package name (provisional `app.kite.probe`). | Owner | Before any store release |
| O8 | Allow Mode `07` (pending fault codes, read only)? Today's rules forbid it. | Owner | Before P5 |
| O9 | The logo shows the Suzuki badge and "WAGONR" (Suzuki trademarks). Redraw without them before any store or public release. | Owner | Before any store release |
