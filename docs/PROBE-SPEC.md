# Kite Probe (R0) — specification

## Purpose

Learn the truth about the real hardware before designing anything on top of it. The Probe reads everything the tablet can see, shows it on a plain car-style dashboard so a person can compare it with the car's own cluster, and exports one report.

The report answers these questions:

1. What exactly is the tablet (chip, RAM, GPU, video encoders, thermal behaviour)?
2. How do the four MoCo cameras reach the tablet? As four separate cameras, one combined picture, or something else? What resolutions and frame rates? What are the lens details?
3. What does the car report over OBD-II, how fast, and does it match the car's own cluster?
4. How good are GPS and the motion sensors?
5. Can the tablet record several cameras at once without overheating or dropping frames?

**Unknown to settle first:** how the MoCo system connects (USB camera class, a capture box, or a single multiplexed stream). Question 2 decides how R1 is built. Record everything about it.

## Out of scope

3D, ML models, maps, accounts, any network use, iOS, the TV and phone roles.

## Screens

| # | Screen | Content |
|---|--------|---------|
| 1 | **Settings** (was Start) | Checklist of all checks with status (not run, ok, partial, failed), car settings, OBD and cross-check. Permissions are asked once at app start; checks run by themselves (D27). The car dashboard (8) is the home screen. |
| 2 | **Device** | Chip/SoC, CPU core types and clocks, board, ABIs (32/64-bit), Android version, patch, build and kernel, RAM total and available, low-RAM flag, storage total and free, display (size, density, refresh rates), battery, thermal state. |
| 3 | **Graphics and codecs** | OpenGL ES version and renderer string, Vulkan version and features, every hardware video encoder and decoder (AVC, HEVC, AV1), max sizes and fps, concurrent codec instances (test by opening instances until one fails). |
| 4 | **Cameras** | Camera2 list including physical and external cameras. USB device list with vendor and product ids, interface classes and raw descriptors. A live preview per camera and a still. |
| 5 | **Location** | GNSS status (constellations, satellites used, signal strength), fix accuracy, speed, bearing, raw-measurement support. |
| 6 | **Sensors and inputs** | Full sensor list with ranges, power and the rates actually achieved. Live motion: gravity, acceleration, gyroscope, tilt (pitch and roll), heading and turn rate. Input devices (touch screen, buttons, keyboards, remotes) and a live test: maximum touch points and the last button pressed. |
| 7 | **OBD-II** | Adapter pairing, protocol, supported PIDs, live values, update rate per PID. |
| 8 | **Car dashboard** | Standard cluster look: speedometer, tachometer, coolant gauge, fuel gauge, battery voltage, check-engine light state. Source switch for speed: OBD, GPS or both side by side. Also (owner request, D25): oil temperature or intake air, load, throttle, manifold pressure; lamps for hot engine, battery, low fuel and oil change; trip computer (economy now and average, fuel used, distance, driving and idle time, average and top speed, range); service card (odometer, oil change due in km or days, engine hours). Screen stays on. |
| 8a | **Car settings** | What OBD cannot report: tank size, engine size, fuel type, red line, typical economy, odometer, last oil change and interval. Locked while the car moves. Saved on the tablet only; the car's details can come from the owner's phone over Bluetooth (D157). |
| 9 | **Cross-check** | "Take reading" freezes the app values with a timestamp. The helper enters what the car cluster shows (speed, rpm if shown, coolant position, fuel bars) and may attach a photo. The report shows the difference. |
| 10 | **Stress test** | Records all available cameras at once for a chosen time (default 5 minutes, stop early if too hot), with CPU, memory, thermal, dropped frames and write speed charted. Writes to internal storage or a chosen USB drive. |
| 11 | **Report** | Build and export (see below). |

## Camera details to capture, per camera

