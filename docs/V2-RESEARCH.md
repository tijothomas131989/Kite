# Kite v2: research notes (14–15 Dec 2026)

Research behind `docs/V2-PLAN.md`. The plan there is the one to follow; this file keeps the findings and sources.
It covers the 10 requests from the owner, one by one.

## The short answer

- **8 of the 10 can be done and keep Kite offline.** That keeps the "no data collected" Play answer and the current privacy policy.
- **2 cannot be done the way they were asked:**
  - **"AI from the user's Google plan after Google sign-in."** Google does not offer this to apps like Kite. Only Google AI Ultra can be linked to other apps, and only to a short list of approved coding tools.
  - **"Fetch challan, PUC, insurance and FASTag from the official sites every day."** There is no public API for any of them. Private access needs government approval and has reportedly been closed. Scraping them is against their terms and risky on Play.
- For both there is a workable alternative that gives the user most of the value (sections 2 and 9).

## Phases

| Phase | What | Rules change? |
|---|---|---|
| **A** (next) | Name "Kite" everywhere, Settings header, in-app privacy policy, link fixes, 4 am reminders, backup and restore (file and Android backup), profile with offline lists, car catalogue v1, RTO list and plate check, "Ask Gemini" handoff | No |
| **B** | Photo of DL, RC or FASTag to fields (on-device text reading), import of DigiLocker/mParivahan PDFs, bigger car catalogue | No (one licence check) |
| **C** (only if the owner says yes) | AI answers inside the app (Firebase AI Logic), Google sign-in, Drive backup | **Yes**: INTERNET permission, rules 1 and 2, privacy policy, Data safety, paid Google project |

My recommendation: do A and B, ship them, and only then decide on C.

---

## 1. App name "Kite" everywhere

**Verdict:** easy. Phase A. Size: S.

- Play build is already "Kite".
- The field-test build is "Kite Probe". Change its name to "Kite" too, and change "Probe" in screen text to plain words ("Device checks").
- Keep the two package ids (`in.kite.app`, `app.kite.probe`) so both can be installed together. Different icons tell them apart.
- Remove the old Kite logo PNG with Suzuki marks from the field-test build and use the new gauge icon. This is safer for anything the helper shares.

## 2. Google sign-in and Gemini AI with no API key

**What was asked:** sign in with Google, then use the user's own Gemini plan and the newest model, with no key in the APK.

**What the research found:**

- Google AI Studio lets **only Google AI Ultra** subscribers connect their plan to other apps, and only to an allow-list of coding agents. AI Pro and AI Plus are not supported. Kite cannot join that list.
- Consumer Gemini CLI sign-in for Pro/Ultra ended in June 2026. Re-using those tokens in other apps got accounts suspended.
- So **"Google sign-in = Gemini by the user's plan" does not exist for a car app.** Sign-in alone gives no AI access.

**Real options:**

| Option | Who pays | Internet in Kite | Key in APK | Works on budget tablet |
|---|---|---|---|---|
| **a. "Ask Gemini" handoff** (recommended, Phase A) | User's own Gemini plan, free or paid | No | No | Yes |
| b. Firebase AI Logic (Phase C) | Owner (pay per use) | Yes | Only the Firebase config id, which is public by design and locked with App Check | Yes |
| c. Gemini Nano on the device | Free | No | No | **No**: only some flagship phones |

**How (a) works:**

1. Kite builds a precise prompt that asks for JSON, for example the car specs for "Maruti Suzuki Swift VXi 2024".
2. Tap **Ask Gemini**. Kite sends the text to the Gemini app if it is installed, otherwise to the share sheet, and also copies it.
3. The user copies Gemini's answer and taps **Paste answer**.
4. Kite checks the JSON (sensible ranges), fills the fields and marks them "from AI, please check".

It uses whatever plan and newest model the user has in Gemini, with no key and no INTERNET permission. It also works with any other AI app.

Field test needed: does the Gemini app accept shared text as a prompt? If not, the fallback is copy plus open Gemini.

**Cross-check: can Firebase do sign-in plus AI? (asked 14 Dec 2026)**

Yes, technically. But the bill goes to the owner, never to the user's Google plan.

