# Kite v2: master plan

Status: **approved 16 Dec 2026 (D45–D50); Phase 1 steps 1.1–1.8 and Phase 0 done (16 Dec); build 0.1.1 for the car unit. Phase 2 (OBD helper) built 16 Dec, USB cable adapters (2.10), the 8-step wizard (2.6), OBD LAB (2.11) and the OBD screen in clean layers (2.1) 17 Dec; build 0.2.0 for the car. Phase 1 finished 17 Dec. Phase 3 started 17 Dec: 3.1–3.12 done (no-scroll Home, 8 detail cards, swipe pages, Car health with Papers, Settings and Expenses key numbers, offline Map with compass (D54), phone Home, TV remote, full screen). Real offline map M1 (D56, `docs/MAP-PLAN.md`) added before Phase 4 at the owner's request. Next: Phase 4.** Compiled 16 Dec 2026 from the owner's requests of 14–16 Dec.
Research and sources: `docs/V2-RESEARCH.md`. Current release: Play internal test 0.1.0 (`app.kite.drive`, D44).

How to read this:
- **Part 1** lists every idea in one place.
- **Part 2** is the build plan, in phases and small steps. Each step is one CI-sized change with a check that proves it works.
- **Part 3** lists the decisions the owner still has to make.
- **Part 0** (just below) is what the first real tablet report taught us. It changes the order of work.

---

# Part 0: field report 1 (16 Dec 2026)

Source: `Kite-Probe-20261216-2216-MT6768.zip`, from the Play internal-test build 0.1.0 (commit e0779e7), plus the owner's notes. The owner also pasted two texts from another AI: a "feature blueprint" and a "report analysis". Both are reviewed in 0.4.

## 0.1 What the car unit really is

| Item | What the report says | What we thought |
|---|---|---|
| Unit | FlyAudio head unit. Board `spm8667p1_64`, MediaTek MT6768 (AC8257 car platform), build `ac8257_demo` | "X30" |
| Android | **Android 10 (API 29)**, `userdebug` build with test keys | Android 15 |
| CPU and memory | 6× Cortex-A55 + 2× Cortex-A75; 3.8 GB RAM, **only 755 MB free** at test time; app limit 384 MB | 4 GB |
| Graphics | Mali-G52 MC2, OpenGL ES 3.2, Vulkan 1.1; hardware H.264 and H.265 | PowerVR GE8320 |
| Screen | 1280×720 at 240 dpi = **853×480 dp** | 1280×720 |
| Power | No battery; USB host port present | — |
| GPS | Very good: median accuracy 2.6 m, 16 satellites, 5 systems | — |
| Motion sensors | **None.** No accelerometer, gyroscope or compass in the sensor list, although the feature flags claim an accelerometer and gyroscope. Only MediaTek step, tilt and "motion" helpers | Expected an accelerometer |
| Cameras | 3 cameras through the normal Camera2 interface, all LIMITED: id 0 back 1920×1080, id 1 front, id 2 back up to 4096×3072. `/dev/video0` and `/dev/video1` are video-codec nodes, not cameras | — |
| 360 system | Vendor camera app `com.flyaudio.carvideo`; settings `persist.vendor.camera.avmbuf.type=2`, `persist.bird.view.*`; a `backcar_detect` service runs | — |

What this means:
- minSdk 26 is fine (the unit is API 29). Android 10 has no "why did my app die" history (that needs Android 11), so Kite must collect crash clues itself.
- Memory is tight. Camera, GPS and export must not hold big buffers.
- With no motion sensors, motion and harsh-braking checks must come from GPS speed and OBD speed. An external Bluetooth motion sensor is an optional extra later.

## 0.2 What went wrong, and why

| # | Problem | Cause (from the logs and the code) | Fix (step) |
|---|---|---|---|
| 1 | **The app crashes often** (cameras, GPS, sensors, export) | One run folder has only a "Started" line: the app died straight after start with no Java crash file. That points to a crash inside the camera or graphics driver, or Android killing the app for memory. Kite's crash catcher only sees Java crashes. The one Java crash it did catch (`crash-20261216-220801.txt`) is **listed in the report but not inside the zip** (export bug) | 0.1–0.5 |
| 2 | **OBD did not connect** | Kite auto-connected to "Redmi Note 12 Pro+ 5G", the owner's phone, saved as the "last device" earlier. The OBD adapter was never paired with the unit, so there was nothing to connect to. `obd.csv` and `obd_raw.log` are empty | 0.6, then Phase 2 |
| 3 | **"4 cameras in one picture"** on one camera, and "3 cameras found" | The 360 system (AVM) joins the four outside cameras into one 2×2 picture and gives it to Android as one camera. Kite saw 3 camera ids; one of them carries the 2×2 picture. No still photo was saved, so we do not yet know which id | 0.7 |
| 4 | **Stress test missing, but the report says "red, not run"** | By design the Play build has no stress test (D41). The report and summary still list it | 0.8 |
| 5 | **Exception names unreadable** in logs (e.g. "q") | The release build shrinks class names | 0.3 |
| 6 | **Tablet layout would pick "Phone"** on this unit | The screen is 853×480 dp; after the status and navigation bars the app window is under 480 dp tall, below the tablet rule | 0.9 |

## 0.3 What the field test proved

- The Play build installs and starts on the real unit; the dashboard, GPS and report export all ran at least once.
- GPS is strong enough for speed, trips and the map.
- The unit's cameras are reachable through normal Android camera access. That is the best case in `docs/CAMERA-ACCESS.md`.
- Mali-G52 with Vulkan 1.1 and hardware H.265 is enough for the later recorder and 3D steps.

## 0.4 The pasted texts from another AI

