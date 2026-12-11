# Daily car-care features (D38)

Approved by the owner on 11 Dec 2026, on top of the R0 Probe. Every rule in
`CLAUDE.md` still applies: offline (no INTERNET permission), no SMS
permission, OBD read-only, nothing that needs the driver's attention while
moving.

Built in this order, one CI-checked step at a time.

## 1. Dashboard themes
- [x] 10 themes, each with its own colours, dial style and font: Midnight, Daylight, Racing Red, Neon Night, Classic Chrome, Retro Amber, Ocean, Kerala Green, Night Drive, Mono.
- [x] 5 dial styles: classic 240°, half-moon, thick ring, digital segments, minimal.
- [x] Settings → Dashboard theme, with a live preview of each. Saved on the device.
- [x] Contrast test: every theme's text is readable on its cards (7:1, small text 4.5:1).

## 2. Car papers, reminders and Parivahan
- [ ] Due dates for PUC, insurance, registration (RC), driving licence, FASTag KYC, service.
- [ ] Dashboard card: what is due next, in days.
- [ ] Reminder notifications, scheduled on the device.
- [ ] Buttons that open the official Parivahan pages in the browser: Vahan, e-Challan, PUC, Sarathi.

## 3. Expenses and FASTag
- [ ] Fuel, service, toll (FASTag), wash, parking, other.
- [ ] km/L from full-tank fill-ups, cost per km, monthly totals.
- [ ] Paste or share a FASTag or fuel SMS: amount, place and balance filled in for you. No SMS permission.
- [ ] Included in the report export (amounts only, no SMS text).

## 4. Vehicle issues
- [ ] Each stored fault code explained in plain words: system, how serious, what to check first.
- [ ] Readiness monitors (Mode 01 PID 01, allowed).
- [ ] Health verdict: drive, fix soon or stop, from codes, lamp, coolant and battery.
- [ ] Freeze frame (Mode 02) and pending codes (Mode 07) need the owner's OK: they are outside today's read-only list (O8).
