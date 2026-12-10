# Prompts for Claude Code (phone)

Paste one at a time, in order. Wait for CI to go green and test the APK before the next one. Each prompt assumes Claude has read `CLAUDE.md`.

## P0 — Orientation (no code)

> Read CLAUDE.md and everything in docs/. In 10 short lines, tell me what the Probe is, what you will build first, and anything in the spec that is unclear or risky. Do not write code yet.

## P1 — Project skeleton

> Create the Android project for the Kite Probe: Gradle Kotlin DSL with a version catalog, one `app` module, Jetpack Compose, package `app.kite.probe`, minSdk 26, compileSdk 35, no INTERNET permission. The Start screen shows the app name, version and commit. Make the CI workflow go green and produce an APK artifact. Use a branch `r0/skeleton` and open a PR. Tell me how to download and install the APK on the tablet.

## P2 — Device, graphics, codecs

> Build the Device and Graphics-and-codecs screens from docs/PROBE-SPEC.md. Put all data gathering in plain Kotlin classes that return the data model from docs/PROBE-REPORT-SCHEMA.md, with unit tests for the parts that do not need a device. Show a clear "not available" for anything the tablet does not provide.

## P3 — Cameras and USB

> Build the Cameras screen: Camera2 inventory with every field in the spec, USB device list with raw descriptors, live preview per camera, and a still per camera. Work out `connectionGuess` and explain it in plain words. If the tablet shows only one camera, say so clearly. Tell me which fields you could not fill and why.

## P4 — Location and sensors logging

> Build the Location and Sensors screens and the CSV loggers with both clocks. Keep memory flat while logging for 10 minutes. Add a unit test for the CSV writer.

## P5 — OBD-II

> First write the ELM327 response parser and PID decoders in pure Kotlin, with unit tests using the sample data in `.claude/skills/obd-elm327/SKILL.md`. Then build the Bluetooth Classic connection, the start-up sequence, supported-PID discovery, polling with round-trip timing, VIN and fault-code reading. Read only. Add a "simulated adapter" mode that replays a recorded text file, so the screens can be checked without a car.

## P6 — Dashboard and cross-check

> Build the Car dashboard screen (speedometer, tachometer, coolant, fuel, voltage, check-engine light) with a switch for OBD or GPS speed, and the Cross-check screen. It must be readable at a glance and have large touch targets. Support landscape tablets.

## P7 — Report export

> Build the Report screen and exporter exactly as in the spec and schema: folder, zip, report.json, report.html, summary.md, manifest with SHA-256, share sheet, "Save to…" for USB, a copy in Documents/Kite. Add the redaction options. Add unit tests for the redaction and manifest code.

## P8 — Stress test

> Build the Stress test: record all available cameras at once with hardware encoders, log thermal, CPU, memory, dropped frames and write speed once a second, stop early when the thermal status is severe, and put the results in the report. Be careful with memory: reuse buffers.

## P9 — Field-ready

> Review everything against the Acceptance list in docs/PROBE-SPEC.md. Fix gaps. Add an in-app "How to test" page that follows docs/FIELD-TEST-GUIDE.md. Tag `v0.1.0` so the APK appears under Releases. Give me a one-screen summary of what is done and what is not.

## After the field report

Send me the zip. Together we read `summary.md`, answer the open questions in `docs/DECISIONS.md` (O1, O2), and write the R1 Recorder brief.
