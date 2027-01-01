# Probe report — `report.json` schema (version 1)

Keep the field names stable. Later phases read these files. Unknown values are `null`, never an invented default. Every section carries `status` (`ok`, `partial`, `failed`, `not_run`) and `notes` (plain words).

```jsonc
{
  "schema": 1,
  "createdAt": "2026-12-10T10:15:00+05:30",
  "app": { "version": "0.1.0", "commit": "abc1234" },
  "options": { "reduceLocation": true, "omitVin": true, "omitMedia": false },
  "device": {
    "status": "ok", "notes": "",
    "manufacturer": "", "model": "", "soc": "", "board": "", "abis": [],
    "android": { "release": "", "sdk": 0, "securityPatch": "" },
    "cpu": { "cores": 0, "maxFreqMhz": [], "coreTypes": ["4x Cortex-A55"], "features": [] },
    "abis64": [], "abis32": [],
    "os": { "fingerprint": "", "buildId": "", "incremental": "", "buildType": "", "kernel": "",
            "device": "", "product": "", "hardware": "", "bootloader": "", "mediaPerformanceClass": null },
    "lowRamDevice": false,
    "features": [],
    "ramTotalMb": 0, "ramAvailableMb": 0, "memoryClassMb": 0,
    "storage": { "totalMb": 0, "freeMb": 0 },
    "display": { "widthPx": 0, "heightPx": 0, "densityDpi": 0, "refreshRates": [] },
    "battery": { "present": true, "percent": 0, "charging": false },
    "usbHost": true,
    "thermalStatus": "none | light | moderate | severe | critical | emergency | shutdown"
  },
  "graphics": {
    "status": "ok", "notes": "",
    "gles": { "version": "", "renderer": "", "vendor": "", "maxSupported": "3.2" },
    "vulkan": { "version": "", "features": [] },
    "codecs": [
      { "name": "", "mime": "", "encoder": true, "hardware": true,
        "maxWidth": 0, "maxHeight": 0, "maxFps": 0, "maxInstances": 0,
        "maxFps1080p": null,
        "instancesOpened": null, "instancesTestSize": null, "instancesStopReason": null }
    ]
  },
  "cameras": {
    "status": "ok", "notes": "",
    "connectionGuess": "usb-uvc | camera2-external | single-multiplexed | unknown",
    "concurrentCameraSets": [],
    "list": [
      {
        "id": "", "physicalIds": [], "facing": "", "hardwareLevel": "",
        "sensor": { "physicalMm": [0, 0], "pixelArray": [0, 0] },
        "lens": { "focalLengthsMm": [], "apertures": [], "minFocusDistance": 0,
                  "fovDegrees": null, "intrinsic": null, "distortion": null, "pose": null },
        "streams": [ { "format": "", "width": 0, "height": 0, "fpsRanges": [] } ],
        "stillFile": "media/cam0.jpg", "clipFile": null
      }
    ],
    "usbDevices": [
      { "vendorId": 0, "productId": 0, "name": "", "classes": [], "descriptorHex": "" }
    ]
  },
  "location": {
    "status": "ok", "notes": "",
    "constellations": [], "satellitesUsedMax": 0, "accuracyMetersMedian": 0,
    "rawMeasurements": false, "samples": 0, "file": "gps.csv"
  },
  "sensors": {
    "status": "ok", "notes": "",
    "list": [ { "type": "", "typeId": 0, "name": "", "vendor": "", "version": 0, "range": 0, "resolution": 0,
                "powerMa": 0, "minDelayUs": 0, "maxDelayUs": 0, "reportingMode": "continuous",
                "wakeUp": false, "fifoMaxEvents": 0,
                "achievedHz": 0, "file": "sensors_accelerometer.csv" } ],
    "rateTestSec": 5
  },
  "inputs": {
    "status": "ok", "notes": "",
    "touchscreen": "multi-touch, 5 or more points",
    "devices": [ { "name": "", "vendorId": 0, "productId": 0, "sources": ["touchscreen"],
                   "keyboardType": "none", "external": false, "virtual": false } ],
    "maxTouchPointsSeen": null,
    "keysPressed": []
  },
  "obd": {
    "status": "ok", "notes": "",
    "adapter": { "name": "", "voltage": 0.0, "protocol": "" },
    "vin": null,
    "supportedPids": [],
    "pids": [ { "pid": "010C", "name": "rpm", "unit": "rpm", "supported": true,
                "samples": 0, "achievedHz": 0.0, "roundTripMsMedian": 0 } ],
    "faultCodes": [],
    "file": "obd.csv", "rawFile": "obd_raw.log"
  },
  "crossCheck": [
    { "at": "", "app": { "speedObd": 0, "speedGps": 0, "rpm": 0, "coolantC": 0, "fuelPercent": 0 },
      "car": { "speed": 0, "rpm": null, "coolantPosition": "", "fuelBars": null, "fuelBarsTotal": null },
      "photo": null, "differenceNotes": "" }
  ],
  "stress": {
    "status": "ok", "notes": "",
    "durationSec": 0, "stoppedEarlyReason": null, "camerasRecorded": 0,
    "droppedFrames": 0, "avgFps": [], "writeMBps": { "avg": 0, "min": 0 },
    "peakThermalStatus": "", "memoryPeakMb": 0, "file": "thermal.csv"
  },
  "answers": {
    "q1Tablet": "green | amber | red",
    "q2Cameras": "green | amber | red",
    "q3Obd": "green | amber | red",
    "q4GpsSensors": "green | amber | red",
    "q5Stress": "green | amber | red | none (not in this build: the Play build has no stress test)"
  }
}
```

