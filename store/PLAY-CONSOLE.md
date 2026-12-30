# Play Console: what to fill in for Kite

Everything here is ready to copy. Files: `store/listing/` (texts), `store/graphics/` (icon, feature graphic), `store/screenshots/` (phone and tablet).
Package: `app.kite.drive` (D44, permanent after the first upload).
Builds so far (internal testing): 0.1.0 (code 1), 0.1.1 (code 2), 0.2.0 (code 3). Version codes now come from the clock, so every build is higher than the one before (D155). Upload the `.aab` from the test-build page, or one from the Release workflow.
Privacy policy: https://tijothomas131989.github.io/Kite/privacy.html (effective 29 Dec 2026)

## 0. Before every upload (checklist)

1. CI green on the commit you release: Android build, Release smoke test, **Crash hunt** (phone, tablet, car unit, TV) and Store screenshots.
2. Maps: the Map India run has published `catalog.json` for **all states** (Settings → Maps lists every state). The listing says "every district of India"; do not upload until that is true.
3. Screenshots in `store/screenshots/` come from that commit (CI commits them).
4. If data handling changed: both privacy copies updated (CI fails if they differ) and section 7 below re-checked.
5. Release notes for this version in `store/listing/release-notes-<version>.txt` (500 characters at most).

## 1. Upload key

The upload key is `kite-drive-upload.jks` (alias `upload`, one password for store and key, valid to 2054).
Claude made it on 15 Dec 2026 and sent it, with its password file, to the owner in the Claude app. It is not in this repo and must never be.
Keep the .jks and the password in two safe places (password manager plus a USB stick or private cloud folder).

To let CI sign future releases, add the four secrets once, in Termux, from the folder that holds the .jks:

```
gh secret set KEYSTORE_BASE64 -R tijothomas131989/Kite < <(base64 -w0 kite-drive-upload.jks)
gh secret set KEYSTORE_PASSWORD -R tijothomas131989/Kite < kite-drive-upload-password.txt
gh secret set KEY_PASSWORD -R tijothomas131989/Kite < kite-drive-upload-password.txt
gh secret set KEY_ALIAS -R tijothomas131989/Kite --body upload
```

Without Termux, in the phone's browser: github.com → the Kite repository → Settings → Secrets and variables → Actions, and set the same four secrets. `KEYSTORE_BASE64` is the .jks file written as base64 text (ask Claude for it); `KEY_ALIAS` is `upload`.
The APK and AAB Generator and the Release workflow check the saved key against Play's certificate and stop if it is another one.

Until then, run Actions → Play release with signing `unsigned-draft`, and ask Claude to sign the bundle.
If the upload key is ever lost, Play can reset it, because Google holds the real app-signing key (Play App Signing).

## 2. Build the release

GitHub → Actions → **Release** → Run workflow → version `1.0.0`. Or push a tag `v1.0.0`.
Download the artifact `kite-1.0.0-play`. It contains:
- `.aab`: upload this to Play.
- `mapping.txt`: Play usually takes it from the bundle; upload it under App bundle explorer → Downloads if Play asks.
- `native-debug-symbols.zip`: symbols for Kite's own native library (the Rust world core, `libkite_core.so`, D58). Play normally reads them from the bundle; if it warns about missing symbols, upload this file under App bundle explorer → Downloads → Native debug symbols.
- The app ships for ARM 64-bit and 32-bit (arm64-v8a, armeabi-v7a), 16 KB page aligned (checked by CI).

Until the four signing secrets exist, Claude builds 0.3.0 and later with `unsigned-draft`, signs the bundle with the upload key in its session, and sends you the signed `.aab` in the Claude app.

## 3. Create the app

- App name: **Kite**. Default language: English (India), en-IN. App, Free.
- Accept the declarations. Play App Signing: keep Google's recommended option.

## 4. App content (Policy → App content)

