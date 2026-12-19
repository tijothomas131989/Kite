---
name: obd-elm327
description: Rules, formulas and test data for talking to a car through an ELM327 OBD-II adapter. Use when writing or testing OBD code in Kite.
---

# ELM327 / OBD-II

## Safety: read only

Allowed: `AT…` adapter commands, Mode `01` (live data), Mode `03` (stored fault codes), Mode `09` PID `02` (VIN). Anything else is forbidden. Never send Mode `04` (clear codes), `07`, `08`, `0A` or vendor commands. Add a guard function that rejects any other request, and a unit test for it.

## Our adapter

Vgate iCar Pro 2S: ELM327 v2.3 compatible, dual mode. On Android use Bluetooth Classic SPP (name `Android-Vlink`, PIN `1234`, UUID `00001101-0000-1000-8000-00805F9B34FB`). BLE is only a fallback, discovered at run time. Full profile and the exact command plan: `docs/OBD-ADAPTER.md`. That page is the allow-list; keep it and the guard in sync.

## Start-up

`ATZ` (or `ATD` when a clone dropped the link on `ATZ`, D79), `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATAT1`, `ATSP0`, `ATI`, `AT@1`, `ATRV`, then `0100`. Only after `0100` has answered, record `ATDP` and `ATDPN` (before that they only say "AUTO"). Wait for the `>` prompt after every command. Handle `SEARCHING...`, `NO DATA`, `UNABLE TO CONNECT`, `BUS INIT: ERROR`, `?` and `STOPPED`. Use timeouts. Reconnect with a back-off when the link drops.

## Supported-PID bitmaps

`0100`, `0120`, `0140`, `0160`, `0180`, `01A0`, `01C0` each return 4 bytes. Bit 7 of byte 1 is PID +01, down to bit 0 of byte 4 for PID +20. The last bit says whether the next block exists.

## Decoding (A, B = first and second data byte after the `41 xx` header)

| PID | Meaning | Formula | Unit |
|-----|---------|---------|------|
| 0101 | Monitor status | MIL (check-engine light) = bit 7 of A; stored code count = A & 0x7F | on/off, count |
| 0104 | Engine load | A × 100 / 255 | % |
| 0105 | Coolant temperature | A − 40 | °C |
| 010C | Engine speed | (A × 256 + B) / 4 | rpm |
| 010D | Vehicle speed | A | km/h |
| 010B | Intake manifold pressure | A | kPa |
| 010F | Intake air temperature | A − 40 | °C |
| 0110 | Air flow (MAF) | (A × 256 + B) / 100 | g/s |
| 0111 | Throttle position | A × 100 / 255 | % |
| 011C | OBD standard | A (code, store raw) | — |
| 011F | Run time since start | A × 256 + B | s |
| 0121 | Distance with MIL on | A × 256 + B | km |
| 012F | Fuel level | A × 100 / 255 | % |
| 0131 | Distance since codes cleared | A × 256 + B | km |
| 0133 | Barometric pressure | A | kPa |
| 0142 | Control module voltage | (A × 256 + B) / 1000 | V |
| 0146 | Ambient air temperature | A − 40 | °C |
| 0151 | Fuel type | A (code, store raw) | — |
| 015C | Engine oil temperature | A − 40 | °C |

## Test vectors (use in unit tests)

| Reply text | Expected |
|------------|----------|
| `41 0C 1A F8` | 1726 rpm |
| `41 0D 3C` | 60 km/h |
| `41 05 7B` | 83 °C |
| `41 11 80` | 50.2 % (128 × 100 / 255) |
| `41 42 38 A4` | 14.5 V |
| `41 00 BE 3F A8 13` | PIDs 01, 03, 04, 05, 06, 07, 0B, 0C, 0D, 0E, 0F, 10, 11, 13, 15, 1C, 1F, 20 supported |
| `41 01 83 07 65 04` | MIL on, 3 stored codes |
| `41 01 00 07 65 04` | MIL off, 0 stored codes |
| `41 0B 64` | 100 kPa |
| `41 31 01 F4` | 500 km |
| `NO DATA` | not supported or no answer (not an error) |

Also test: replies with spaces removed (`410C1AF8`), echo lines, multi-line (CAN) replies, a leading `SEARCHING...`, and a response for the wrong PID.

## Timing

Log the round-trip time for each request. Adapters are slow (often 20 to 60 requests per second at best). Poll fast PIDs (speed, rpm) more often than slow ones (temperatures). Report the achieved rate per PID.

On CAN, ELM327 v2.x accepts up to 6 PIDs in one Mode 01 request (`010C0D11`). The reply holds each PID byte followed by its data. Measure single-PID polling first, then multi-PID, and report both. Fall back to single PIDs on `NO DATA` or a reply that does not parse.

## Notes for Indian small cars

Older models use KWP2000 or ISO 9141 and may expose few PIDs. Newer ones use CAN (ISO 15765-4). Fuel level, oil temperature and ambient temperature are often missing. Treat "not supported" as a normal result.
