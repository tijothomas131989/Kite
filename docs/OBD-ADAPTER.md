# OBD-II adapter: Vgate iCar Pro 2S

The owner bought this adapter (Amazon.in ASIN `B0D6Y884YC`, brand JUTA/Vgate, "Upgraded Version of iCar Pro"). This page is what the Probe needs to know about it, and the exact commands Kite sends.

Research date: 2026-12-10. Sources are listed at the end. The sources disagree in places; **the Probe logs what the real unit says**, and that settles it.

## What it is

| Item | What the sources say | Confidence |
|------|----------------------|------------|
| Type | ELM327-compatible OBD-II adapter, plugs into the car's diagnostic port | High |
| Command set | "Compatible with ELM327 command V2.3" | Medium (listings, not a datasheet) |
| Radio | **Dual mode**: Bluetooth Classic (SPP) for Android/Windows, Bluetooth LE for iPhone. Marketed as Bluetooth 5.2; one manual says "BT3.0 / BLE4.0 dual module" | High for dual mode, low for the version number |
| Android name | `Android-Vlink` (one manual also mentions "Vgate" or "iCar Pro 2S") | High |
| Android PIN | `1234` (one manual also mentions `0000`) | High |
| BLE (iPhone) | No system pairing; apps connect directly. Probably shows as `IOS-Vlink` | Medium |
| Car protocols | ISO 15765-4 CAN (11/29-bit, 250/500 kbit/s), ISO 14230-4 KWP2000, ISO 9141-2, SAE J1850 VPW and PWM | Medium |
| Power | About 34 mA working, about 3 mA asleep. Sleeps by itself when the car is off and wakes on car activity | Medium |
| Voltage | 12 V cars only. **Not for 24 V vehicles** | High |
| Firmware | Updatable through Vgate's own phone app (needs internet). Kite never touches firmware | High |
| Other apps that work | Car Scanner, Torque, OBD Auto Doctor, AflaOBD, BimmerCode, Carista, JScan | High |

**What this means for Kite:** the Probe spec already says "Bluetooth Classic ELM327 first". That is exactly how this adapter talks to Android. No vendor app or SDK is needed: Kite speaks the standard ELM327 text protocol.

## How the Probe connects

1. **Pairing (once, by the helper):** tablet Settings → Bluetooth → `Android-Vlink` → PIN `1234`. The field test guide already says this.
2. **Kite lists bonded devices** and the helper picks the adapter. The Probe records the name and MAC address in the report (the MAC is redacted with the VIN option, as it identifies the adapter).
3. **Connect** with an RFCOMM socket to the Serial Port Profile UUID `00001101-0000-1000-8000-00805F9B34FB`. If that fails, retry once with the insecure variant (some cheap stacks need it), then report the error in plain words.
4. **BLE fallback (later, only if Classic fails on the head unit):** scan for the adapter, discover its GATT services and pick the one with a notify and a write characteristic. Community code names three layouts used by these adapters: service `E7810A71-73AE-499D-8C15-FAA9AEF0C3F2` / characteristic `BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F`, service `FFF0` (notify `FFF1`, write `FFF2`) and service `FFE0` / `FFE1`. Do **not** hard-code one: discover and log the whole GATT table.

Android permissions: `BLUETOOTH_CONNECT` (and `BLUETOOTH_SCAN` for BLE) on Android 12+; `BLUETOOTH`, `BLUETOOTH_ADMIN` up to Android 11. No location permission is needed for bonded Classic devices.

Risk recorded earlier: on some aftermarket car tablets the Bluetooth chip only handles phone calls. If `Android-Vlink` never shows up or the socket never opens, the Probe must say so. The alternative is a USB OBD adapter (not Wi-Fi, because that would need the INTERNET permission).

## Commands Kite sends

Every command ends with `\r`. After each one, read until the `>` prompt, with a timeout. Everything sent and received is logged with both clocks in `obd_raw.log`.

### 1. Adapter set-up (AT commands, talk only to the adapter)

| Command | Why | Expected reply |
|---------|-----|----------------|
| `ATZ` | Reset the adapter | `ELM327 v2.3` (or similar), wait about 1 s |
| `ATD` | Settings back to defaults, no reboot. Used instead of `ATZ` after a try where the link broke during start-up: some clones drop Bluetooth on `ATZ` (D79) | `OK` |
| `ATE0` | Echo off | `OK` |
| `ATL0` | No linefeeds | `OK` |
| `ATS0` | No spaces (shorter replies, faster) | `OK` |
| `ATH0` | No headers (turned on later only for multi-ECU replies, see below) | `OK` |
| `ATAT1` | Adaptive timing, normal | `OK` |
| `ATSP0` | Automatic protocol search | `OK` |
| `ATI` | Chip version, for the report | `ELM327 v2.3` |
| `AT@1` | Device description, for the report | Vendor text or `?` |
| `ATRV` | Car battery voltage at the port | `12.6V` |

### 2. First contact with the car (Mode 01)