**Its "report analysis":** two corrections.
- It says the crash file is missing because of the device. It is a Kite export bug (0.2 #1).
- It says the OBD adapter failed. Kite tried the owner's phone; the adapter was never paired (0.2 #2).

**Its "feature blueprint" (Flutter + Rust + Filament, OBD LAB, camera intelligence, memories, insights):**

| Idea | Decision |
|---|---|
| Flutter + Rust + C++ bridge for the UI | **No.** Kotlin + Compose stays (owner, 16 Dec; D48). Rust or C++ only for a hot loop later, if a measurement shows the need |
| OBD LAB: raw log of every command and reply, connection test, adapter info, PID support table | **Yes, already planned.** Phase 2 steps 2.7 and 2.11 (new) |
| Vehicle, journey and road memory (trips, places, bumps, fuel history) | **Later.** Fits R1 (recorder) and Phase 4; needs no new rule. Bumps need GPS/OBD, since this unit has no accelerometer |
| Dashcam incident buffer (keep the seconds before an event) | **Later, R1.** Needs a trigger without an accelerometer: hard GPS/OBD speed drop, or a button |
| Insights (fuel trend, battery voltage trend, service due) | **Yes, Phase 4**, plain rules first; no ML |
| Workshop invoice OCR | **Phase 5**, with the same on-device text reader as the papers |
| Camera intelligence (lane, objects, depth) | **Waits** for the R0 gate (no ML until the owner reviews the report, D50). The 2×2 split (0.7) is plain image cutting, not ML, so it can go now |
| External IMU | **Optional later** (Bluetooth sensor), because this unit has none |
| Cloud AI or scraping official sites | **No** (rules 1 and 2; D45 allows only the setup AI fallback) |

---

# Part 1: what we are building

## 1.1 App icon (new art from the owner)

**Goal:** the owner's image (K-shaped road, globe, car, map pin) becomes the one icon everywhere: launcher, Play listing, splash screen, inside the app and the TV banner.

**Before it can ship, three problems:**

1. **Suzuki badge.** The car carries a Suzuki emblem on the tailgate. A maker's logo in our icon can break Play's intellectual property policy. That is why D41 removed the old Suzuki-marked icon. The badge must be painted out (plain silver tailgate). I can do this edit; the owner approves the result.
2. **Too much detail at small sizes.** At 48 dp on a launcher, the city, trees and globe become noise.
   - The full image is used where it is big: the Play icon, the About screen and the splash screen.
   - Small places get simpler versions: the notification icon, the themed (monochrome) icon and the status bar.
3. **Adaptive icon masks.** Android cuts icons into circles, squircles and so on, and only the middle 66 of 108 dp is always visible. The K and the car reach the edges, so on a round mask they would be cut. Fix: shrink the art to fit the safe zone on a matching deep-blue background, and check every mask shape on a preview sheet before shipping.

**Files to make (all from the one source image, made by a script in CI):**

| Where | File | Size |
|---|---|---|
| Play Store icon | `store/graphics/icon-512.png` | 512×512, full square, no own rounded corners (Play rounds them) |
| Launcher (adaptive) | `mipmap-anydpi/ic_launcher.xml` + background (deep blue) + foreground (art, inset to the safe zone) | foreground 432×432 at xxxhdpi, plus mdpi to xxhdpi |
| Launcher (old Android 7) | `mipmap-*/ic_launcher.png`, `ic_launcher_round.png` | 48 to 192 px |
| Themed icon (Android 13+) | `ic_launcher_monochrome.xml` | a vector K-road silhouette, drawn by hand |
| Notification and status | `ic_stat_app.xml` | a white K-road silhouette, vector |
| Splash (Android 12+) | uses the adaptive icon | the icon must sit inside the 160 dp circle |
| TV launcher banner | `drawable-xhdpi/tv_banner.png` | 320×180: icon on the left, "Kite" on the right |
| Inside the app | `drawable-nodpi/app_logo.png` (Settings header, Welcome, About) | 512×512 |
| Feature graphic | `store/graphics/feature-1024x500.png` | rebuilt around the new icon |

**Both builds use the same icon.** The field-test build adds a small orange "TEST" corner tag, so the helper can tell the two apps apart. The old gauge icon and the old Kite logo PNG (which has Suzuki marks) are deleted.

**Licence note:** the image is the owner's. It is recorded in `docs/LICENCES-AND-LEGAL.md` as "owner-supplied art; the owner confirms the rights". If it was made with an AI image tool, the owner should keep that tool's terms on file.

## 1.2 App name

"Kite" in both builds and on every screen. "Probe" words in the UI become plain words ("Device checks"). The package ids stay as they are: `app.kite.drive` for Play and `app.kite.probe` for the field test.

## 1.3 Three screen profiles: phone, tablet, TV (auto-detected)

**Problem seen on the car tablet:** the car head unit (FlyAudio, Android 10, 1280×720 at 240 dpi = 853×480 dp, see Part 0) shows the dashboard split over two pages. Head units have a wide, short screen. Depending on the unit's density setting, 1280×720 px is 1280×720, 960×540 or 853×480 dp. Today's layout is made for a tall phone and scrolls.

**Auto-detect rule** (computed at start and on every rotation or resize):

1. **TV**, if the system says it is a TV (`UiModeManager` mode TELEVISION, or the leanback feature) or the device has no touchscreen.
2. Otherwise **tablet**, if the shorter side is at least 480 dp and the longer side at least 800 dp. This covers head units. The screen can be landscape or portrait.
3. Otherwise **phone**.

The result is a `UiProfile` value: Phone, Tablet or Tv. The whole UI reads it. Every check is logged, so a wrong guess explains itself in the field report.

**Manual override:** Settings → Display → Screen layout: Auto (default) / Phone / Tablet / TV. It is there for any user whose device is guessed wrong.

**Developer preview** (debug and field-test builds only): Settings → Developer → Preview a screen.

- Choose Tablet 1280×720 dp, Head unit 960×540 dp, Head unit 853×480 dp, Tablet 1280×800 dp or TV 960×540 dp.
- Kite draws that exact screen, scaled down to fit the phone and turned to landscape, with a small "Preview: Head unit 960×540" chip to leave.
- This lets the owner check every layout on a phone.
- CI also makes screenshots of every profile: emulator skins 1280×720, 1024×600 and a TV emulator at 1920×1080. They are sent to the owner after each change.

**What each profile looks like:**

| | Phone | Tablet / head unit | TV |
|---|---|---|---|
| Orientation | Portrait (landscape uses the tablet layout in a compact size) | Landscape first; portrait stacks the gauges | Landscape, 10-foot view |
| Home | Gauges on top, scrolling cards below (as today, tidied) | **No scrolling**: everything sized from the screen | No scrolling, bigger text, 5% safe margins against overscan |
| Moving between pages | Bottom tabs + swipe | Swipe + page dots | D-pad left/right; OK opens; Back goes home |
| System bars | Shown | Hidden while on Home (immersive); a swipe shows them | Hidden |
| Input | Touch | Touch | Remote only: every control can take focus, with a clear focus ring |

**TV scope** (it fits the settled decision "the TV only replays over the home network"):

- For now the TV profile shows the same dashboard with the demo car or a saved trip.
- Live data from the car to the TV comes later, at R5.
- Publishing to Android TV on Play needs its own opt-in and review in Play Console. That comes later; the TV layout can still be tested now through the preview and the emulator.

## 1.4 Home and the swipe pages (tablet and TV first)

**Page order, left to right:** `Map · HOME · Car health · Settings · Expenses`

- Kite opens on HOME.
- Swiping one way reaches Map; swiping the other way reaches Car health, then Settings, then Expenses.
- If the owner meant the opposite direction, it is a one-line swap.

### HOME (tablet: no scrolling, sized from the screen)

```
┌───────────────────────────────────────────────────────────────────────────┐
│ 10:42  Tue 16 Dec      GPS◉ 9   OBD◉   BT◉   12.6V   42°C   ⚠2   DEMO     │  status bar  (~8% of height)
├───────────────────────────────────────────────────────────────────────────┤
│   ╭──────────╮      Fuel ▮▮▮▮▯ 62%        ╭──────────╮                    │
│   │  SPEED   │      Coolant ▮▮▮▯ 88°C     │   RPM    │                    │  gauges      (~70%)
│   │   64     │      Trip 23.4 km          │  2100    │                    │
│   │  km/h    │      Range 310 km          │  x1000   │                    │
│   ╰──────────╯      ODO 48 213 km         ╰──────────╯                    │
│   [MIL] [BATT] [TEMP] [FUEL] [SERVICE] [PAPERS]     ← warning lamps       │
├───────────────────────────────────────────────────────────────────────────┤
│  ⚙Engine  ⛽Fuel  🌡Temps  🧭Trip  🔋Electrical  📈Motion  📷Cameras  ⚠Codes │  card dock   (~14%)
│                              • ● • • •                                    │  page dots
└───────────────────────────────────────────────────────────────────────────┘
```

**Status bar:**
- Time (large), day and date.
- GPS: off / searching / fix, with the satellite count.
- OBD: off / connecting / live.
- Bluetooth.
- Adapter voltage.
- Device temperature, which warns when hot.
- The number of active warnings.
- A DEMO badge when the demo car is on.

Each icon is tappable when parked and opens its help (for example, OBD opens the connection helper).

**Gauges:**
- Speed and RPM as two round gauges.
- The middle column holds fuel, coolant, trip, range and the odometer.
- The gauge diameter is the smaller of 72% of the free height and 34% of the width, so it fits from 853×480 dp up to TV.
- Text sizes follow the same scale.
- The dashboard theme (the 10 themes) still applies.

**Warning lamps:**
- Check engine (MIL), battery voltage low, coolant hot, low fuel, service due and a paper expiring soon.
- Lit lamps glow; the others are dim outlines.
- Tapping a lamp opens its card.

**Card dock:** icons only. Tapping one opens a detail card as a large overlay (about 80% of the screen), closed with ✕, Back or a tap outside.

| Card | What it shows |
|---|---|
| Engine | Load, throttle, intake air, MAF/MAP, timing, every PID the car supports, as live tiles |
| Fuel | Level, rate, economy now and average, cost per km |
| Temps | Coolant, intake, oil (if supported), ambient, device temperature |
| Trip | Distance, time, average speed, idle time, harsh braking count |
| Electrical | Adapter voltage, charging state |
| Motion | Phone sensors: g-force, tilt, compass |
| Cameras | Camera preview tiles |
| Codes | Stored fault codes with plain-language meaning |

**Safety (rule 4):**
- While the car moves, Home and Map stay fully usable.
- Detail cards stay read-only; no typing, no forms and no buttons that need care.
- The Health, Settings and Expenses pages show "Park to use this page" while moving.

**Phone Home:** the same parts, stacked: status bar, two gauges, lamps, then the card list scrolling below.

### MAP page

- **Now (offline):** a "trip view".
  - The live track drawn on a plain grid ("remembered road").
  - A compass and heading, GPS speed, altitude, satellites, and the trip distance.
  - Coordinates, rounded unless the user turns on "precise".
- **Later (after D45):** an offline map under the track (Protomaps state files and the MapLibre viewer), downloaded per state on Wi-Fi.

### CAR HEALTH page (Papers live here)

- **KPI cards (top row, no scrolling on tablet):**
  - Health verdict (Good / Check soon / See a mechanic).
  - The number of fault codes.
  - Battery voltage.
  - Next service (km and days).
  - Papers expiring within 30 days.
  - Average economy.
- **Scrolling sections below:**
  - Fault codes, each with its meaning and what to do.
  - Readiness monitors.
  - **Papers:** PUC, insurance, RC, licence, FASTag, with expiry and reminders.
  - Service history.
  - Official links, which open in the browser.

### SETTINGS page

- **KPI cards:**
  - OBD adapter state.
  - GPS state.
  - Storage used.
  - Last backup.
  - Current theme.
  - Screen layout (Auto: Tablet).
- **Sections:**
  - OBD-II adapter: the connection helper (1.5).
  - My car.
  - My profile.
  - Display: theme and screen layout.
  - Reminders.
  - Backup and restore.
  - Privacy policy, read offline.
  - Open-source licences.
  - Feedback.
  - Delete all data.
  - About: version and build, moved down here from the top.
  - Developer (debug and field-test builds only).
- **Header:** the icon and "Kite", centred, and nothing else.

### EXPENSES page

- **KPI cards:** this month's total, fuel this month, FASTag this month, cost per km, and the last fill.
- **Sections:**
  - The list grouped by month.
  - Add an expense.
  - Paste or share a fuel or FASTag SMS (as today).

## 1.5 OBD-II connection helper (Bluetooth, Wi-Fi, USB)

**Why it fails today:**
- Kite only lists adapters that are **already paired** in Android Settings, and on the car unit pairing in Settings fails.
- Kite cannot search, pair or use Bluetooth LE.
- Many car head units handle Bluetooth through a separate module tuned for phone calls. Classic pairing to an OBD adapter can fail there even when the adapter is fine.

**Good news:** the owner's adapter, the Vgate iCar Pro 2S, is **dual mode**.
- As `Android-Vlink` it uses Classic Bluetooth with PIN 1234.
- It also offers **Bluetooth LE** (probably named `IOS-Vlink`), which needs **no pairing at all**.
- BLE is the best way around the head unit's pairing problem.

**Where:** Settings → OBD-II adapter → "Connect an adapter". It also opens from the OBD icon in the status bar and from the first start.

**Steps on screen** (big icons, one step at a time, each with a plain "what to do if it fails"):

1. **Get ready:**
   - The car is parked.
   - The ignition is ON (engine running or ACC).
   - The adapter is plugged into the port under the steering wheel and its light is on.
   - An image shows where the port usually is.
2. **Choose the type:** Bluetooth (most adapters), Wi-Fi, USB cable, or "I'm not sure" (Kite tries Bluetooth Classic, then BLE, then USB).
3. **Turn on Bluetooth:** Kite asks Android to turn it on (one tap) and asks for the Nearby devices permission, explained first.
4. **Search:**
   - Kite scans for about 12 s, for Classic and BLE together.
   - It shows a list with an icon per type (Classic or BLE), the name, the last 4 characters of the address and the signal strength.
   - Likely adapters come first with an "OBD adapter" badge. The name match covers OBD, ELM, Vlink, Vgate, iCar, OBDLink, Veepeak, KONNWEI, V-LINK, OBDII and similar.
   - Phones, watches and headphones are hidden behind "Show all".
5. **Pair (Classic only):**
   - Kite starts the pairing itself.
   - When Android asks for a PIN, Kite fills in the likely one for that adapter (1234, then 0000, 6789, 1111).
   - If Android still shows its own PIN box, Kite shows "Type 1234" with a copy button.
   - If all PINs fail, Kite suggests BLE (step 4, BLE row) or USB.
   - **BLE needs no pairing**, so this step is skipped.
6. **Connect:**
   - Classic: a secure link, then an insecure one if needed.
   - BLE: connect, read the full service list, find the notify and write pair (known layouts `FFF0/FFF1/FFF2`, `FFE0/FFE1` and the Vgate `E7810A71…`), and log the whole table.
7. **Test the adapter and the car:**
   - Reset the adapter, turn off echo and auto-detect the protocol, then read the adapter version, the voltage and the car's supported data.
   - Show ticks: Adapter ✓ (ELM327 v2.3), Car protocol ✓ (ISO 15765-4 CAN), Battery 12.6 V ✓, Live RPM ✓.
8. **Save:** it becomes the default adapter, and Kite connects by itself at every start and reconnects after drop-outs with gentle retries.

**Wi-Fi adapters** (only after D45, because Android needs the INTERNET permission for any network socket, even to the adapter):
- Kite asks Android to join the adapter's own Wi-Fi (for example `WiFi_OBDII` or `V-LINK`) for this app only. The system shows one dialog.
- It then connects to the usual address `192.168.0.10:35000`, which can be edited.
- The phone keeps its mobile data for everything else.

**USB adapters** (cable ELM327, very reliable on head units):
- They work through Android's USB host feature. Kite shows a "Allow Kite to use this USB device" prompt.
- They need a small serial driver for the common chips (CH340, FTDI, CP210x, PL2303). Either Kite writes the small subset it needs, or it uses `usb-serial-for-android` (MIT) after a licence check.
- No INTERNET permission is needed.

**Troubleshooting screen** (shown when a step fails, and always reachable):
- "Tablet can't pair in Settings": use Kite's BLE option, or a USB adapter.
- "No adapter found": check the ignition and the adapter light, then unplug and replug it for 10 s.
- "Connects but no car data": switch the ignition ON. Some cars only answer with the engine running.
- "Cheap v2.1 clone adapters": many fail. A v1.5 clone or a known brand (Vgate, OBDLink, Veepeak) works best.

**Rules kept:** OBD stays read-only, using only the allowed AT, Mode 01, 03 and 09 commands through `ObdGuard`. Every step, error, PIN tried (never the user's own data), service list and timing is logged, so the field report shows exactly where it failed.

**New permissions:**
- `BLUETOOTH_SCAN`, marked "never for location".
- `CHANGE_WIFI_STATE` and `ACCESS_WIFI_STATE`, plus INTERNET for Wi-Fi only after D45.
- The USB host feature as optional (`required=false`).
- `tools/play-permissions.txt`, the privacy policy and `store/PLAY-CONSOLE.md` are updated to match.

## 1.6 Daily car features (from the earlier plan, unchanged)

| Item | Summary |
|---|---|
| Backup and restore | A backup file (zip, optional password) saved anywhere through the system file picker, Google Drive included, with no internet in Kite. Restore with a preview. Android's automatic encrypted backup is turned on with rules. A "last backup" reminder. |
| My profile | Photo (system photo picker), name, phone, email, country, state, district, city and PIN. A PIN code fills district and state offline, from India Post's directory (GODL-India). Countries and states come from Unicode CLDR. No AI. |
| My car | Pick make, model, variant, year, colour and RTO from lists. Sizes, tank, engine, oil and tyres fill themselves from a built-in catalogue (`cars-in.json`, made once at build time from the makers' brochures). The odometer is typed by the user or read over OBD where the car supports it. The redline is learned from OBD. Plate format check, BH series included. |
| Papers reminders | Daily check at about 4 am; alerts 30, 7 and 1 days before expiry; a monthly "check challans" reminder that opens the site with the car number copied. Official data cannot be fetched (no public API), so links open in the browser. The helper tests each link from India. |
| Photo to fields | Photo of a DL, RC or FASTag → on-device text reading → the user confirms each field (after a licence check: ML Kit bundled or Tesseract). |
| Ask Gemini | Hands a ready prompt to the user's own Gemini app (their plan, no key). The user pastes the answer back; fields are marked "please check". |
| Privacy policy | Readable inside the app, offline. The web copy stays for Play. CI checks that both have the same date. |

## 1.7 Clean architecture

**Verdict on today's code: not clean architecture yet.** About 11,400 lines in one module.

**What is good:**
- The pure logic is separate and unit-tested: OBD decoding, trip maths, parsers, the report builder and the command guard.

**What breaks clean architecture:**
- 69 singleton `object`s hold app state and helpers (`ObdManager`, `PapersStore`, `ExpensesStore`, `Drive`, `GpsMonitor` and others).
- No ViewModels: screens call managers and stores directly. 12 UI files import the `obd` and `trip` code.
- No separation between business rules (domain), storage and hardware (data), and screens (presentation).
- No interfaces between the layers, so screens cannot be tested with fake data.

**Target** (kept "small and boring", rule 7):

```
presentation  (Compose screens per profile + ViewModels with StateFlow<UiState>)
     │ calls use cases; never touches Android hardware or storage directly
     ▼
domain        (pure Kotlin: entities, use cases, repository interfaces) ← no Android imports
     ▲ implemented by
data          (repositories: OBD transports, GPS, sensors, cameras, JSON files, prefs)
```

| Layer | Holds | Examples |
|---|---|---|
| `domain` | Entities, use cases, repository interfaces | `Car`, `Paper`, `Expense`, `LiveReading`, `FaultCode`, `HealthVerdict`, `UiProfile`; `ConnectAdapter`, `ObserveLiveData`, `ReadFaultCodes`, `ComputeHealth`, `PlanReminders`, `DetectUiProfile` |
| `data` | Repository implementations and sources | `ObdRepositoryImpl` with transports `ClassicTransport`, `BleTransport`, `UsbTransport`, `WifiTransport` (later), `SimulatedCar`; `PapersRepositoryImpl` (JSON file); `LocationRepositoryImpl` |
| `presentation` | ViewModels and screens | `HomeViewModel` → `HomeUiState`; `HomeTablet`, `HomePhone`, `HomeTv` screens, which only take state and callbacks |
| `di` | Wiring | `AppContainer`: plain Kotlin, made once in `KiteApp`. **No Hilt or Dagger**: fewer dependencies and no annotation processing |

**How it is enforced:**
- **Step 1:** packages `domain/`, `data/`, `presentation/`, `di/`, plus a CI check (`tools/check_layers.sh`) that fails if `domain` imports `android.*`, or if `presentation` imports `data`.
- **Step 2, once stable:** move `domain` into its own pure Kotlin Gradle module (`:domain`), so the compiler itself blocks Android imports.

**New libraries** (each goes through the licence check first; all Apache-2.0):
- `androidx.lifecycle:lifecycle-viewmodel-compose` and `lifecycle-runtime-compose`.
- `kotlinx-coroutines-test` (tests only).
- `androidx.core:core-splashscreen`.
- Maybe `androidx.tv:tv-material` for TV focus styling. Plain Compose may be enough.

**Migration order** (the app keeps working after every step):
1. OBD, needed for the helper.
2. Dashboard and Home.
3. Papers, expenses and health.
4. Settings and profile.
5. The probe tools last (field-test only).

Each move keeps today's unit tests green and adds ViewModel tests with fake repositories.

---

# Part 2: the build plan (phases → steps)

Rules for every step:
- One small change, on the dev branch.
- CI green: build, lint, unit tests, release smoke test, layer check.
- The APK and screenshots are attached to the run.
- A two-line note to the owner: what changed and what to look at.

Sizes: **S** is about one CI loop, **M** 2–4 loops, **L** 5 or more.

## Phase 0: stability on the real unit (from field report 1; do first)

| # | Step | Size | Done when |
|---|---|---|---|
| 0.1 | **Done 16 Dec.** **Crash files in the export.** Put the text of every `crash-*.txt` in the zip (`logs/crashes/`), not only the names; show the last crash on the report screen | S | Unit test of the export list; a forced test crash appears in the next zip |
| 0.2 | **Done 16 Dec.** **Catch silent deaths.** At every start, mark the session "running"; at the next start, if it never closed cleanly, save Kite's own last log lines (`logcat -d` for our process only: "FATAL", "Fatal signal", "lowmemorykiller", camera errors) into that session's folder and flag "app stopped unexpectedly" in the report | M | A killed test run shows the flag and the saved lines |
| 0.3 | **Done 16 Dec.** **Readable crash logs:** keep exception class names in R8 (`-keepnames class * extends java.lang.Throwable`); log memory (free, app limit, low-memory flag) at start and before each camera step | S | Release smoke test log shows real names |
| 0.4 | **Checked 16 Dec:** most was already in place (preview ≤1280×720, stills ≤1920×1080, one camera at a time, error callbacks). Added a memory line before every camera opens; the next report shows where a death happens. **Camera hardening:** one camera open at a time; every open, session and capture wrapped with error callbacks and time-outs; small preview sizes by default (≤1280×720, never 4096×3072 on id 2); close on pause; a "camera step" line in the log before and after every call, so the last line shows where it died | M | Unit tests for size choice; fake-camera tests for error paths |
| 0.5 | **Done 16 Dec.** **GPS, sensors and export hardening:** same "step" logging; export streams files into the zip (no whole files in memory); sensors screen says "this unit has no accelerometer or gyroscope" when the feature flag and the sensor list disagree | S | Export test with a large log; sensor note unit-tested |
| 0.6 | **Done 16 Dec** (plus: stop after 6 failed tries). **OBD auto-connect guard:** only auto-connect to a device whose name looks like an OBD adapter; drop a saved "last device" that does not (like a phone); log the reason; show "No OBD adapter paired — open the OBD helper" instead of retrying | S | Unit tests: a phone name is ignored, "OBDII" and "Vgate" are accepted |
| 0.7 | **Done 16 Dec** (on stills; live split later). **360 picture (2×2):** save one still per camera id with the id in the file name; detect a 2×2 layout (dark or sharp dividing lines through the centre); a "Split into 4" view that cuts the picture into front, rear, left and right tiles (the helper confirms which is which once; saved) | M | Detection unit-tested on sample images; screenshots |
| 0.8 | **Done 16 Dec.** **Stress test in Play build:** leave it out of the report and summary, not "red, not run"; field-test guide says the helper installs the field-test APK for the full Probe | S | Report unit test for the Play flavor |
| 0.9 | **Done 16 Dec.** **Tablet detection fix:** use the full display size (window maximum bounds), not the window minus bars; test 853×480 and 853×432 | S | Unit tests; the unit opens in the tablet layout |
| 0.10 | **Done 16 Dec.** **Docs:** correct the unit facts in `docs/CAMERA-ACCESS.md` and `docs/FIELD-TEST-GUIDE.md` (FlyAudio AC8257/MT6768, Android 10, no motion sensors); record D51 | S | Docs merged |
| 0.11 | **Done 16 Dec** (signed bundle sent; field-test APK on the CI run). **Build 0.1.1** for internal testing (Play, versionCode 2), signed as in D44; plus the field-test APK for the helper | S | The owner downloads both |

## Phase 1: foundation, icon and screen profiles (no rule changes)

| # | Step | Size | Done when |
|---|---|---|---|
| 1.1 | **Done 16 Dec.** Paint the Suzuki badge out of the icon art; make a mask preview sheet (circle, squircle, rounded square, teardrop) for the owner | S | The owner approves the preview |
| 1.2 | **Done 16 Dec.** `tools/make_icons.py` (Pillow): every launcher size, the adaptive layers, the Play 512 icon, the TV banner and `app_logo`; hand-drawn monochrome and notification vectors; field-test "TEST" tag | M | Icons in both builds; the smoke test passes; screenshots show the new icon |
| 1.3 | **Done 16 Dec.** Name "Kite" in both builds; "Probe" words removed from the UI; Settings header centred (icon + Kite); version moved to About | S | Screenshots |
| 1.4 | **Done 16 Dec.** In-app privacy policy screen (offline) + CI date check | S | The screen opens offline; CI passes |
| 1.5 | **Done 16 Dec.** Licence check and add the lifecycle-viewmodel-compose, lifecycle-runtime-compose and coroutines-test libraries; register rows | S | Register updated; build green |
| 1.6 | **Done 16 Dec.** Architecture skeleton: `domain/`, `data/`, `presentation/`, `di/AppContainer`; `tools/check_layers.sh` in CI (warn-only at first) | M | CI shows the layer report |
| 1.7 | **Done 16 Dec.** `DetectUiProfile` use case + unit tests (phone 411×891, head unit 1280×720 at 160/213/240 dpi, tablet 1280×800, TV, no touchscreen); logged at start | S | Tests pass; the log shows the profile |
| 1.8 | **Done 16 Dec.** Settings → Display → Screen layout (Auto / Phone / Tablet / TV), saved | S | Switching changes the layout at once |
| 1.9 | **Done 17 Dec** (Settings → Screen layout → Preview a screen size; test builds). Developer preview frame (debug and field-test): draws a chosen dp size scaled to fit, in landscape | M | The owner sees the head-unit layout on the phone |
| 1.10 | **Done 17 Dec** (car853, car1024 and an optional TV leg; pictures in `docs/screens/`). CI screenshots for the new profiles: 1280×720, 1024×600, TV 1920×1080 emulator | M | Screenshots for all profiles on each run |

## Phase 2: OBD connection helper (no rule changes; top priority for the car)

| # | Step | Size | Done when |
|---|---|---|---|
| 2.1 | **Mostly done 17 Dec:** the OBD screen moved to `presentation/obd` with `ObdViewModel` (unit-tested), over the domain `ObdRepository` and `UsbAdapters`; the wizard uses the same interfaces. The connection engine (`ObdManager`, `ObdPoller`, the Bluetooth, BLE and USB transports) still lives in `obd/` behind `data/bluetooth/ObdManagerLink`; it moves into `data/` once the field test has proved it, so a move does not mix with a behaviour change | M | All OBD unit tests |
| 2.2 | **Done 16 Dec.** `BLUETOOTH_SCAN` (never for location) + permission explanation; Bluetooth "turn on" request | S | Allow-list and privacy text updated |
| 2.3 | **Done 16 Dec** (Classic discovery + BLE scan, merged and ranked; unit-tested). Scan Classic + BLE together; list with type icon, name, signal and "OBD adapter" badge; name-matching rules as a unit-tested function | M | Tested with a fake scanner; on the car unit, the adapter appears |
| 2.4 | **Done 16 Dec** (Kite answers Android's PIN request; tries 1234, 0000, 6789, 1111; every step logged). In-app pairing for Classic: start the bond, auto-PIN (1234 → 0000 → 6789 → 1111), "Type 1234" fallback with copy, clear errors | M | Logged pairing steps in the field report |
| 2.5 | **Done 16 Dec** (known layouts FFF0, FFE0, 18F0, then any notify+write service; unit-tested picker and queue). `BleTransport`: connect, read the whole service table, pick the notify and write pair, split writes to the BLE packet size, rebuild replies up to `>` | L | ELM session works over BLE with the demo-style unit tests + a fake GATT |
| 2.6 | ✅ 17 Dec (D66): 8 steps with icons (Type, Allow, Bluetooth, Plug in, Find, Pair, Connect, Test), USB skips the Bluetooth steps, a "what to do" line per failure; opens from Settings, the status bar OBD icon and the first start (`docs/screens/*/08*-obd-*.png`) | M | Screenshots of every step; works on phone and tablet |
| 2.7 | **Done 16 Dec** (ticks in the helper's last step; full details on the OBD screen). Adapter test screen: adapter version, protocol, voltage, live RPM, with ticks | S | Shown after connect |
| 2.8 | **Done** (auto-connect at start; back-off 1, 2, 4 … 30 s; stops after 6 failed tries, Phase 0). Auto-connect to the saved adapter at start; reconnect with back-off (2 s, 5 s, 15 s, 30 s, then 60 s) | S | Simulated drop-outs in tests |
| 2.9 | **Done 16 Dec** (help list in the helper; field-test guide step 4). Troubleshooting screen + field-test guide update (BLE first on the car unit, then Classic, then USB) | S | `docs/FIELD-TEST-GUIDE.md` updated |
| 2.11 | ✅ 17 Dec: table of every value the car offers, the adapter conversation and adapter info on the OBD screen (both builds); supported-PID table in blocks 01–20, 21–40, 41–60, 61–80 (`PidGrid`, unit-tested) on screen and in `report.html`; raw log `obd_raw.log` in the report. Still read-only | M | Raw log in the next field report |
| 2.10 | ✅ 17 Dec (D65): `UsbTransport`, Kite's own driver for FTDI, CH340, CP210x, PL2303 and standard USB serial adapters; speed found with `ATI` | L | Unit tests with recorded byte streams; the helper tests it if they buy a USB adapter |

## Phase 3: new Home and swipe pages

| # | Step | Size | Done when |
|---|---|---|---|
| 3.1 | **Done 17 Dec.** `HomeViewModel` + `HomeUiState` (speed, rpm, fuel, temps, trip, odometer, lamps, status icons) from use cases | M | ViewModel tests with fake repos |
| 3.2 | **Done 17 Dec.** Status bar component (time, date, day, GPS, OBD, BT, voltage, temperature, warnings, demo) | S | Screenshots in 3 profiles |
| 3.3 | **Done 17 Dec** (side rail until 3.5, D52; `docs/screens/car853`, `car1024`, `tv`). Tablet Home: no scrolling, sized from the screen (gauge and text scale rules), warning lamps, card dock | L | Fits 853×480, 960×540, 1024×600, 1280×720 and 1280×800 with no scroll and no cut text (screenshot test) |
| 3.4 | **Done 17 Dec** (`docs/screens/car853/10…17-card-*.png`; Cameras lists the cameras and opens the Cameras page when parked; live tiles come with the R1 recorder work). Detail card overlay + the 8 cards (Engine, Fuel, Temps, Trip, Electrical, Motion, Cameras, Codes) | L | Each card in screenshots |
| 3.5 | **Done 17 Dec** (D53; moving lock tested in `MovingRuleTest`; Papers beside Car health until 3.6; Map shows GPS until 3.9). Swipe pager: Map · Home · Health · Settings · Expenses; page dots; opens on Home; "Park to use" lock while moving | M | Swipe works; the moving lock is tested with a fake speed |
| 3.6 | **Done 17 Dec** (`docs/screens/car853/04-health.png`, `19-papers-in-health.png`; the Papers lamp scrolls to Papers). Car Health page: KPI row + sections; Papers moved in here | M | Screenshots |
| 3.7 | **Done 17 Dec** (`docs/screens/car853/07-more.png`; backup shows "None yet" until 4.1). Settings page: KPI row + sections (1.4 layout) | M | Screenshots |
| 3.8 | **Done 17 Dec** (`docs/screens/car853/03-expenses.png`). Expenses page: KPI row + sections | S | Screenshots |
| 3.9 | **Done 17 Dec** (`docs/screens/*/18-map-page.png`; the demo car draws a labelled made-up loop; real GPS draws the drive, memory only). Map page, offline trip view (track on a grid, compass, GPS data) | M | Demo trip draws a track |
| 3.10 | **Done 17 Dec** (`store/screenshots/phone/01-dashboard.png`; D55: one Home for every screen, heading row opens the Map). Phone profile: same parts, stacked and scrolling; bottom tabs kept | M | Phone screenshots |
| 3.11 | **Done 17 Dec** (`docs/screens/tv/20-dpad-left-to-map.png`: D-pad left from Home opens Map; focus ring on custom controls, 48 × 27 dp margins, banner and TV launcher entry). TV profile: D-pad focus on every control, focus ring, safe margins, D-pad left/right between pages, TV banner + leanback launcher entry (touchscreen not required) | M | TV emulator screenshots; D-pad smoke test in CI |
| 3.12 | **Done 17 Dec** (`docs/screens/car853/01-dashboard.png`, no system bars). Immersive mode on tablet Home (hide system bars; a swipe shows them) | S | Head-unit screenshot without bars |

## Phase 4: daily features (no rule changes)

| # | Step | Size |
|---|---|---|
| 4.1 | **Done 17 Dec** (D59; Settings → Backup and restore, `docs/screens/*/22-backup.png`). Backup file export and import (zip, optional AES password, preview, restore) | M |
| 4.2 | **Done 17 Dec** (D59; `res/xml` rules, unit test, smoke test reinstalls and checks). Android automatic backup on, with include/exclude rules; `bmgr` test in CI | S |
| 4.3 | **Mostly done 17 Dec** (D60; screen, CLDR lists, checks; district lists for every state from the RTO list, D63; only PIN → district waits for India Post's file). Profile screen + offline country, state and district lists + PIN lookup (data files built by a script; GODL-India and CLDR credits) | M |
| 4.4 | **Done 17 Dec** (D61 plate check; D63 catalogue of 136 variants and 1,356 RTO codes from the owner's lists, `docs/CAR-DATA.md`). Oil and colours left out: placeholders in the source. Car catalogue v1 (top 15 brands, about 100 models; sizes, tank, engine, oil, tyres, colours; source and date per entry) + RTO lists per state + plate check | L |
| 4.5 | **Done 17 Dec**: red line learned from OBD (highest real RPM, never the demo), the car's own odometer offered when it reports PID A6; brand → model → variant picker fills the form (D63). "My car" picker flow using the catalogue; odometer and redline notes | M |
| 4.6 | **Done 17 Dec** (D61). Reminders: daily about 4 am check, 30/7/1-day alerts, monthly challan nudge | S |
| 4.7 | **Done 17 Dec** (D62; Car settings). "Ask Gemini" handoff + paste-back parser with range checks | M |
| 4.8 | Official links fixed after the helper's test from India | S |

## Phase 5: on-device reading (no rule changes; one licence check)

| # | Step | Size |
|---|---|---|
| 5.1 | Licence check: ML Kit text recognition (bundled) versus Tesseract; record the choice | S |
| 5.2 | Photo → text → DL, RC and FASTag field patterns (unit-tested on sample text) → confirm screen | L |
| 5.3 | Share a DigiLocker or mParivahan PDF into Kite → read the dates → update the paper | M |

## Phase 6: online features (only after the owner approves D45)

| # | Step | Size |
|---|---|---|
| 6.1 | INTERNET in the Play build only; CI check that no analytics, crash or ads libraries come in. **Done early for map downloads (D57)** | S |
| 6.2 | Wi-Fi OBD adapters (join the adapter's Wi-Fi for this app only; `192.168.0.10:35000`) | M |
| 6.3 | Offline maps: monthly CI job cuts Protomaps state files → GitHub Releases; MapLibre viewer; download per state on Wi-Fi. **Replaced 17 Dec 2026 by D57:** Kite's own tiles (`.kmap`) from `tools/map/build_tiles.py`, Settings → Maps, no MapLibre; plan in `docs/MAP-PLAN.md` | L |
| 6.4 | AI fallback for cars not in the catalogue (Firebase AI Logic, Flash-Lite `-latest`, App Check, 5 per day) | M |
| 6.5 | Privacy policy, Data safety and `store/PLAY-CONSOLE.md` updated | S |

**Order:** Phase 1 (1.1–1.8, done), **Phase 0 (stability) now**, then Phase 2 (the car needs OBD), then the rest of Phase 1, Phase 3, 4, 5, and 6 only when approved.
Builds: 0.1.1 after Phase 0, 0.2.0 after Phase 2, 0.3.0 after Phase 3, signed as in D44.

---

# Part 3: decisions for the owner

| # | Decision | My recommendation |
|---|---|---|
| D45 | Allow the internet in the Play build for exactly: offline map download, the setup AI fallback, and Wi-Fi OBD adapters. Still no analytics, ads, crash reporting or accounts | Yes, but only when Phase 6 starts |
| D46 | New icon from the owner's art, with the Suzuki badge painted out | Yes |
| D47 | Page order `Map · Home · Health · Settings · Expenses`, opening on Home | Yes (a one-line swap if you meant the other side) |
| D48 | Clean architecture with manual wiring (no Hilt), moved step by step | Yes |
| D49 | OBD helper: BLE first on head units, then Classic with auto-PIN, USB as backup; Wi-Fi after D45 | Yes |

Also still open: CLAUDE.md says "no maps, no ML until the first field report is reviewed". Phases 5 and 6 need the owner to lift that.
Phases 1–4 are allowed today: they are daily features (D38) and UI work.
