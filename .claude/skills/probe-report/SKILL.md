---
name: probe-report
description: Rules for the Kite Probe report, CSV logs and export. Use when touching logging, report building, redaction or export.
---

# Probe report and logs

Source of truth: `docs/PROBE-REPORT-SCHEMA.md` and the "Logging" and "Report export" sections of `docs/PROBE-SPEC.md`. Read both before changing anything here.

## Rules

- Field names are stable. A new field is allowed, a rename is not. If the schema changes, bump `schema` and update the doc in the same commit.
- Unknown means `null`. Never write a made-up default such as 0 for a missing measurement.
- Every section has `status` and a plain-words `notes`.
- CSV: header row, `elapsed_ns` then `wall_iso`, `.` decimals, UTF-8, `\n`. Write through a buffered stream, flush on a timer and on stop, reuse the row buffer.
- Redaction happens when the report is built, on the data going out. Never modify the stored originals.
- `report.html` is one self-contained file: inline CSS, no scripts from the network, readable on a phone, traffic-light summary at the top.
- `manifest.json` lists every file with its SHA-256 and size. A test must rebuild the hashes from the zip.
- The exporter must work with: share sheet, Storage Access Framework "Save to…" (USB drives), and a local copy in `Documents/Kite/`.
- A crash writes `crash-<time>.txt`. The next start shows it and includes it in the next report.

## Tests to keep green

Redaction rounds coordinates to 3 decimals. `omitVin` removes the VIN everywhere, including the raw log. The manifest hashes match. The zip contains every file in the manifest. CSV rows always have the same number of columns as the header.