| Command | Why |
|---------|-----|
| `0100` | Supported PIDs 01–20. The first one triggers the protocol search (`SEARCHING...`, can take up to about 10 s) |
| `ATDP`, `ATDPN` | Protocol found (name and number), for the report |
| `0120`, `0140`, `0160`, `0180`, `01A0`, `01C0` | The remaining supported-PID bitmaps, each only if the previous one says the next block exists |

### 3. Live data (Mode 01, only PIDs the car says it supports)

| PID | Meaning | Poll group |
|-----|---------|------------|
| `010C` | Engine rpm | Fast (every cycle) |
| `010D` | Vehicle speed | Fast |
| `0111` | Throttle position | Fast |
| `0104` | Engine load | Medium (every 4th cycle) |
| `0110` | Air flow (MAF) | Medium |
| `010B` | Intake manifold pressure (MAP), used when there is no MAF | Medium |
| `0142` | Control module voltage | Slow (about every 2 s) |
| `0105` | Coolant temperature | Slow |
| `010F` | Intake air temperature | Slow |
| `012F` | Fuel level | Slow |
| `015C` | Engine oil temperature | Slow |
| `0146` | Ambient air temperature | Slow |
| `0133` | Barometric pressure | Slow |
| `015E` | Engine fuel rate (L/h). Best source for fuel economy; few cars have it | Medium |
| `01A6` | Odometer. Newer cars only; when present it replaces Kite's own odometer | Slow |
| `0101` | **Check-engine light (MIL) and number of stored codes.** Needed for the dashboard's check-engine light | Slow |
| `011C` | Which OBD standard the car follows (for the report) | Once |
| `0151` | Fuel type (for the report) | Once |
| `0131` | Distance since codes were cleared (for the report) | Once |
| `0121` | Distance with the check-engine light on (for the report) | Once |

ELM327 v2.x can take several PIDs in one request on CAN (up to 6, for example `010C0D11`). The Probe measures single-PID polling first (the baseline the spec asks for), then tries multi-PID requests and reports both rates. It falls back automatically if the car answers `NO DATA` or garbage.

### 4. Identity and faults (read only)

| Command | Why |
|---------|-----|
| `0902` | VIN (multi-frame reply; `ATH1` may be needed for some cars, then back to `ATH0`) |
| `03` | Stored fault codes |

### Never sent

`04` (clear codes), `07`, `08`, `0A`, Mode `02`, `05`, `06`, any UDS/manufacturer service (`10`, `22`, `27`, `2E`, `31`, `3E`…), `ATMA` (monitor all), `ATBRD` (baud change), `ATPP` (programmable parameters), `ATWS` and anything else not in the lists above. The guard function in code rejects every request not on the allow-list, with a unit test.

## What the field report must record about the adapter

`ATI` and `AT@1` text, Bluetooth name, Classic or BLE, connect time, `ATRV` voltage, `ATDP`/`ATDPN` protocol, supported PIDs, achieved rate per PID (single and multi-PID), round-trip median, every error string (`NO DATA`, `CAN ERROR`, `BUS INIT: ERROR`, `?`, `STOPPED`, `UNABLE TO CONNECT`), and whether the adapter fell asleep during the test.

## Things the helper should know

- Leave the adapter plugged in only while testing. It sleeps at about 3 mA, but an Indian small-car battery left for weeks is still at risk.
- Do not update the adapter's firmware during the test period.
- Do not use any app's "clear codes" button.

## Sources

- Amazon.in listing, ASIN B0D6Y884YC: https://www.amazon.in/Vgate-iCar-Pro-2S-Diagnostic/dp/B0D6Y884YC
- Same ASIN on Amazon.com: https://www.amazon.com/Vgate-iCar-Pro-2S-Diagnostic/dp/B0D6Y884YC
- Vgate shop page, iCar Pro 2S (pairing name and PIN): https://vgatemall.com/products-detail/i-80
- OBDII365, connecting the iCar Pro 2S with apps: https://www.obdii365.com/service/connect-vgate-icar-pro-2s-with-app.html
- OBDII365 blog, Android apps: http://blog.obdii365.com/2024/09/12/how-to-use-vgate-icar-pro-2s-with-android-app/
- Vgate forum thread on Android 13 pairing: https://forum.vgatemall.com/printthread.php?tid=9317
- Manuals (third-party copies): https://manuals.plus/asin/B0CYZRMCK9, https://manuals.plus/ae/1005007188425134, https://manuals.plus/ae/1005007474775451
- Retailer specs (protocols, sleep): https://www.astools.eu/products/vgate-icar-pro-2s-elm327-interface-bluetooth-5-3
- BLE layouts seen in community code: https://github.com/Blend0963/obd2mqtt/pull/1, https://mlog.club/article/912205
- Compatibility notes: https://skanyx.com/scanner-compatibility/vgate

The full pages could not be fetched from the build sandbox (blocked hosts); facts come from search summaries of these pages. The real unit's answers in the first field report replace anything here.