- **Firebase Authentication:** "Sign in with Google" works.
- **Firebase AI Logic:** the app calls Gemini directly, with no secret key and no server of our own.
- **Who pays:**
  - Every request is billed to the owner's Firebase project.
  - On the free Spark plan there are limited models and quotas.
  - Once billing is linked, all use is pay-as-you-go.
  - Google AI Pro or Ultra subscriptions are not used.
- **What sign-in adds:** each user gets a rate limit (default 100 requests per minute per user), and anonymous misuse of the owner's bill is blocked.
- **Gemini API sign-in (OAuth) instead of a key:** developers report it is still billed to the app's project, not the user's. "Bill each user's own project" is an open, unanswered question on Google's forum.
- **"Based on user plan" can still mean Kite's own plans:**
  - Free: a few AI questions a day.
  - Kite Plus (Google Play subscription): more.
  - Counting each user's questions needs a small Firebase backend (Firestore or a Cloud Function).
- **"Latest model":** Google's `gemini-flash-latest` alias always points to the newest Flash model, with 2 weeks' email notice before it changes. No app update is needed.

So "Google sign-in + Firebase" = "AI paid by the owner, shared fairly among signed-in users". It is not "AI from the user's plan".

**If (b) is chosen later:**

- Add the INTERNET permission.
- Rewrite the privacy policy and the Data safety answers ("data shared with Google for AI").
- Set a monthly budget cap.
- Use a paid tier, because on the free tier Google may use prompts to improve its products (outside the EEA and UK).
- Google sign-in is **not** needed for this. App Check is enough.

## 3. Backup and restore (cloud and offline)

**Verdict:** possible without the INTERNET permission. Phase A. Size: M.

