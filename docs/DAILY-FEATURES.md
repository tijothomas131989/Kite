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
- [x] Due dates for PUC, insurance, registration (RC), driving licence, a FASTag check, service. Quick "renewed today" buttons.
- [x] Dashboard card: what is due next, in days.
- [x] Reminder notifications at about 9 am: 30, 15, 7, 3, 1 days before, on the day, weekly when overdue.
- [x] Buttons that open official pages in the browser: Parivahan, e-Challan, PUC, Sarathi, NPCI FASTag status. Addresses from search; the field test confirms each opens.

## 3. Expenses and FASTag
- [x] Fuel, toll (FASTag), service, wash, parking, insurance, PUC, fines, other.
- [x] km/L from full-tank fill-ups, cost per km, monthly totals.
- [x] Paste or share a FASTag or fuel SMS: amount, place and balance filled in for you. No SMS permission.
- [x] `expenses.csv` in the report export (amounts only, no SMS text).

## 4. Vehicle issues
- [x] Each stored fault code explained in plain words: system, how serious, what to check first.
- [x] Readiness monitors (Mode 01 PID 01, allowed).
- [x] Health verdict: drive, fix soon or stop, from codes, lamp, coolant and battery.
- [ ] Freeze frame (Mode 02) and pending codes (Mode 07) need the owner's OK: they are outside today's read-only list (O8).
- [x] Share the health summary (no VIN, no location) to a mechanic, WhatsApp or an AI app. Screen: Settings → Car health, or the button under the warning lamps.
- Code meanings are written in Kite's own words for about 60 common codes; other codes show their system from the code's digits.

## 5. App layout (D39)
- [x] Bottom bar: Dash, Papers, Expenses, Health, More.
- [x] App bar: "Kite" centred, theme button on the left, OBD and GPS status icons on the right.
- [x] Compact cards, lamps that fit on a phone, speed source as chips.

## 6. Backup and restore (plan 4.1–4.2, D59)

- [x] Settings → Backup and restore: save a backup file anywhere with the system file picker, optional password (AES-256-GCM).
- [x] Restore: open a file, type the password if it has one, see what is inside (date, car, papers, expenses, cross-checks), confirm. Locked while the car moves. Kite restarts afterwards.
- [x] Settings shows "Last backup".
- [x] Android's own backup on, with the same list (papers, theme and screen choices, car profile, expenses, cross-checks). Cloud only when end-to-end encrypted.
- [ ] Field check: back up on the tablet, restore on a phone.

## 7. Profile, plate, car list and reminders (plan 4.3–4.6; D60, D61, D63)

- [x] Settings → My profile: photo, name, mobile, email, country, state (Unicode CLDR), district, city, PIN. Gentle checks; locked while moving.
- [ ] PIN → district and state: waits for India Post's file from data.gov.in.
- [x] Car settings: registration number with a format check (state and Bharat series).
- [x] District list for every Indian state (781 districts), with a typed name allowed when missing (D63).
- [x] RTO office under the plate, for example "KL 05: Kottayam RTO" (1,356 codes, D63).
- [x] Car settings → Choose from the list: brand → model → variant (136 variants, 25 brands) fills fuel, tank, engine size and claimed economy for checking, and shows brochure facts. Analysis: `docs/CAR-DATA.md` (D63).
- [x] List up to December 2026; newer cars or missing details: "Ask Gemini" question with Copy button, paste answer saves to the owner's own list and fills the form (D64).
- [x] RTO list for the profile's district above the plate; colour cards for the car's colours (D64).
- [x] Daily reminder check at about 4 am, silent before 7 am; monthly "check challans"; taps open Papers; e-Challan copies the car number.
- [x] Car settings: make, model, variant, year; "Ask Gemini" handoff and paste-back with range checks (D62). Field check: does the Gemini app take the shared question?
- [x] Car settings: red line learned from OBD; "use the car's own odometer" when the car reports it (plan 4.5 part).

## 8. Files page (D86)

- [x] Files in the phone bottom bar and as a swipe page (car units, tablets, TV); locked while moving.
- [x] Shelves: Car papers (RC book, licence, insurance, PUC, FASTag, service, other), Health reports, Recordings.
- [x] Search by name, shelf, common words (dl, policy, pcc), kind and date.
- [x] Add from the photo picker (no permission), the file picker (PDF, photos, videos) or the camera.
- [x] Open, share, rename, move to another shelf, delete; photos open inside Kite, PDFs and videos in the device's viewer.
- [x] Save today's health report onto the Health shelf.
- [x] Reality view (in development) from Recordings: a 360° video drives the car in the 3D world, from the picture alone.
- [ ] Merge the reality view into Home (owner, later).
