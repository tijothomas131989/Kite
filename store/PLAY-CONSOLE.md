# Play Console: what to fill in for Kite

Everything here is ready to copy. Files: `store/listing/` (texts), `store/graphics/` (icon, feature graphic), `store/screenshots/` (phone and tablet).
Package: `app.kite.drive` (D44, permanent after the first upload). First build: 0.1.0, versionCode 1.
Privacy policy: https://tijothomas131989.github.io/Kite/privacy.html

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

Until then, run Actions → Play release with signing `unsigned-draft`, and ask Claude to sign the bundle.
If the upload key is ever lost, Play can reset it, because Google holds the real app-signing key (Play App Signing).

## 2. Build the release

GitHub → Actions → **Release** → Run workflow → version `1.0.0`. Or push a tag `v1.0.0`.
Download the artifact `kite-1.0.0-play`. It contains:
- `.aab`: upload this to Play.
- `mapping.txt`: Play usually takes it from the bundle; upload it under App bundle explorer → Downloads if Play asks.
- No native debug symbols: the app has no native code of its own. Play may show a warning about symbols for a Compose library file; you can ignore it.

## 3. Create the app

- App name: **Kite**. Default language: English (India), en-IN. App, Free.
- Accept the declarations. Play App Signing: keep Google's recommended option.

## 4. App content (Policy → App content)

| Section | Answer |
|---|---|
| Privacy policy | https://tijothomas131989.github.io/Kite/privacy.html |
| Ads | **No**, the app has no ads. |
| App access | **All or some functionality is restricted** → add instructions (section 5 below). No login is needed. |
| Content rating | Questionnaire, category **Utility, Productivity, Communication or Other**. Answer **No** to violence, sexual content, language, controlled substances, gambling and user-generated content. Users interact or exchange content: **No**. Shares location with other users: **No**. Digital purchases: **No**. Expected rating: Everyone / 3+. |
| Target audience | **18 and over** only. Not designed for children. |
| News app | No. |
| Government app | **No**. The app links to Parivahan and NPCI pages but is not affiliated with them. The listing says so. |
| Financial features | **None**. An expense list is not a financial service. |
| Health | No health features. |
| Advertising ID | **No**. The app does not use it, and CI checks that no library adds the AD_ID permission. |
| Foreground service | Not used in the Play build, so no declaration is needed. |
| Location permissions / precise location | See section 6. |
| Data safety | See section 7. |

## 5. App access: instructions for the reviewer

Paste this into App access → Add instructions (name: "Demo car"):

> No account or login. The app works fully offline.
> Most screens use live data from a car's OBD-II Bluetooth adapter. To review without a car:
> 1. On first start, tap "Try the demo car first". Or open More → Demo car.
> 2. Dash: the simulated car drives with speed, RPM, coolant and a check-engine lamp.
> 3. Health: two sample fault codes (P0133, P0420) explained, with a verdict.
> 4. Papers and Expenses need no car: add a date or an expense by hand. To test SMS fill-in, paste this into the Expenses SMS box: "Rs.135.00 debited from your FASTag for KL07CD4321 at Paliyekkara Toll Plaza on 10-12-26 12:41. Avl Bal Rs.1,240.50"
> 5. Cameras: shows the cameras the device makes available. A phone shows its own cameras.
> Permissions are all optional. With a real car, forms lock while it moves; the demo car never locks anything. Stop the demo in More → Demo car.

Before you paste: install the release on a phone and check steps 2, 3 and 4 still match exactly what you see. The sample SMS is the one the unit tests use (`ExpensesTest`).

## 6. Precise location declaration

If Play Console asks why the app needs precise location:

> Kite shows the car's speed and measures trip distance from GPS while the dashboard is open. Approximate location (about 1 to 3 km) cannot measure speed or distance. Location is used only while the app is visible, never in the background, is never sent off the device, and is not used for ads.

No background location is requested.

## 7. Data safety form

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Is all user data encrypted in transit? | Not asked when nothing is collected. |
| Do you provide a way for users to request that their data is deleted? | Not asked when nothing is collected. The app has More → Delete all my data anyway. |

Why "No" is correct:
- The app has no third-party SDKs and sends nothing to the developer or anyone else. Data handled only on the device does not count as collected.
- From the first release with map downloads, the Play build has the INTERNET permission for one thing only: downloading offline map files on Wi-Fi from this app's GitHub Release (Settings → Maps, D57). The requests carry no user data (only the file names); the IP address seen by GitHub is not collected by the developer. So the Data safety answers stay **No**. Use the updated privacy policy (17 Dec 2026), which describes the map downloads.
- The only ways data leaves the device are actions the user starts: exporting a report or sharing a health summary through Android's share sheet, and the feedback email the user writes and sends. Google's Data safety guidance exempts transfers based on a specific user-initiated action where the user reasonably expects the data to be shared (found by searching Google's Data safety help page, answer 10787469; please read that page once while you fill in the form).
- Backup (D59): the backup file is saved by the user through the system file picker (a user-initiated action). Android's own backup is on with include rules; that data goes to the user's own Google account through Android, end-to-end encrypted, and the developer never receives it. So the answers stay **No**. Please confirm on the same Google help page while you fill in the form.

## 8. Store listing (Grow → Store presence → Main store listing)

| Field | File | Length |
|---|---|---|
| App name | `listing/title.txt` | 25 / 30 |
| Short description | `listing/short-description.txt` | 79 / 80 |
| Full description | `listing/full-description.txt` | about 2,500 / 4000 |
| App icon | `graphics/icon-512.png` | 512 × 512, 32-bit PNG |
| Feature graphic | `graphics/feature-1024x500.png` | 1024 × 500, 24-bit PNG |
| Phone screenshots | `screenshots/phone/*.png` | 1080 × 1920 |
| Tablet screenshots (7" and 10") | `screenshots/tablet/*.png` | 1920 × 1080 |

Category: **Auto & Vehicles**. Contact email: tijothomas13@gmail.com (shown publicly; you agreed). Website: leave empty, or use the privacy page.

## 9. Testing, then production

Personal developer accounts must run a **closed test with at least 12 testers opted in for 14 days in a row** before applying for production.
1. Testing → Closed testing → create a track, add a Google Group or an email list of 12 or more people (the helper in India, family, friends).
2. Upload the `.aab`, add the release notes (`listing/release-notes-1.0.0.txt`, 500 characters at most), and roll out.
3. Testers use "Send feedback" in More (it opens email to you).
4. After 14 days, Dashboard → Apply for production. Countries: start with **India**, add others later.

## 10. Later releases

Run the Release workflow with the next version (`1.0.1`, `1.1.0`, …). The version code is calculated from it (1.0.1 → 10001), so it always goes up.

## Android TV (D55)

The app now has a TV banner and a TV launcher entry, and does not need a touchscreen. This alone does not put Kite on Google TV. In Play Console, under Advanced settings → Form factors, leave Android TV off until you decide to offer it. Turning it on needs TV screenshots and a separate TV review.