- Camera2 id, physical ids, facing (including `LENS_FACING_EXTERNAL`), hardware level, capabilities.
- Sensor physical size, pixel array, active array.
- Focal lengths, apertures, minimum focus distance, hyperfocal distance, and the field of view computed from them.
- `LENS_INTRINSIC_CALIBRATION`, `LENS_DISTORTION`, `LENS_POSE_ROTATION`, `LENS_POSE_TRANSLATION` when present, otherwise "not provided".
- Every stream configuration (format, size, fps range). Check whether the device supports concurrent cameras.
- Car units with wired AHD cameras: ask Camera2 for ids it does not list, list `/dev/video*` nodes and their driver names (never open them), find the maker's camera or 360 app, read camera-related system properties, and run a screen capture test of that app. The report states which road reaches the cameras (D40, `docs/CAMERA-ACCESS.md`).
- For USB cameras without Camera2 support: the UVC descriptors (formats, frame sizes, intervals) read through `UsbManager`. A UVC library is allowed only after the licence check.
- One still per camera, and a 10-second test clip per camera when permitted. Keep both small.

## OBD-II rules

- Adapter: the owner's Vgate iCar Pro 2S (ELM327 v2.3, dual mode). Bluetooth Classic SPP first (`Android-Vlink`, PIN `1234`). BLE as a fallback. No Wi-Fi adapters (they would need the INTERNET permission). Profile and exact command plan: `docs/OBD-ADAPTER.md`.
- Start-up: `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATAT1`, `ATSP0`, `ATI`, `AT@1`, `ATRV`, then `0100`. Only after `0100` answers, `ATDP` and `ATDPN` (record the protocol).
- Read the supported-PID bitmaps (`0100`, `0120`, `0140`, `0160`, `0180`, `01A0`, `01C0`).
- Poll only PIDs the car says it supports. Priority list: `010C` rpm, `010D` speed, `0105` coolant, `0104` engine load, `0111` throttle, `012F` fuel level, `0142` module voltage, `010F` intake air temperature, `0110` airflow, `015C` oil temperature, `0146` ambient temperature, `0133` barometric pressure, `0101` check-engine light and code count, `010B` manifold pressure. Once per session: `011C` OBD standard, `0151` fuel type, `0131` distance since codes cleared, `0121` distance with the check-engine light on.
- Measure single-PID polling, then multi-PID requests (up to 6 PIDs on CAN), and report both rates.
- Read the VIN (`0902`) and stored fault codes (`03`). Read only. Never clear.
- Log every request and response with a timestamp, the decoded value, and the round-trip time. The report must show the achieved update rate per PID.
- If a PID is not supported, say so in plain words. Many cars do not expose fuel level. That is a result, not a bug.
- The OBD-II connector pins (CAN-high on 6, CAN-low on 14, battery on 16) are the adapter's business. The app learns the protocol from the adapter (`ATDP`).

## Logging

One session folder with these files, all timestamped with both the monotonic clock (`elapsedRealtimeNanos`) and wall-clock time.

- `gps.csv`, `sensors_<type>.csv`, `obd.csv`, `obd_raw.log`, `camera_events.log`, `thermal.csv`. The app-wide journal and the problem records are kept apart, in `diagnostics/` (docs/DIAGNOSTICS-PLAN.md).
- [x] A recorder from the first second: crashes (stack and the last 200 journal lines), frozen screens (where the main thread was), closing by itself, all as problem records shown under Settings → Diagnostics and in the report.
- [x] Settings → Diagnostics shows the numbers and charts behind the records and shares, saves or copies them as a report (D173), compact with four cards to a row (D177).
- [x] Reality view → Adjust cameras places each camera by hand with dots, shown as the 3D views paint it, with the joins and each camera's outline (D168–D180). *(Checked on the emulator; still to confirm on the car unit.)*
- [x] Adjust cameras saves each dot by itself, and plays the result beside the editing view with no dots (D184, D185). *(Checked on the emulator; still to confirm on the car unit.)*
- [x] The four cameras meet in one colour in the 3D views and in Adjust cameras: each matched to the others, and each seam shaded by distance from the car (D187, D190, D191). *(Checked on the emulator; still to confirm on the car unit.)*
- [x] Car check: one button runs every automatic test and builds the report; a test that closes the app is named at the next start.
- Keep memory flat: write through buffered streams and reuse buffers. No per-sample object churn in the logging loops.

