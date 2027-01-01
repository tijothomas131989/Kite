# Play readiness: Kite (Google Play)

## Status on 18 Dec 2026 (before the closed test, build 0.3.0)

Since the first audit (13 Dec, kept below for history) the Play build gained offline maps with downloads, the Rust world core, the OBD helper (Bluetooth, BLE, USB), profile and car cards, Gemini questions, backup, Connect to family and a crash check on every change. What that changes for Play:

| Item | Status |
|---|---|
| Package `app.kite.drive`, compileSdk/targetSdk 36, minSdk 26 | **Done** |
| Versions: 0.1.0, 0.1.1, 0.2.0 (codes 1–3) in internal testing; **0.3.0 (code 300)** next for the closed test; 1.0.0 (10000) for production (D73) | **Ready** |
| Signing: upload key `kite-drive-upload.jks` (D44). CI signs once the four secrets exist; until then `unsigned-draft` and Claude signs | **Done** (secrets: owner, optional) |
| Native code: our own `libkite_core.so` (Rust, D58) for arm64-v8a and armeabi-v7a, 16 KB aligned, native debug symbols in the bundle | **Done** (CI checks) |
| Permissions: allow-list in `tools/play-permissions.txt`, checked by CI on the release APK. New: INTERNET and ACCESS_NETWORK_STATE, only for map downloads | **Done** |
| No foreground service, no background location, no high-rate sensors, no AD_ID in the Play build. Map downloads use the job scheduler on Wi-Fi (mobile data only when the user turns it on, D83) | **Done** |
| Privacy policy (web and in-app, identical, effective 18 Dec): map downloads, family sharing, Gemini, backup, delete-all | **Done** |
| Data safety: still "no data collected or shared" (reasons in `store/PLAY-CONSOLE.md` §7) | **Done** (owner confirms on Google's help page) |
| Content rating, target audience 18+, ads none, app access notes without a car, and maps | **Done** (`store/PLAY-CONSOLE.md` §4–6) |
| Listing texts: title, short (78/80), full (3,968/4000), release notes 0.3.0 and 1.0.0 | **Done** (`store/listing/`) |
| Icon, feature graphic, TV banner | **Done** |
| Phone and tablet screenshots, refreshed by CI on every app change | **Done** |
| Map credits: OpenStreetMap (ODbL), Copernicus DEM and Sentinel-2, ESA WorldCover in Licences and on the map | **Done** |
| Crash check on phone, tablet, car unit (Android 10) and Android TV, every app change (D72) | **Running** (first results pending) |
| All-India map catalogue published (the listing promises every district) | **In progress**: Kerala test run, then all states |
| Real-device pass on the car unit and a phone | **Owner/helper**: install 0.3.0 from the closed test |
| Closed test: 12 testers opted in for 14 days (personal account) | **Owner** |
| Android TV form factor in Play | **Off** for now (D55); needs TV screenshots and a TV review |

What only you can do: create the closed-test track, add 12+ testers, upload the signed 0.3.0 `.aab` I send you, and after 14 days apply for production with 1.0.0. Step by step: `store/PLAY-CONSOLE.md`.

---

# Original audit (13 Dec 2026, kept for history)


Audit date: 13 Dec 2026. Branch `ccr-0413fcf5-3m0j0x`, commit `101b298`, last CI build 60 (green).
No code has been changed for this audit.

Status words: **Done** · **Partly** · **Missing** · **Decision** (needs your decision) · **N/A** (does not apply to this repo today).
"Verified" means checked against an official Google page (sources at the end). "Not verified" means I could not open the official page and say so instead of guessing.

## Status after the work (13 Dec 2026)

Your answers: package `in.Kite.app` (used as `in.kite.app`, see below), name Kite, ship the daily features + cameras + report export, screen capture test out of Play, email may be public, fix the rest. The other decisions followed my recommendations (D41 in `docs/DECISIONS.md`).

| # | Item | Status |
|---|---|---|
| 1 | compileSdk/targetSdk 36, minSdk **26**, AGP 8.13, Gradle 8.13 | **Done** |
| 1 | Package `app.kite.drive` (D44); first build 0.1.0 / code 1, later versionCode = major×10000+minor×100+patch | **Done** |
| 1 | Signed .aab, R8 + resource shrinking, keep rules (kotlinx-serialization; no JNI/Filament exists) | **Done** (signed once the 4 secrets exist) |
| 2 | arm64-v8a + armeabi-v7a, NDK r28, 16 KB check that fails the build | **Done** (passes: `libandroidx.graphics.path.so` aligned 16384) |
| 2 | Rust release build | **N/A**: no Rust in the repo |
| 2 | Native debug symbols | **Done** (configured; nothing to extract: no own native code) |
| 3 | CI builds and uploads the .aab; `release.yml` with KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD; keys never printed or committed | **Done** |
| 4 | Permission list with reasons; allow-list check in CI catches library-added ones | **Done** |
| 4 | No background location, foreground service or high-rate sensors in the Play build | **Done** |
| 4 | Precise location justification | **Done** (text in `store/PLAY-CONSOLE.md`) |
| 4 | USB via the system picker, no all-files access; hardware not required | **Done** |
| 5 | Welcome and consent screen before any permission prompt | **Done** |
| 5 | Privacy policy link in More, `docs/privacy.html` | **Done**, but GitHub Pages must be switched on by you (`docs/.nojekyll` serves the files as they are) |
| 5 | Delete all my data | **Done** |
| 5 | Data safety answers and SDK list | **Done** (`store/PLAY-CONSOLE.md`) |
| 6 | Demo mode on every main screen; reviewer instructions | **Changed** (demo car buttons off since D183; every screen still opens without a car) |
| 7 | No prompts or typing while moving | **Done** (welcome, Allow buttons, More → App all lock while moving) |
| 7 | Phones, tablets, 1280×720, rotation, edge-to-edge | **Partly**: emulator screenshots at 1080×1920 and 1920×1080; the X30 itself still needs the helper |
| 7 | No crash on denied permission / no internet | **Partly**: smoke test on the emulator in CI; a real-device pass is still needed |
| 7 | Memory and heat | **Partly**: continuous sensor logging is off in the Play build; no measurement on the X30 yet |
| 7 | Send feedback | **Done** (email with version and device) |
| 8 | Icon 512, feature graphic | **Done** (new gauge artwork, no Suzuki marks) |
| 8 | Phone and tablet screenshots | **Done by CI** (`store/screenshots/`) |
| 8 | Title, short, full, release notes | **Done** (25/30, 79/80, ~2,500/4000, ~350/500) |
| 8 | Licences screen | **Done** (More → Open-source licences; no Filament or map data in the app) |
| — | Package | **Done**: `app.kite.drive` (D44). Permanent after the first upload. |
| — | Name "Kite" | **Risk noted**: Zerodha's well-known trading app is "Kite". The listing title is "Kite: Car Dashboard" and says it is not affiliated with Zerodha. Play may still flag a similar name; not checked against trademarks. |

---

## Read this first: facts that change the plan

1. **There is no Rust and no Filament in this repo.** It is 100% Kotlin + Jetpack Compose. No `.rs`, `Cargo.toml`, CMake, JNI or `System.loadLibrary`. Filament (3D) belongs to R7 in the plan, which is not started. The Rust/Filament/JNI items below are N/A until you decide that code goes into version 1.
2. **One native library still ships:** `libandroidx.graphics.path.so`, pulled in by Compose (CI log: "Unable to strip … libandroidx.graphics.path.so"). So the 16 KB check still matters, for that library.
3. **The app today is the "Kite Probe"**: a field-test tool for R0, plus the daily car-care features (D38). `CLAUDE.md` says nothing beyond R0 ships until you have reviewed the first field report. A Play release is your call (Decision D-3).
4. **The icon shows the Suzuki badge and "WAGONR"** (open item O9). Play's intellectual-property rules forbid using other companies' trademarks without permission, so new artwork is needed before upload.
5. **The name.** "Kite" is Zerodha's well-known trading app. Your listing needs a clearly different name, and the package name must be chosen before the first upload (it can never change).
6. **Account type matters.** For a *personal* developer account created after 13 Nov 2023, Google requires a closed test with **12 testers opted in for 14 days in a row** before you can apply for production (verified). Plan two to three weeks for this.

---

## 1. Build

| Item | Status | Finding |
|---|---|---|
| compileSdk 36 | **Missing** | Now 35. Needs a newer Android Gradle Plugin: today AGP 8.7.3 with Gradle 8.10.2. The lowest AGP documented to work with API 36 is 8.9.1 (verified, Health Connect setup page). Current AGP is 9.5 (needs Gradle 9.6). Plan: AGP 8.13.x (last 8.x line), which keeps the build script as it is; AGP 9 changes Kotlin setup. |
| targetSdk 36 | **Missing** | Now 35. Required for new apps and updates since 31 Aug 2026; extensions ran to 1 Nov 2026 (verified). Targeting 36 also means: no orientation lock on screens ≥ 600 dp, no edge-to-edge opt-out, predictive back on (verified). Kite locks no orientation, already uses `enableEdgeToEdge()`, and uses Compose `BackHandler`, so I expect little change. To check on a device. |
| minSdk | **Done (for you to confirm)** | **minSdk is 26 (Android 8.0).** Open item O2 says to confirm it after the first device report. |
| Package name | **Decision** | Now `app.kite.probe` (provisional, O6). Permanent once uploaded. See D-1. |
| versionCode / versionName | **Partly** | versionCode = the GitHub run number, versionName `0.1.0`. A new release workflow would start its own run numbers, so release builds need their own rule (for example versionCode set from a tag). |
| Signed release .aab | **Missing** | Only a debug APK is built. No release signing config. |
| R8 / minify | **Missing** | `isMinifyEnabled = false`. R8 full mode is the default once minify is on (verified). Keep rules needed: kotlinx-serialization (`@Serializable` report and store classes) and enum names saved to disk. JNI/Filament keep rules: N/A (none exist). |

## 2. Native code

| Item | Status | Finding |
|---|---|---|
| arm64-v8a + armeabi-v7a | **Partly** | No own native code. The one library `.so` ships for every ABI the library provides. Can be limited with `abiFilters`. See D-12. |
| NDK r28+ | **N/A** | No NDK build. r28 and newer align to 16 KB by default (verified). |
| 16 KB alignment check | **Missing** | Required for apps targeting 35+ with native code. Updates that fail cannot be released from **1 Feb 2027** (verified). Plan: a CI step with `zipalign -c -P 16 -v 4` plus Google's `check_elf_alignment.sh`, failing the build if wrong. Whether the androidx graphics-path version in our Compose BOM is 16 KB aligned: **not verified**, the check will tell. |
| Optimised Rust release build | **N/A** | No Rust. |
| Native debug symbols | **N/A for own code** | Nothing of ours to symbolise. Can set `debugSymbolLevel` for library symbols; the official page for this could not be read (not verified). |

## 3. Signing and CI

| Item | Status | Finding |
|---|---|---|
| Workflow that builds the .aab | **Missing** | Today's workflow: tests, lint, debug APK, INTERNET guard, licence report. |
| Secrets KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD | **Missing** | You add them in GitHub → Settings → Secrets. I never see them. The keystore is your **upload key**; Google holds the app signing key (Play App Signing). |
| Upload to Play | **Decision** | Uploading straight to Play from CI needs one more secret (a Play service-account JSON). Without it, CI attaches the .aab to the run and you upload it in Play Console. The very first upload is normally done by hand in Play Console (not verified). See D-8. |
| Never commit or print keys | **Done** | No keystore in git. `.gitignore` covers keystores. CI prints only the public debug certificate fingerprint. |

## 4. Permissions

Every permission the app asks for today (from `AndroidManifest.xml`):

| Permission | Why | Feature | Keep? |
|---|---|---|---|
| `ACCESS_FINE_LOCATION` | GPS speed and distance for the trip computer; GPS accuracy check | Dashboard, trip, Location check | Keep (precise is essential for speed). **Play now requires a precise-location declaration; enforcement 27 Jan 2027** (found by search, not read on the page). Draft below. |
| `ACCESS_COARSE_LOCATION` | Android requires it alongside fine | same | Keep |
| `BLUETOOTH_CONNECT` | Connect to the paired OBD adapter | OBD, dashboard, Health | Keep |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (max SDK 30) | Same, Android 11 and older | OBD | Keep |
| `CAMERA` | Camera preview, stills, test clips | Cameras check, stress test | Keep if cameras ship in v1 (D-3) |
| `POST_NOTIFICATIONS` | Papers due-date reminders; screen capture notice | Papers | Keep |
| `RECEIVE_BOOT_COMPLETED` | Re-arm the daily reminder after a restart | Papers | Keep |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Screen capture test of the maker's 360 app (D40) | Cameras check | **Decision D-5** |
| `HIGH_SAMPLING_RATE_SENSORS` | Sensor rate test above 200 Hz | Probe sensor test | Remove from the Play build unless the Probe tests ship |
| Library-added permissions | **Missing check** | — | Plan: a CI step that prints the merged manifest's permissions so nothing hides there. |

| Item | Status | Finding |
|---|---|---|
| No background location | **Done** | No `ACCESS_BACKGROUND_LOCATION`; GPS runs only while the app is open. |
| Precise location justification | **Missing** | Draft: *"Kite shows the car's speed and measures trip distance from GPS while the dashboard is open. Approximate location (about 1–3 km) cannot measure speed or distance. Location is used only while the app is visible, is never sent off the device, and is not used for ads."* |
| USB through the system picker | **Done** | Report export uses "Save to…" (`CreateDocument`); the stress test's USB target uses `OpenDocumentTree`. No storage or all-files permission. USB camera details use Android's own per-device prompt. |
| Foreground service types declared | **Done in code / Missing in Play Console** | `mediaProjection` service declared. Play needs an FGS declaration with a **demo video** for each type (verified by search). Play's listed use case for mediaProjection is projecting to another display. Recording another app's camera view is a weaker fit, so review risk is real. |
| Camera, GPS, Bluetooth, telephony, USB not required | **Done** | `required="false"` for camera, autofocus, external camera, USB host, Bluetooth, GPS. No telephony permission, so nothing implies telephony. |

## 5. Privacy

| Item | Status | Finding |
|---|---|---|
| Explanation and consent screen before permissions | **Missing** | Today the app asks for location, nearby devices and camera **all at once on first start**, with no explanation screen first (`StartupPermissions`). Needs an intro screen: what each permission is for, with Allow / Not now. |
| Privacy policy link in Settings | **Missing** | Required for every app, in Play Console and inside the app, even if it collects nothing (verified by search). Needs a public URL; see D-7. |
| Delete recordings and app data | **Partly** | Old runs are deleted automatically (500 MB cap); expenses can be deleted one by one. No "Delete all my data" button yet. |
| Data safety answers | **Missing (draft below)** | — |
| `docs/privacy.html` | **Missing** | Will cover camera, location, recordings, OBD, exports. "Sharing between devices" does not exist in v1 (the TV and family sharing are out of scope), and the policy will say so. |

**Data safety draft:** no INTERNET permission, so no data leaves the device through the app. Data processed only on the device does not count as "collected" (verified by search).
- Data collected: **none**. Data shared: **none**.
- Third-party SDKs: none for analytics, ads, crash reporting or remote config. Libraries in the app are AndroidX (Activity, Compose, Material 3, icons, Core), Kotlin stdlib, kotlinx-serialization and kotlinx-coroutines; all Apache-2.0 and none of them send data.
- To check: the user can export a report zip or share a health summary through the share sheet. Google says moving data from one app to another on the device can count as sharing. Whether a user-started share is exempt: **not verified**. I will re-check before you fill in the form.
- Encryption in transit / deletion request: N/A (nothing transmitted; data deletion is in the app).

## 6. Reviewer and tester access

| Item | Status | Finding |
|---|---|---|
| Demo mode | **Off** (D183) | When on, the **Demo car** simulates OBD (dashboard, trip, lamps, Health). Papers, Expenses and Themes need no car. **No demo for cameras** (empty without a camera), Health shows no sample fault codes, and USB has no demo. Needs a single "Try demo" switch that fills every main screen. |
| Instructions for the Google reviewer | **Missing** | To write (short, in Play Console's App access section). |

## 7. Safety and quality

| Item | Status | Finding |
|---|---|---|
| No setup, typing or permission prompts while moving | **Partly** | Papers, Expenses and Health lock while moving; forms close when the car starts moving; trip reset and car settings are locked. **But the start-up permission prompts appear even when moving.** |
| Phones, large tablets, 1280×720 | **Partly** | Three layouts by width (D29). Seen on one phone only. The X30 (1280×720) is not seen yet. |
| Rotation, resizing, edge-to-edge | **Partly** | No orientation lock; navigation state survives rotation (`rememberSaveable`); edge-to-edge is on. Not tested on a device with Android 16 targeting. |
| No crash on denied permission or no internet | **Done (by design), untested on Play build** | Each screen asks again with a reason (`PermissionGate`). No INTERNET at all. |
| Memory and heat on 4 GB | **Partly** | Preallocated buffers; sensors limited to 20 Hz; stress test stops when hot; logs capped at 500 MB. Continuous 20 Hz logging of every sensor is a Probe behaviour. Decide if v1 keeps it (D-3). |
| Send feedback button | **Missing** | With no INTERNET permission, it would open the email app with app version and device model filled in (optionally attach the report zip). Needs a public email (D-7). |

## 8. Store files (`/store`)

| Item | Status | Finding |
|---|---|---|
| Icon 512×512 | **Missing / blocked** | 32-bit PNG with alpha, ≤ 1024 KB (verified). Blocked on new artwork without Suzuki marks (D-6). |
| Feature graphic 1024×500 | **Missing** | JPEG or 24-bit PNG, no alpha; required to publish (verified). |
| Phone screenshots 1080×1920, 2–8 | **Missing** | Up to 8 per device type; min 2 overall (verified). |
| Tablet screenshots 1920×1080, 4+ | **Missing** | 16:9 landscape recommended; tablet range 1080–7680 px (verified). |
| How to make screenshots | **Decision** | I cannot run Android here. Options in D-9. |
| Title 30, short 80, full 4000 | **Missing** | Limits verified. |
| Release notes 500 | **Missing** | The 500 limit is **not verified** (search found 500 only for promotional content). I will check the field in Play Console terms before writing. |
| Only real features | — | Will be held to features that work on a device today. |
| Names different from Zerodha's "Kite" | **Decision** | Ideas below, **not yet checked** for clashes on Play or for trademarks. |
| Licences screen | **Missing** | No in-app open-source notices. Needed for the AndroidX/Kotlin (Apache-2.0) libraries. No Filament or map data in the app today. |

**Name ideas** (all unchecked): *Gaadi Dash*, *DashMitra*, *Wheelwise Car Companion*, *RoadLedger*, *Vandi Mate* (close to "Ente Vandi", so probably avoid).

---

## Decisions I need from you

| # | Question | My recommendation |
|---|---|---|
| D-1 | **Package name** (permanent). Today `app.kite.probe`. | Choose after the app name, without "kite" or "probe", for example `in.<yourname>.<appname>`. Please type the exact name to confirm. |
| D-2 | **App name** for the store. | Pick one from the ideas above or your own; I then check it. |
| D-3 | **What ships in v1?** The Probe test tools (stress test, codec test, sensor rate test, report export, screen capture test), or only the daily features (dashboard, OBD, papers, expenses, health, themes, cameras preview)? | Ship the daily features plus cameras and report export. Keep the stress/codec/sensor-rate tools in a separate "field test" build for the helper. It also lifts the R0 gate in `CLAUDE.md`, so please confirm. |
| D-4 | **Rust and Filament.** Not in the repo. In v1 or later? | Later (R7). v1 stays pure Kotlin, smaller and lower risk. |
| D-5 | **Screen capture test (mediaProjection) in the Play build?** It needs a Play declaration with a video, and its use case fits Play's description loosely. | Leave it out of the Play build; keep it in the field-test build. |
| D-6 | **New icon artwork** without the Suzuki badge and "WAGONR". | You provide a new image, or ask me for a simple kite mark drawn from scratch. |
| D-7 | **Public email and privacy-policy address.** The store listing needs a contact email (I believe it is shown publicly; not verified), and the policy needs a public URL. You gave `tijothomas13@gmail.com`. OK to show it publicly? Where to host the policy (GitHub Pages needs a public repo or a separate public repo)? | A separate small public repo with GitHub Pages for the policy, and a dedicated support email if you prefer not to show your personal one. |
| D-8 | **Upload:** CI attaches the .aab for you to upload by hand, or CI uploads to Play (needs a 5th secret, a Play service-account key)? | By hand first; automate after the first release. |
| D-9 | **Screenshots:** (a) the helper takes them on the X30 and a phone, (b) I add a JVM screenshot test (Paparazzi, Apache-2.0, after the licence check) that draws the screens at exact sizes in CI. | (b) for exact sizes and demo data, plus (a) for one real-car shot. |
| D-10 | **Developer account:** personal (12 testers × 14 days) or organisation (needs a D-U-N-S number)? | Personal, unless you have a company. Start finding 12 testers now. |
| D-11 | **minSdk 26** (Android 8.0) OK? | Keep 26 until the first device report. |
| D-12 | **ABIs:** limit to arm64-v8a + armeabi-v7a? Drops x86 Chromebooks and emulators. | Yes, as you asked. The .aab is split per device anyway. |

## What only you can do in Play Console

Create the developer account and verify your identity. Create the app. Enrol in Play App Signing and upload the first .aab. Fill in App content: privacy policy URL, Data safety, App access (reviewer notes), Ads (none), Content rating, Target audience, the foreground-service and precise-location declarations. Write the store listing (I draft it). Run the 12-tester closed test for 14 days. Then apply for production.

## Sources

Read on the official page:
- https://developer.android.com/guide/practices/page-sizes (16 KB rule, 1 Feb 2027, NDK r28, zipalign check)
- https://developer.android.com/about/versions/16/behavior-changes-16 (orientation, edge-to-edge, predictive back for API 36)
- https://developer.android.com/develop/background-work/services/fgs/service-types (mediaProjection type)
- https://developer.android.com/build/shrink-code (R8 full mode default)
- https://developer.android.com/guide/topics/manifest/uses-feature-element (implied features)
- https://developer.android.com/build/releases/gradle-plugin (AGP 9.5, Gradle 9.6)

Found by official-site search (support.google.com is blocked in this environment, so not opened directly):
- https://support.google.com/googleplay/android-developer/answer/11926878 (target API 36 from 31 Aug 2026)
- https://support.google.com/googleplay/android-developer/answer/14151465 (12 testers, 14 days)
- https://support.google.com/googleplay/android-developer/answer/13392821 (FGS declaration with video)
- https://support.google.com/googleplay/android-developer/answer/9866151 (graphic assets)
- https://support.google.com/googleplay/android-developer/answer/9859152 (title 30, short 80, full 4000)
- https://support.google.com/googleplay/android-developer/answer/10787469 (Data safety, privacy policy for all apps)
- https://support.google.com/googleplay/android-developer/answer/17033915 (precise location declaration)
- https://developer.android.com/health-and-fitness/health-connect/get-started (AGP 8.9.1 for compileSdk 36)
