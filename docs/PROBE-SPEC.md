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
| 1 | **Start** | Checklist of all checks with status (not run, ok, partial, failed). A "Run all" button and a permission helper that asks for each permission with a plain explanation. |
| 2 | **Device** | Chip/SoC, board, ABI, Android version and patch, RAM total and available, storage total and free, display (size, density, refresh rates), battery, thermal state. |
| 3 | **Graphics and codecs** | OpenGL ES version and renderer string, Vulkan version and features, every hardware video encoder and decoder (AVC, HEVC, AV1), max sizes and fps, concurrent codec instances (test by opening instances until one fails). |
| 4 | **Cameras** | Camera2 list including physical and external cameras. USB device list with vendor and product ids, interface classes and raw descriptors. A live preview per camera and a still. |
| 5 | **Location** | GNSS status (constellations, satellites used, signal strength), fix accuracy, speed, bearing, raw-measurement support. |
| 6 | **Sensors** | Full sensor list with ranges and the rates actually achieved. |
| 7 | **OBD-II** | Adapter pairing, protocol, supported PIDs, live values, update rate per PID. |
| 8 | **Car dashboard** | Standard cluster look: speedometer, tachometer, coolant gauge, fuel gauge, battery voltage, check-engine light state. Source switch for speed: OBD, GPS or both side by side. |
| 9 | **Cross-check** | "Take reading" freezes the app values with a timestamp. The helper enters what the car cluster shows (speed, rpm if shown, coolant position, fuel bars) and may attach a photo. The report shows the difference. |
| 10 | **Stress test** | Records all available cameras at once for a chosen time (default 5 minutes, stop early if too hot), with CPU, memory, thermal, dropped frames and write speed charted. Writes to internal storage or a chosen USB drive. |
| 11 | **Report** | Build and export (see below). |

## Camera details to capture, per camera

- Camera2 id, physical ids, facing (including `LENS_FACING_EXTERNAL`), hardware level, capabilities.
- Sensor physical size, pixel array, active array.
- Focal lengths, apertures, minimum focus distance, hyperfocal distance, and the field of view computed from them.
- `LENS_INTRINSIC_CALIBRATION`, `LENS_DISTORTION`, `LENS_POSE_ROTATION`, `LENS_POSE_TRANSLATION` when present, otherwise "not provided".
- Every stream configuration (format, size, fps range). Check whether the device supports concurrent cameras.
- For USB cameras without Camera2 support: the UVC descriptors (formats, frame sizes, intervals) read through `UsbManager`. A UVC library is allowed only after the licence check.
- One still per camera, and a 10-second test clip per camera when permitted. Keep both small.

## OBD-II rules

- Adapters: Bluetooth Classic ELM327 first. Bluetooth LE and Wi-Fi adapters come later.
- Start-up: `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP0`, then `ATDP` (record the protocol) and `ATRV` (adapter voltage).
- Read the supported-PID bitmaps (`0100`, `0120`, `0140`, `0160`, `0180`, `01A0`, `01C0`).
- Poll only PIDs the car says it supports. Priority list: `010C` rpm, `010D` speed, `0105` coolant, `0104` engine load, `0111` throttle, `012F` fuel level, `0142` module voltage, `010F` intake air temperature, `0110` airflow, `015C` oil temperature, `0146` ambient temperature, `0133` barometric pressure.
- Read the VIN (`0902`) and stored fault codes (`03`). Read only. Never clear.
- Log every request and response with a timestamp, the decoded value, and the round-trip time. The report must show the achieved update rate per PID.
- If a PID is not supported, say so in plain words. Many cars do not expose fuel level. That is a result, not a bug.
- The OBD-II connector pins (CAN-high on 6, CAN-low on 14, battery on 16) are the adapter's business. The app learns the protocol from the adapter (`ATDP`).

## Logging

One session folder with these files, all timestamped with both the monotonic clock (`elapsedRealtimeNanos`) and wall-clock time.

- `gps.csv`, `sensors_<type>.csv`, `obd.csv`, `obd_raw.log`, `camera_events.log`, `thermal.csv`, `app.log`.
- A crash handler that writes the stack trace and the last 200 log lines to `crash-<time>.txt` and shows it in the report on the next start.
- Keep memory flat: write through buffered streams and reuse buffers. No per-sample object churn in the logging loops.

## Report export

- Folder `Kite-Probe-<date>-<time>-<model>` containing `report.json`, `report.html` (readable, self-contained, no external links), `summary.md` (one page), `manifest.json` (file list with SHA-256), the CSV/log files, stills and test clips.
- Zipped as `Kite-Probe-<date>-<model>.zip`.
- Three ways out: the Android share sheet, a "Save to…" picker (works with USB drives), and a copy kept in `Documents/Kite/`.
- Export options: reduce location precision (default on), leave out VIN (default on), leave out photos and clips (default off).
- `report.html` opens with a traffic-light summary of the five questions in "Purpose".

## Acceptance (R0 is done when)

- [ ] CI is green, the APK installs on a budget Android tablet, and the manifest has no INTERNET permission. *(CI green and the offline check passes since the skeleton. Still to confirm: install on the tablet.)*
- [ ] Device, graphics and codec screens show real values. *(Built in P2: Device, Graphics and codecs, codec concurrency test. Still to confirm: real values on the tablet.)*
- [ ] Camera screen lists every camera or USB device, previews it, and saves a still.
- [ ] GPS and sensors log for 10 minutes without a crash and with flat memory.
- [ ] OBD connects to an ELM327, shows live speed and rpm, and logs round-trip times.
- [ ] Cross-check flow works and shows differences between app and car cluster.
- [ ] Stress test runs and records its charts.
- [ ] The report exports to a zip, the share sheet and a USB drive, and `report.html` opens on a phone.
- [ ] A helper in India has run `docs/FIELD-TEST-GUIDE.md` once and sent the zip back.