| Section | Answer |
|---|---|
| Privacy policy | https://tijothomas131989.github.io/Kite/privacy.html |
| Ads | **No**, the app has no ads. |
| Sign-in details (was "App access") | **Is any part of your app restricted? No.** No sign-in, payments, codes or PINs; every screen opens without a car through the demo car. If Play still offers a notes box, paste section 5. |
| Content rating | Questionnaire, category **Utility, Productivity, Communication or Other**. Answer **No** to violence, sexual content, language, controlled substances, gambling and user-generated content. Users interact or exchange content: **No** (Connect to family hands files to Android's share menu, and can send the car's details over Bluetooth from the user's phone to their own car screen; there is no chat, no profiles visible to others and no in-app messaging). Shares location with other users: **No**. Digital purchases: **No**. Unrestricted internet access: **No** (the app only downloads its own map files; it has no browser). Expected rating: Everyone / 3+. |
| Target audience | **18 and over** only. Not designed for children. |
| News app | No. |
| Government app | **No**. The app links to Parivahan and NPCI pages but is not affiliated with them. The listing says so. |
| Financial features | **None**. An expense list is not a financial service. |
| Health | No health features. |
| Advertising ID | **No**. The app does not use it, and CI checks that no library adds the AD_ID permission. |
| Foreground service | **Declare two types**: camera and location. See section 6b. Map downloads use Android's job scheduler, which needs no declaration. |
| Location permissions / precise location | See section 6. |
| Data safety | See section 7. |

## 5. App access: instructions for the reviewer

Paste this into App access → Add instructions (name: "Demo car"):

> No account or login. The app works offline; the internet is used only to download map files on Wi-Fi (or on mobile data if the user turns that on in Settings → Maps).
> Most screens use live data from a car's OBD-II adapter. To review without a car:
> 1. On first start, tap "Try the demo car first (no permissions)". Or open Settings (the gear; "More" on a phone) → Demo car.
> 2. Dash: the simulated car drives with speed, RPM, coolant and a check-engine lamp.
> 3. Health: two sample fault codes (P0133, P0420) explained, with a verdict.
> 4. Papers and Expenses need no car: add a date or an expense by hand. To test SMS fill-in, paste this into the Expenses SMS box: "Rs.135.00 debited from your FASTag for KL07CD4321 at Paliyekkara Toll Plaza on 10-12-26 12:41. Avl Bal Rs.1,240.50"
> 5. Cameras: shows the cameras the device makes available. A phone shows its own cameras.
> 6. Maps: on Wi-Fi, open Settings → Maps → All of India → Kerala → Kottayam → Download. The queue shows progress, Pause and Resume. Then open the map from Home.
> 7. Settings → Connect to family and Backup and restore: send or save files through Android's own share menu and file picker.
> Permissions are all optional. With a real car, forms lock while it moves; the demo car never locks anything. Stop the demo in Settings → Demo car.

Before you paste: install the release on a phone and check steps 2, 3 and 4 still match exactly what you see. The sample SMS is the one the unit tests use (`ExpensesTest`).

## 6. Precise location declaration

Play Console → App content → Location permissions (form of Dec 2026):
- User-facing features: tick **Navigation** (position and heading on the offline map) and **Other**.
- Other, if a box appears: "GPS speedometer and trip computer: Kite shows the car's speed and measures trip distance from GPS while the dashboard is open, when no OBD-II adapter gives the speed."
- Precise location reason: "Kite is a car dashboard. While the app is open it uses GPS to show the car's speed, compass heading and position on its offline map, and to measure trip distance. Approximate location (about 1 to 3 km) cannot measure speed or distance, and cannot show which road the car is on, so these features would not work. Location is used only while the app is visible, never in the background. It is never sent off the device: there is no account or server, and it is not used for ads. The user can export a trip report, which reduces location precision by default. Kite targets Android 16 (API 36); a one-time location button would not work for a speedometer that needs a fix every second while driving."

Other declarations answered on 18 Dec: Advertising ID **No**. Health apps: **no box ticked** (Car health is the vehicle, not a person); if Play insists, tick Other with "None. Kite is a car app. 'Car health' means the vehicle's engine fault codes read from the car, not human health. The app has no health, fitness or medical features."

Older short text, if asked elsewhere:

If Play Console asks why the app needs precise location:

> Kite shows the car's speed, compass heading and position on its offline map, and measures trip distance, from GPS while the app is open. Approximate location (about 1 to 3 km) cannot measure speed, distance or the road the car is on. Location is used only while the app is visible, never in the background, is never sent off the device, and is not used for ads.

No background location permission is requested. During a recording, location continues under the foreground service, with its notice.

## 6b. Foreground service declaration (recording)

Play Console → App content → Foreground service permissions. Play asks for a short video: record your phone screen while you open Settings → Recording, tap Record now, leave Kite, open the notice and tap Stop.

- **Camera:** "Dash camera. When the user taps Record, or turns on 'Record by itself' for a car unit, Kite records the car's camera to the user's pendrive. The recording must continue while another screen is in front (navigation, radio, the car's reverse view). A notification with a Stop button is shown the whole time."
- **Location:** "While that recording runs, Kite writes the GPS position and speed into a file beside the video, so the user knows where each recording was made. It stops when the recording stops."

Also update the store description: it now records drives (with video), gives offline directions and can be the car unit's home screen.

## 7. Data safety form

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Is all user data encrypted in transit? | Not asked when nothing is collected. |
| Do you provide a way for users to request that their data is deleted? | Not asked when nothing is collected. The app has Settings → Delete all my data anyway. |

Why "No" is correct:
- The app has no third-party SDKs and sends nothing to the developer or anyone else. Data handled only on the device does not count as collected.
- The Play build has the INTERNET permission for one thing only: downloading offline map files on Wi-Fi (mobile data only if the user turns it on, D83) from this app's GitHub Releases (Settings → Maps, D57, D69). The requests carry no user data (only the file names of the districts chosen); the developer receives nothing, and the IP address GitHub sees is not collected by the developer. So the Data safety answers stay **No**. The privacy policy (23 Dec 2026) describes the map downloads, and that GitHub can see which districts were fetched.
- The Files page (D86) keeps photos, PDFs and videos the user picks in the app's private storage. Nothing is sent anywhere, so Data safety stays **No** for photos, videos and files. Kite asks for no photo or storage permission: it uses the Android photo picker and the file picker (Play's photos and videos permissions policy is met without a declaration). The camera permission was already declared (Cameras screen); the Files page also uses it for Take a photo.
- Connect to family (D71) and Ask Gemini (D64, on phones only) only hand text or files to another app the user picks in Android's share menu, at the user's tap. These are user-initiated transfers, like report export.
- The car link (D157) sends the car's details (including the number plate) from the user's phone to their own car screen over Bluetooth, device to device, after the user chooses the car screen and allows the phone on it. Nothing reaches the developer or a third party, so the Data safety answers stay **No**. The privacy policy describes it.
- Apart from that car link, the only ways data leaves the device are actions the user starts: exporting a report or sharing a health summary through Android's share sheet, and the feedback email the user writes and sends. Google's Data safety guidance exempts transfers based on a specific user-initiated action where the user reasonably expects the data to be shared (found by searching Google's Data safety help page, answer 10787469; please read that page once while you fill in the form).
- Backup (D59): the backup file is saved by the user through the system file picker (a user-initiated action). Android's own backup is on with include rules; that data goes to the user's own Google account through Android, end-to-end encrypted, and the developer never receives it. So the answers stay **No**. Please confirm on the same Google help page while you fill in the form.

## 8. Store listing (Grow → Store presence → Main store listing)

| Field | File | Length |
|---|---|---|
| App name | `listing/title.txt` | 25 / 30 |
| Short description | `listing/short-description.txt` | 78 / 80 |
| Full description | `listing/full-description.txt` | 3959 / 4000 |
| App icon | `graphics/icon-512.png` | 512 × 512, 32-bit PNG |
| Feature graphic | `graphics/feature-1024x500.png` | 1024 × 500, 24-bit PNG |
| Phone screenshots | `screenshots/phone/*.png` | 1080 × 1920 |
| Tablet screenshots (7" and 10") | `screenshots/tablet/*.png` | 1920 × 1080 |

Category: **Auto & Vehicles**. Tags: Car, Navigation (optional). Contact email: tijothomas13@gmail.com (shown publicly; you agreed). Website: leave empty, or use the privacy page.

## 9. Testing, then production

Personal developer accounts must run a **closed test with at least 12 testers opted in for 14 days in a row** before applying for production.
1. Testing → Closed testing → create a track, add a Google Group or an email list of 12 or more people (the helper in India, family, friends).
2. Upload the 0.3.0 `.aab`, add the release notes (`listing/release-notes-0.3.0.txt`, 473 / 500), and roll out. Later test builds: 0.3.1 (code 301, BLE OBD fix), **0.4.0** (code 400, 3D road view on Home; notes `listing/release-notes-0.4.0.txt`), **0.4.1** (code 401, realistic 3D view; notes `listing/release-notes-0.4.1.txt`), **0.4.2** (code 402, OBD status and Settings cards; notes `listing/release-notes-0.4.2.txt`), **0.4.3** (code 403, map downloads from every screen; notes `listing/release-notes-0.4.3.txt`), **0.4.4** (code 404, 3D terrain and maps over mobile data; notes `listing/release-notes-0.4.4.txt`) …
3. The helper in India and the car unit: also on this track, so the closed test doubles as the field test of the Play build.
4. Testers use "Send feedback" in Settings (it opens email to you).
5. After 14 days, Dashboard → Apply for production. Build **1.0.0** with the Release workflow, upload it to Production with `listing/release-notes-1.0.0.txt`. Countries: start with **India**, add others later.

## 9b. "Something went wrong … Check that Google Play is enabled" on the car unit (D78)

This dialog is Google Play's own check, not Kite's (Kite has no licence or Play Integrity code). Play adds it to apps when **automatic protection** is on (Play Console → Test and release → App integrity → Automatic protection; the menu names may differ a little). It checks that Google Play installed the app on a certified device. Car head units are often not Play-certified, or run an old Play Store, so the check fails there even when everything is up to date.

1. Play Console → App integrity → Automatic protection → turn it **off**. It applies to the next release you upload.
2. Upload the next build (0.4.1 or later) to the closed test, so the car unit gets a copy without the check.
3. Meanwhile on the car unit: uninstall Kite from Play and install the APK from the test-build page (https://github.com/tijothomas131989/Kite/releases/tag/test-build). The field-test APK (`app.kite.probe`) can sit next to the Play app; the Play APK from that page replaces it (uninstall the Play copy first, the signatures differ).

## 10. Later releases

Run the Release workflow with the next version (`1.0.1`, `1.1.0`, …). The version code is calculated from it (1.0.1 → 10001), so it always goes up.

## Android TV (D55)

The app now has a TV banner and a TV launcher entry, and does not need a touchscreen. This alone does not put Kite on Google TV. In Play Console, under Advanced settings → Form factors, leave Android TV off until you decide to offer it. Turning it on needs TV screenshots and a separate TV review.