## Field notes

- `notes`: plain words, one finding per line (`\n`). Each line says which reading is missing and why.
- `device.soc`: from Android on 12 and newer, otherwise the `Hardware` line of `/proc/cpuinfo`, otherwise `Build.HARDWARE`. `notes` says which.
- `device.cpu.maxFreqMhz`: the distinct maximum clock of each core cluster, lowest first.
- `device.battery.present`: `false` on units with no battery, such as car head units.
- `device.thermalStatus`: `null` below Android 10.
- `graphics.gles.version`: the `GL_VERSION` string from a real context. `maxSupported`: what the system declares.
- `graphics.vulkan.features`: every Vulkan system feature as `name=version`.
- `graphics.codecs`: video codecs only, aliases left out. `hardware` is guessed from the name below Android 10 (`notes` says so). `maxInstances` is what the codec claims. `instancesOpened` is measured by the concurrency test, at `instancesTestSize`, and `instancesStopReason` says why it stopped. All three stay `null` if the test was not run.

- `device.cpu.coreTypes`: from the `CPU implementer` and `CPU part` lines of `/proc/cpuinfo` (Arm part numbers). Unknown parts keep their raw ids.
- `device.features`: every system feature the device declares (for example `android.hardware.camera.external`).
- `sensors.list[].achievedHz`: measured by the rate test (every continuous sensor at its fastest rate for `rateTestSec` seconds). `null` if the test was not run.
- `inputs`: input devices from Android's InputDevice list. `maxTouchPointsSeen` and `keysPressed` come from the live test on the Sensors screen (button names and the device that sent them, never typed text).

- A section whose check never ran is `null` (for example `stress` before the stress test).
- `cameras.list[]` also has `capabilities`, `physical` (a lens behind a logical camera), `notes`, `sensor.activeArray`, `sensor.orientation`, `lens.hyperfocalDistance`, `lens.fovVerticalDegrees`, `lens.fovDiagonalDegrees`; streams have `maxFps`. `fovDegrees` is horizontal, for the shortest focal length, across the active array. Focus distances are in dioptres (0 = fixed focus).
- `cameras.usbDevices[]` also has `manufacturer`, `product` and `videoFormats` (from UVC descriptors, for example "MJPEG 1280x720 @30"). `descriptorHex` is null until the user allows access.
- `cameras.externalCameraFeature`: whether the tablet declares `android.hardware.camera.external`.
- `cameras.access` (D40): `road` (`direct`, `hidden-ids`, `usb`, `screen-capture`, `try-screen-capture`, `none`), `advice`, `hiddenIds` (ids that answer but Android does not list; those cameras are also in `list` with a note), `videoNodes[]` (`path`, `name` from sysfs, `exists`, `readable`, `writable`), `cameraApps[]` (`packageName`, `label`, `version`), `systemProps` (camera, AHD, 360 and reverse-gear properties; identifiers removed), `screenCapture` (`width`, `height`, `seconds`, `frames`, `fps`, `meanLuma` 0–255, `appOpened`, `stillFile` `media/screen-capture.jpg`, `problem`) or null if the test was not run. A new field, so `schema` stays 1.
- `obd.adapter` also has `elmVersion`, `protocolNumber`, `multiPidWorks`; `obd.pids[]` has `noDataCount`; `obd.demo` is true when the values came from the demo car (then `q3Obd` is red).
- `stress` also has `plannedSec`, `target` (internal or usb), `cameras[]` (per camera: size, target fps, frames, failed frames, average fps, bytes, problem), `cpuPeakPercent` (this app only), `batteryTempPeakC`, `thermalHeadroomPeak`. `thermal.csv` columns: thermal_status, thermal_headroom, battery_c, cpu_percent, pss_mb, avail_mb, free_mb, write_mbps, fps_per_camera (`;`-separated).
- `answers.why`: one plain sentence per question. `crashes`: recorded crashes, one line each, newest first. `unexpectedStops`: the other recorded problems (screen frozen, closed by itself, native crash). Each has a file in `diagnostics/problems/`. `testRun`: what each step of the last "Run all" in Car check gave, one line each. `carProfile`: car settings as entered.
- Zip layout: `<root>/report.html`, `report.json`, `summary.md`, `tablet-report.html`, `manifest.json`, `diagnostics/journal-<n>.log` and `diagnostics/problems/<n>-<kind>.txt` (always all of them), `logs/<run>/…`, `logs/crashes/<run>-<file>` (crash files of older app versions in runs not included), `media/<run>/…`. A journal line is `UTC time, r<run number> +<seconds since start> <tag>: <message>`; run numbers order runs even when a device without a battery has the wrong clock.

Fields added before the first field report (`cpu`, `abis64`, `abis32`, `os`, `lowRamDevice`, `features`, `thermalStatus`, `battery.present`, `gles.maxSupported`, `maxFps1080p`, `instances*`, the extra sensor fields and the `inputs` section, and everything listed above) keep `schema` at 1, because no version-1 report existed before them.

## CSV conventions

First line is a header. Columns always start with `elapsed_ns` (monotonic) and `wall_iso` (wall-clock). Use `.` as the decimal separator. One row per sample. UTF-8, `\n` line ends.

## Redaction

- `reduceLocation`: round latitude and longitude to 3 decimals (about 110 m) in every file.
- `omitVin`: write `null` for `vin` and remove the VIN from `obd_raw.log`.
- `omitMedia`: skip stills, clips and cross-check photos.