## Report export

- Folder `Kite-Probe-<date>-<time>-<model>` containing `report.json`, `report.html` (readable, self-contained, no external links), `summary.md` (one page), `manifest.json` (file list with SHA-256), the CSV/log files, stills and test clips.
- Zipped as `Kite-Probe-<date>-<model>.zip`.
- Three ways out: the Android share sheet, a "Save to…" picker (works with USB drives), and a copy kept in `Documents/Kite/`.
- Export options: reduce location precision (default on), leave out VIN (default on), leave out photos and clips (default off).
- The zip holds the newest 3 app runs by default; a switch includes every run. Logs and media on the device stay under 500 MB (D34).
- `report.html` opens with a traffic-light summary of the five questions in "Purpose".

## Acceptance (R0 is done when)

- [x] CI is green, the APK installs on a budget Android tablet, and the manifest has no INTERNET permission. *(Field report 1, 16 Dec 2026: the Play build 0.1.0 installed and ran on the car unit, FlyAudio MT6768, Android 10.)*
- [x] Device, graphics and codec screens show real values. *(Built: Device, Graphics and codecs, codec concurrency test; run automatically at start. Field report 1: real values from the car unit (Mali-G52, hardware H.264/H.265, 3.8 GB).)*
- [ ] Camera screen lists every camera or USB device, previews it, and saves a still. *(Built: Camera2 list with physical lenses, lens data and FOV, concurrent sets, USB devices with UVC formats, preview, stills, 10 s clips. Camera access check for AHD car units: hidden camera ids, video devices, maker camera apps, camera properties, screen capture test of the 360 app. Field report 1: 3 cameras listed through Camera2, no still saved; one camera carries the 360° 2×2 picture, now split into 4 views (plan step 0.7). Still to confirm: stills from every camera.)*
- [ ] GPS and sensors log for 10 minutes without a crash and with flat memory. *(Built: sensor list, rate test, live motion, inputs, Location screen, `gps.csv` and `sensors_<type>.csv` at 20 Hz. First run on a phone (SM-A546B): GPS 1 Hz at 6 m, but sensors came at 122 Hz, now capped at 20 Hz (D33). Field report 1: GPS 2.6 m median, 16 satellites; the unit has no motion sensors at all. Still to confirm: the 10-minute run without a crash.)*
- [ ] OBD connects to an ELM327, shows live speed and rpm, and logs round-trip times. *(Built: Bluetooth connection, USB cable adapters (D65), start-up, polling, reconnect, `obd.csv` and `obd_raw.log`, demo car. Field report 1: not connected; Kite tried the owner's phone (fixed: plan step 0.6) and the adapter was not paired. Still to confirm: the real adapter in the car.)*
- [ ] Cross-check flow works and shows differences between app and car cluster. *(Built: Take reading, car values, saved list with differences, in the report. Still to do: photo of the car dashboard inside the cross-check.)*
- [ ] Stress test runs and records its charts. *(Built: all cameras at once, thermal.csv, live charts, stops when too hot, USB drive target, free-space check. Phone run: back camera 1080p at 30.8 fps and 1.0 MB/s; a phone opens only one camera at a time. Still to confirm on the tablet.)*
- [x] The report exports to a zip, the share sheet and a USB drive, and `report.html` opens on a phone. *(Built: zip with report.html, report.json, summary.md, tablet report, manifest SHA-256, all logs by run; share, Save to, Documents/Kite copy; location and VIN redaction on by default. Field report 1: the zip came back from the car unit; a crash file of an older run was missing, fixed in plan step 0.1.)*
- [ ] A helper in India has run `docs/FIELD-TEST-GUIDE.md` once and sent the zip back.
