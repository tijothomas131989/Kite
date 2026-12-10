---
name: obd-elm327
description: Rules, formulas and test data for talking to a car through an ELM327 OBD-II adapter. Use when writing or testing OBD code in Kite.
---

# ELM327 / OBD-II

## Safety: read only

Allowed: `AT…` adapter commands, Mode `01` (live data), Mode `03` (stored fault codes), Mode `09` PID `02` (VIN). Anything else is forbidden. Never send Mode `04` (clear codes), `07`, `08`, `0A` or vendor commands. Add a guard function that rejects any other request, and a unit test for it.

## Start-up

`ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP0`, then `0100`. Record `ATDP` (protocol) and `ATRV` (voltage). Wait for the `>` prompt after every command. Handle `SEARCHING...`, `NO DATA`, `UNABLE TO CONNECT`, `BUS INIT: ERROR`, `?` and `STOPPED`. Use timeouts. Reconnect with a back-off when the link drops.

## Supported-PID bitmaps

`0100`, `0120`, `0140`, `0160`, `0180`, `01A0`, `01C0` each return 4 bytes. Bit 7 of byte 1 is PID +01, down to bit 0 of byte 4 for PID +20. The last bit says whether the next block exists.

## Decoding (A, B = first and second data byte after the `41 xx` header)

| PID | Meaning | Formula | Unit |
|-----|---------|---------|------|
| 0104 | Engine load | A × 100 / 255 | % |
| 0105 | Coolant temperature | A − 40 | °C |
| 010C | Engine speed | (A × 256 + B) / 4 | rpm |
| 010D | Vehicle speed | A | km/h |
| 010F | Intake air temperature | A − 40 | °C |
| 0110 | Air flow (MAF) | (A × 256 + B) / 100 | g/s |
| 0111 | Throttle position | A × 100 / 255 | % |
| 011F | Run time since start | A × 256 + B | s |
| 012F | Fuel level | A × 100 / 255 | % |
| 0133 | Barometric pressure | A | kPa |
| 0142 | Control module voltage | (A × 256 + B) / 1000 | V |
| 0146 | Ambient air temperature | A − 40 | °C |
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
| `NO DATA` | not supported or no answer (not an error) |

Also test: replies with spaces removed (`410C1AF8`), echo lines, multi-line (CAN) replies, a leading `SEARCHING...`, and a response for the wrong PID.

## Timing

Log the round-trip time for each request. Adapters are slow (often 20 to 60 requests per second at best). Poll fast PIDs (speed, rpm) more often than slow ones (temperatures). Report the achieved rate per PID.

## Notes for Indian small cars

Older models use KWP2000 or ISO 9141 and may expose few PIDs. Newer ones use CAN (ISO 15765-4). Fuel level, oil temperature and ambient temperature are often missing. Treat "not supported" as a normal result.