1. **Back up to a file**
   - Kite writes one `kite-backup-<date>.zip`: settings, profile, cars, papers, expenses, reminders and photos.
   - It can have an optional password (AES-GCM from Android's own crypto, no new library).
   - The user picks where to save it with the system file picker. That can be the phone, a USB stick, **Google Drive**, OneDrive and so on.
   - The Drive app does the upload, so Kite still needs no INTERNET permission and no sign-in. **This is the "cloud backup".**
2. **Restore from a file** with the same picker, plus a preview ("3 cars, 12 papers, 140 expenses, made 2 Dec") and a confirm step.
3. **Android automatic backup**
   - Turn on `allowBackup` with rules that leave out logs, camera clips and reports.
   - Android backs up to the user's own Google account, encrypted end to end on Android 9+ with a screen lock, up to 25 MB.
   - A new phone restores it on its own.
   - The system does the transfer, so Kite needs no INTERNET permission.
   - Test with `bmgr` in CI.
4. **Reminder** in Settings: "Last backup: 12 days ago."

A Drive "hidden app folder" backup with Google sign-in is possible (non-sensitive `drive.appdata` scope). It needs INTERNET, so it belongs to Phase C and adds little over item 1.

## 4 and 6. Smarter car settings

**Verdict:** possible, with an **offline car catalogue** shipped in the app. Phase A (top brands), Phase B (more). Size: L, mostly data work.

**Why not fetch the lists from AI each time:**

- AI makes up models and numbers.
- It needs internet.
- The list hardly changes, so a checked list in the app is faster, free and correct.

**Flow:**

1. **Make**
   - A list of brands sold in India with logos as text only (no trademarks drawn), plus "Other, type it".
   - Brands are the same in every state, so the state from the profile is used for the RTO list, not for brands.
2. **Model:** short names only (Swift, Nexon, Creta).
3. **Variant:** a dropdown (LXi, VXi, ZXi+, …), plus fuel and gearbox.
4. **Year.**
5. **Colour:** the official colours for that model, plus "Other".
6. **Number plate**
   - Pick the RTO from the state list, for example "Kottayam: KL 05", "Pala: KL 35".
   - Then type the rest.
   - Kite checks the format, including the new BH series.
7. **Auto-fill from the catalogue**, which the user can edit:
   - Length, width, height, wheelbase and ground clearance. These are needed later for the 360° camera.
   - Kerb weight, fuel tank size, engine cc and power.
   - Claimed mileage, engine oil grade and amount, and tyre size and pressure.

**What cannot be auto-filled, honestly:**

- **Odometer.** The user types it. A few new cars report it over OBD; Kite will read it where it can.
- **Redline.** Brochures rarely give it. Kite learns the highest RPM it sees over OBD, and the user can type it.

**Fault codes for one model:**

- Kite already reads stored codes (Mode 03).
- Generic codes (P0xxx and so on) have public meanings, and Kite shows them.
- Maker codes (P1xxx) have no open list. Kite will show "maker-specific code, ask the service centre", and offer "Ask Gemini" with the car model in the prompt.
- Reading body and ABS codes needs other, deeper commands, which break the read-only rule. So they stay out.

**Catalogue data source:**

- No open-licence dataset of Indian car specs exists. The Kaggle sets have unclear licences, and the commercial sites forbid copying.
- So I build `cars-in.json` by hand from the makers' own brochures and spec pages. Facts like length and tank size are not copyrighted. Each entry records its source and date.
- Start with the top 15 brands and about 100 models (most cars on Indian roads).
- "Ask Gemini" fills the gaps for anything missing, marked "check".

## 5. User profile

**Verdict:** possible, all offline. Phase A. Size: M.

**Fields:**

- Photo, from the system photo picker, which needs no permission.
- Full name, phone and email.
- Country, state, district, city and PIN code.
- Optional: blood group and emergency contact, useful in a car app.

**Data sources (no AI needed):**

| Need | Source | Licence |
|---|---|---|
| All countries | Unicode CLDR / ISO 3166 | Unicode licence (permissive) |
| States of every country | CLDR subdivisions (ISO 3166-2) | Unicode licence |
| Districts of India | India Post "All India Pincode Directory" on data.gov.in | GODL-India (free, with credit) |
| PIN → district and state | Same directory, about 19,000 PIN codes, about 150 KB compressed | GODL-India |

**Behaviour:**

- Type a PIN and Kite fills the country, state and district.
- Or pick each from dropdowns.
- Districts for other countries can come later.

**Privacy:**

- The profile stays on the device and in the user's own backups.
- Data safety stays "no data collected", because nothing leaves the device through Kite.

## 7. Settings header

**Verdict:** easy. Phase A. Size: S.

- Show the icon and "Kite", centred.
- Remove the "Version 0.2.0 commit…" line from the top.
- Move the version to a small "About" row at the bottom, which the helper needs for field reports.

## 8. Privacy policy inside the app

**Verdict:** easy. Phase A. Size: S.

- Show the policy as a normal screen in the app, which works offline.
- Play still needs the web link for the store listing, so `docs/privacy.html` stays.
- A CI check makes sure both copies carry the same date, so they never drift apart.

## 9. Official sites (challan, PUC, insurance, FASTag) and daily alerts

**Why the links "don't work":**

- The owner tested from Montenegro. Many Indian government sites block foreign visitors, but I found no source that confirms it for Parivahan.
- The PUC address in the app (`puc.parivahan.gov.in/puc/`) may also be out of date.
- **Action:** the helper in India opens each link on the tablet and reports which load. I fix the list. Where an official app is better (mParivahan, DigiLocker), Kite offers to open the app or its Play page.

**Why Kite cannot fetch the data:**

- **Vahan / e-Challan:** no public API. Private access needs MoRTH approval and owner Aadhaar-OTP consent, and per an IFF report it was stopped for private firms from Oct 2026.
- **DigiLocker:** the APIs are for registered organisations only, with a committee review, an official domain and a server in India.
- **Scraping:** the sites use CAPTCHA and OTP. Scraping breaks their terms, needs INTERNET, and could get Kite removed from Play.
- **Paid aggregators:** a grey market. They would send the user's car number to a third party. Not recommended.

**What Kite will do instead (Phase A):**

1. **Daily check at about 4 am**
   - Kite already has a daily reminder at 9 am; this changes the time and adds the alerts below.
   - It uses inexact alarms, so no special permission is needed.
   - Alerts go out 30, 7 and 1 days before each paper expires (PUC, insurance, RC, licence, service).
   - The notification opens the right paper.
2. **Monthly "Check challans" reminder**
   - It opens the e-Challan site with the car number already copied, so the user just pastes it.
   - Every "check" button works the same way.
3. **Update a paper**
   - When the user renews, they share the new PDF from DigiLocker or mParivahan to Kite (Phase B).
   - Or they take a photo (section 10).
   - Kite reads the dates and updates the reminder.

## 10. Photo of DL, RC or FASTag to fields

**Verdict:** possible, on the device. Phase B. Size: M.

**Steps:**

1. Take a photo or pick one.
2. On-device text reading.
3. Kite finds the fields with patterns:
   - DL number like `KL05 20190012345`.
   - Registration number, chassis and engine numbers, and the dates.
   - The FASTag ID or barcode.
4. The user checks each field and saves.

The photo is kept only if the user wants it.

**Engine choice, which needs the licence-check skill:**

- **Google ML Kit text recognition, bundled model**
  - Best accuracy, works offline, free.
  - Google terms, not open source.
  - It tries to send usage stats when online, but Kite has no INTERNET permission, so it cannot. CI already fails if any library adds INTERNET.
  - The barcode reader is in the same family.
- **Tesseract** (Apache-2.0): fully open source, but weaker on phone photos.
- I will run the licence check and record the choice before adding either.

**Privacy:** ID documents never leave the device. They go into the user's backup only if the user chooses.

---

## What does not change

- No INTERNET permission, no accounts, no analytics, in Phases A and B.
- OBD stays read-only.
- Nothing needs the driver while moving. The profile, car setup and scanning are for a parked car.
- Every new data file goes into `docs/LICENCES-AND-LEGAL.md` before use.

## Update 14 Dec 2026: internet only for setup AI and maps

**Owner's direction:**
- AI is needed only once, at first setup, to fill in the profile and car details. The user should not have to type everything.
- Internet is also needed to download offline maps.
- Everything else stays offline: OCR, remembered roads and so on.
- Official-site fetching is dropped.

### The best AI is AI at build time, not on the phone

- Car specs, colours, RTO codes, states and districts are the **same for every user**. A Swift VXi 2024 is 3,860 mm long for everyone.
- So the catalogue is generated with AI **once, during development**, checked against the makers' brochures, and shipped inside the app as `cars-in.json`.
- **What the user does:** picks from dropdowns: make → model → variant → year → colour → RTO. Every spec field fills itself, offline, instantly, with no quota, no cost and no wrong guesses.
- **Updates** come with app updates, or as a small "data pack" download (the same mechanism as maps).
- Profile lists come from official open data (CLDR, India Post PIN directory). AI is not needed for them at all.

Live AI is then only a **fallback for the rare car that is not in the catalogue**: about 1 request for some users, once.

### Live AI fallback: provider comparison

| Provider | Free quota | Key in APK? | Extra server? | Notes |
|---|---|---|---|---|
| **Firebase AI Logic + Gemini Flash-Lite** (pick) | Free Spark plan, shared by **all** users of the project; reported about 500 requests/day on Flash-Lite, about 20 on Flash (not published by Google; they vary) | No: Firebase config only, locked by App Check | No | Free-tier prompts may be used by Google to improve products, so we send only "make, model, variant, year", never personal data. Google calls the free tier "to get started". Link billing with a budget cap if it grows. |
| Cloudflare Workers AI | 10,000 "neurons"/day, then the request fails | No (key stays in the Worker) | Yes, a small Worker | Open models (for example gpt-oss) know less about Indian car variants |
| Groq / OpenRouter free models | Groq varies by model; OpenRouter 50/day | Yes, or a proxy | Proxy needed | A key in the APK can be stolen, so not suitable |
| "Ask Gemini" handoff | The user's own plan | No | No | Always kept as the last fallback; also works offline-first |

**Decision proposed:**
- Firebase AI Logic on the free Spark plan, with the Flash-Lite `-latest` alias.
- App Check with Play Integrity.
- A client-side limit of 5 AI fills per device per day.
- If the shared quota runs out, Kite shows "AI busy, try later, or Ask Gemini".
- **No Google sign-in.**
  - Firebase anonymous auth is enough to identify the app install.
  - Backup to Drive already works through the file picker.
  - With no account, the Play account-deletion rules do not apply, and nothing ties the user to us.

### Offline maps

- **Do not use the OpenStreetMap servers.** The OSM tile policy forbids "download area for offline use" from tile.openstreetmap.org, and its vector tile service forbids bulk download too.
- **Use Protomaps** (code BSD-3, map data ODbL):
  1. A monthly CI job takes the daily Protomaps world build.
  2. It cuts one `.pmtiles` file per Indian state (and later per country) with `pmtiles extract`, capped at a sensible zoom.
  3. It publishes the files as **GitHub Releases** assets on the Kite repo. GitHub sets no bandwidth limit for release downloads; each file must be under 2 GiB.
- **In the app:**
  - "Download Kerala map (≈ N MB)" over Wi-Fi.
  - The map is drawn with **MapLibre Native** (BSD-2).
  - The download resumes if cut, and its checksum is verified.
- **Remembered roads, trips and OCR** all stay on the device.
- **Must do:**
  - Show "© OpenStreetMap contributors" on the map (ODbL).
  - Licence-check MapLibre Native and confirm that it reads `.pmtiles` offline on Android.
  - Measure the per-state file sizes.
- **Risk:** India requires maps to show its official borders. Mitigation: road map only, at the state level, with no international borders drawn. Check this before release.

### What changes in the rules (D45, needs the owner's yes)

- **Rule 1 becomes:** "Offline by default. The Play build may use the internet for exactly two things: (1) downloading map and data packs from Kite's GitHub Releases, (2) the setup AI fallback through Firebase AI Logic. Nothing else. Still no analytics, crash reporting, ads or remote config."
  - CI checks that INTERNET appears only in the Play build.
  - Firebase is added **without** Analytics or Crashlytics, and CI checks that too.
- **Rule 2 stays:** no user accounts. Anonymous app identity only.
- **Updated by hand:**
  - Privacy policy: the AI request content (car model only), map downloads (GitHub sees the IP address), App Check.
  - Data safety: some data shared with Google for the AI fallback.
  - `CLAUDE.md` (R0-only note and rule 1).

### New phase order

| Phase | What |
|---|---|
| **A** | Offline items from sections 1, 3, 5, 7, 8 and 9, plus the car catalogue v1 (top 15 brands, generated and checked at build time) and "Ask Gemini" |
| **B** | OCR of DL, RC and FASTag; PDF import; full catalogue (all brands) |
| **C** (after D45 yes) | Offline map download (Protomaps + MapLibre) and the Firebase AI fallback for unknown cars |

## Phase C checklist (only if approved)

1. The owner's decision recorded in `docs/DECISIONS.md`. It replaces rules 1 and 2 for the Play build.
2. A Firebase project, a billing account with a budget alert, and App Check with Play Integrity.
3. Add INTERNET to the Play build only. The field-test build stays offline.
4. Rewrite `docs/privacy.html`: what goes to Google (AI prompts, the Drive backup) and why.
5. New Data safety answers: data shared with a service provider, encrypted in transit, can be deleted.
6. If sign-in creates an "account" in Play's sense, add an in-app "delete my account" path.
7. Model name: use Google's "latest" alias, so new models arrive without an app update. No remote config.

## Sources

- Google plan in other apps: https://aistudio.google.com/docs/google-ai-plan-in-other-apps
- Gemini API terms (free vs paid data use): https://ai.google.dev/gemini/terms
- Firebase AI Logic pricing: https://firebase.google.com/docs/ai-logic/pricing
- Gemini Nano / ML Kit GenAI devices: https://developers.google.com/ml-kit/genai
- Android Auto Backup: https://developer.android.com/identity/data/autobackup
- Drive app data scope: https://developers.google.com/workspace/drive/api/guides/api-specific-auth
- Android share intents: https://developer.android.com/training/sharing/send
- Play account deletion rules: https://support.google.com/googleplay/android-developer/answer/13327111
- India Post PIN directory: https://www.data.gov.in/ (resource "All India Pincode Directory")
- Unicode CLDR: https://cldr.unicode.org/
- Parivahan data sharing policy: https://parivahan.gov.in/ (data-sharing-policy PDF)
- IFF on Vahan data sharing: https://internetfreedom.in/
- Gemini free tier limits (third-party readings): https://www.aifreeapi.com/en/posts/gemini-api-rate-limits-per-tier
- Gemini "-latest" alias: https://ai.google.dev/gemini-api/docs/generate-content/latest-model
- Firebase AI Logic FAQ (shared free quota): https://firebase.google.com/docs/ai-logic/faq-and-troubleshooting
- Cloudflare Workers AI pricing: https://developers.cloudflare.com/workers-ai/platform/pricing/
- Free LLM API comparison: https://openrouter.ai/blog/tutorials/free-llm-apis-compared/
- OSM tile usage policy: https://operations.osmfoundation.org/policies/tiles/
- Protomaps downloads and licence: https://docs.protomaps.com/basemaps/downloads
- GitHub release limits: https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases
