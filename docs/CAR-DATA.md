# Car catalogue and RTO list: analysis (D63)

The owner supplied two SQLite files on 17 Dec 2026, made with Google Gemini. This note says what is in them, what Kite uses, what it leaves out and why, and how the data reaches the app.

**The car list stops at December 2026.** Cars launched after that are not in it. The owner adds them in Car settings with "Ask Gemini" (section 6).

## 1. `india_states_districts_rto.sqlite` (188 KB)

| Table | Rows | What |
|---|---|---|
| `states_uts` | 36 | 28 states + 8 union territories, plate letters, old letters (TS, UA, OR, JK for Ladakh, DN) |
| `districts` | 781 | districts per state |
| `rto_offices` | 1,356 | plate code, office name, type, district, note |

Checks (all by `tools/data/build_cars.py`):
- All 36 states map to the Unicode CLDR codes the app already uses. The only differences are Telangana (TG on plates, TS in CLDR) and Dadra and Nagar Haveli and Daman and Diu (DD on plates, DH in CLDR).
- All 1,356 codes parse and are unique. Every code's letters belong to its state.
- 54 Tamil Nadu codes carry a letter after the number, for example `TN 15M` Kallakurichi. Kite treats them as unit offices: a plate TN 15 M … shows that office, and any other TN 15 … plate shows TN 15.
- 60 offices have a note, for example AP's legacy district codes and the state-wide AP 39 and AP 40 series. Kite shows the note under the plate.
- 3 offices have no district (AP 39, AP 40, HR 99), which is right: they are state-wide.
- 50 districts have no office of their own. That is normal (one RTO serves several districts).
- Kerala, read through by hand: KL 01 to KL 86 and KL 90 look right, including Kottayam district (KL 05 Kottayam, 33 Changanassery, 34 Kanjirappally, 35 Pala, 36 Vaikom, 67 Uzhavoor). This was not compared line by line with the Motor Vehicles Department's own list.
- District counts per state are as of 2025. States that made new districts later need an update; the profile's district picker lets people type a name the list does not have.

Not verified: codes outside Kerala, the Tamil Nadu letter codes, and DL 14 to DL 16. The field helper should check the codes in their own area.

## 2. `india_vehicles_master.sqlite` (618 KB)

| Table | Rows | What |
|---|---|---|
| `brands` | 25 | brand, company, country |
| `vehicle_profiles` | 136 | one variant per row, 231 columns |

The list covers cars on sale in India up to December 2026. There are 25 brands and 121 models. The biggest are Maruti Suzuki (22 variants), Hyundai (16), Tata (14) and Mahindra (13). By fuel: petrol 75, diesel 29, electric 23, strong hybrid 7 and CNG 2. Brochure years: 2025 (133), 2026 (3).

### Real per-car facts: shipped

These columns vary from car to car, and the values look right for the cars read through by hand (Alto K10, Swift, Creta, Hilux). They were not compared with the brochures one by one:

identity (brand, model, variant, body, fuel, gearbox, drive, seats), length, width, height, wheelbase, ground clearance, kerb weight, turning radius, boot, tyre sizes, fuel tank, engine cc, cylinders, engine code, power, torque, claimed economy, battery and EV range.

Range checks (for example tank 15–120 L, engine 600–7000 cc, economy 5–40 km/L) dropped no values. The tyre format check passed for all 136 cars.

### Placeholders: not shipped

Many columns hold one template value for almost every car, so they are defaults, not facts about the car:

| Column | Distinct values in 136 cars | Why it stays out |
|---|---|---|
| red line, rev limiter | 2 (6500 petrol, 4500 diesel) | Real red lines differ. Kite learns the red line from OBD (plan 4.5). |
| idle rpm, top speed | 3 each | template |
| gear ratios, final drive | 2–3 | template |
| engine oil, coolant capacity | 3–4 | template; wrong oil quantity is a real risk |
| tyre pressures | 2 (32/33 psi) | Real values are on the door sticker, often different. |
| body colours | 4 lists | 133 of 136 cars share one list (Pearl White, Metallic Silver, Magma Grey, Midnight Black, Red), even Audi and Porsche. It is a template, so it is dropped. Only 3 Maruti cars (Alto K10, Swift, WagonR ZXi) keep their own list. Names only, no colour codes. |
| ABS, ESP, brakes, steering type | 1 | the same value for every car |
| camera rig, lens, intrinsics | 1 or derived from size | A parametric guess. Real values come from R3 calibration. |
| 3D model, light positions | derived | The `.glb` files do not exist. This belongs to R6/R7. |
| OBD protocol and PIDs | 1–2 | The same for every car. Some entries are Mode 22 (`22_OEM_*`) or CAN signals, which Kite must never send (CLAUDE.md rule 3). |
| `profile_verified = 1` | 1 | It is set on every row with today's date, so it does not mean anyone checked the row. |
| VIN, registration code | 0 | empty |

The source files stay in `tools/data/sources/` unchanged, so these columns can be revisited when real values are collected (for example after calibration in R3).

## 3. How it reaches the app (clean architecture, D48)

```
tools/data/sources/*.sqlite                       owner's files, unchanged
        │  tools/data/build_cars.py               checks, drops placeholders, maps states to CLDR
        ▼
assets/cars/catalogue.tsv    30 KB                136 variants, checked columns only
assets/cars/rto.tsv          50 KB                1,356 offices
assets/cars/cars.json                             source hashes, counts, dropped values
assets/places/in-districts-rto.tsv  10 KB         781 districts by CLDR state code
        │
data/cars/AssetCarData           ── implements ──▶ domain/repository/CarData
data/places/AssetPlaces          ── reads districts into PlaceLists
        │
domain/model/CarCatalogue.kt      CatalogueCar, RtoOffice
domain/usecase/CarCatalogue.kt    CarCatalogue (brands, models, variants, find),
                                  CatalogueFill (what a picked car fills in), RtoList (plate → office)
        │
di/AppContainer.carData  ──▶  Car settings (ui/CarScreens.kt)
```

No new library: the app reads small text files, the same way as the place lists. SQLite is not opened on the phone.

## 4. What the user sees

- **My profile (4.3).** The district list for every Indian state, without the India Post PIN file. A district missing from the list can be typed in.
- **Car settings, registration number (4.4).** For example "Looks right: KL 05 AB 1234. KL 05: Kottayam RTO", with the district and any note.
- **Car settings, "Choose from the list" (4.5).** Brand → model → variant. It fills in make, model, variant, fuel, tank, engine size and economy, marked "please check" and saved only on Save. A card shows the brochure facts (size, tyres, weight, power), with a reminder that older cars of the same name may differ.
  - **Electric cars:** the fuel and engine fields stay as they are.
  - **CNG cars:** the claimed economy is per kg, so it is not used.
- The red line is never filled from the list. OBD learns it.

## 6. New cars and missing details: "Ask Gemini" (D64)

Car settings → "Not in the list? Ask Gemini" (or "Add or correct details with Gemini" for a car already in the list):

1. Type the make, model, variant and year.
2. Kite shows a detailed question, the same fields as the list plus the red line, the oil change interval and the colours with a screen colour (`#RRGGBB`). Two buttons: **Copy question**, and **Open Gemini** (which also copies).
3. Copy Gemini's whole answer and tap **Paste and save**, or paste it into the field and tap **Save to my list**.
4. Kite reads the JSON with the same range checks as the build script and says what it skipped.
   - It saves the car in the owner's own list (`user_cars.tsv` in the app's files, in backups), on top of Kite's list.
   - For a car already in the list, it updates the entry. Values the answer leaves out keep the old ones.
   - It fills fuel, tank, engine, economy, red line and oil interval in the form for checking. Nothing in Car settings changes until Save.
5. An added car shows "In your own list, from Gemini" and can be removed.

The question holds only car facts: no plate, no VIN, nothing personal. Kite never goes online; the owner carries the question to Gemini and the answer back.

## 7. Colour cards and the RTO list (D64)

- **Colour cards.** The car's colours show as cards. Tap one to set your car's colour (saved in Car settings; later used for the 3D car).
  - A colour from Gemini has its own screen colour.
  - A name alone gets a close match from its last colour word: "Bluish Black" is black, "Pearl Arctic White" is white.
  - Unknown names show "?". The cards are screen colours, not paint codes.
- **RTO list.** The RTO list above the registration number lists the codes of the district chosen in My profile, for example Kottayam: KL 05, 33, 34, 35, 36, 67.
  - Picking one puts the code in front of the number already typed.
  - "Other RTO codes…" searches all 1,356.

## 5. Updating

1. Replace the file in `tools/data/sources/`.
2. Run `python3 tools/data/build_cars.py`. The self-test runs with `--self-test`.
3. Check `assets/cars/cars.json` for dropped values and RTO problems.
4. Run the unit tests (`CarCatalogueTest`, `PlacesTest`).
