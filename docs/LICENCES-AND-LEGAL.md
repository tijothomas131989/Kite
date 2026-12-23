# Licences and legal notes

Working notes, not legal advice. Have a lawyer in India confirm before any public launch.

## Models

| Model | Licence | Commercial use | Status |
|-------|---------|----------------|--------|
| Depth Anything V2 **Small** | Apache-2.0 | Yes | Allowed |
| Depth Anything V2 Base, Large, Giant | CC-BY-NC-4.0 | No | **Forbidden** |
| Lite-Mono (depth) | Not checked | ? | Check the repository licence before use |
| OCR / sign reading (candidates: PaddleOCR, Google ML Kit text recognition, Tesseract) | Not checked | ? | Check the licence and the model-file licence separately before use |

A model can have a different licence for its code and its weights. Check both, and record the source URL and date.

## Maps (free, offline-capable)

- **Map data:** OpenStreetMap. Free to use. The data licence (ODbL) requires visible credit: "© OpenStreetMap contributors".
- **Tiles for offline use:** Protomaps basemap in PMTiles format. A region can be cut out with the PMTiles tool and stored on the device. Protomaps says its code is BSD-3 and its map design is CC0, and that the tilesets are ODbL with OSM credit. Its tiles are not for routing or search.
- **Tiles served online (when a phone is connected):** OpenFreeMap. Free, no key. Credit required: "OpenFreeMap © OpenMapTiles Data from OpenStreetMap". MapLibre adds it automatically.
- **Map drawing:** MapLibre Native (open source).
- **Routing:** Valhalla (open source) with OSM data, or a similar open engine. Pick it at R6, not before.
- **Avoid:** Google Maps, Mapbox, and similar services with keys, fees or tile-download limits.

The Probe uses no maps.

## India: DPDP Act 2023 and the 2025 Rules

- The Rules were notified in November 2025 with a phased start. Some institutional parts started on 13 November 2025. The Consent Manager part starts 13 November 2026. Most duties (notice, consent, security, breach reports, erasure, children's data) start on **13 May 2027**.
- Faces, number plates and location tracks in recordings can be personal data. Treat them that way from day one.
- Design stance: data stays on the user's device. Nothing is sent to us. Exports are made by the user. This keeps our own duties small, but it changes when we add family sharing or Google backup, so re-check then.
- Children under 18 need verifiable parental consent under the Rules. Family features must handle this.
- To check with a lawyer: whether a personal, private recording by the owner of a car counts as a personal or domestic use; what rules apply when a clip is shared with someone else; any rules on dash cameras and number plates.

## Dependency register

Add one row for every library, model or asset before using it.

| Name | Version | Licence | Source URL | Checked on | OK to ship? |
|------|---------|---------|------------|------------|-------------|
| Kotlin standard library (`org.jetbrains.kotlin:kotlin-stdlib`) | 2.0.21 | Apache-2.0 | repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.pom | 2026-12-10 | Yes |
| AndroidX Activity Compose (`androidx.activity:activity-compose`) | 1.9.3 | Apache-2.0 (POM, CI licence report) | maven.google.com, group `androidx.activity` | 2026-12-10 | Yes |
| Jetpack Compose BOM: `ui`, `material3` (`androidx.compose:compose-bom`) | 2024.12.01 | Apache-2.0 (POM, CI licence report) | maven.google.com, group `androidx.compose` | 2026-12-10 | Yes |
| kotlinx-serialization JSON (`org.jetbrains.kotlinx:kotlinx-serialization-json`) | 1.7.3 | Apache-2.0 | repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json/1.7.3/kotlinx-serialization-json-1.7.3.pom | 2026-12-10 | Yes |
| kotlinx-coroutines Android (`org.jetbrains.kotlinx:kotlinx-coroutines-android`) | 1.8.1 | Apache-2.0 | repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-android/1.8.1/kotlinx-coroutines-android-1.8.1.pom | 2026-12-10 | Yes |
| AndroidX Lifecycle ViewModel Compose (`androidx.lifecycle:lifecycle-viewmodel-compose`), ViewModels for the clean-architecture screens (D48) | 2.8.7 | Apache-2.0 (POM; androidx/androidx LICENSE.txt) | maven.google.com/androidx/lifecycle/lifecycle-viewmodel-compose/2.8.7/lifecycle-viewmodel-compose-2.8.7.pom | 2026-12-16 | Yes |
| kotlinx-coroutines-test (`org.jetbrains.kotlinx:kotlinx-coroutines-test`), unit tests only | 1.8.1 | Apache-2.0 (POM; Kotlin/kotlinx.coroutines LICENSE.txt) | repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-test/1.8.1/kotlinx-coroutines-test-1.8.1.pom | 2026-12-16 | Not shipped (tests only) |
| AndroidX Core (`androidx.core:core`), used directly for `FileProvider` (report sharing). Already in the APK through Activity; no new library | from Activity 1.9.3 | Apache-2.0 (POM, CI licence report) | maven.google.com, group `androidx.core` | 2026-12-10 | Yes |
| Material icons core (`androidx.compose.material:material-icons-core`), for the bottom bar and app bar. Already in the APK through Material 3; now declared directly. Three more icon shapes (palette, car, Bluetooth) copied as path data from Google's Material Design icons, same licence | 1.7.6 (from the Compose BOM) | Apache-2.0 (POM, CI licence report) | maven.google.com, group `androidx.compose.material`; github.com/google/material-design-icons | 2026-12-11 | Yes |
| Old Kite logo (`docs/brand/kite-logo-transparent.png`), supplied by the owner | 2026-12-10 | Owner's own image; no third-party licence | Owner, in chat | 2026-12-10 | **No longer shipped** (removed from the field-test build in D46). It shows the Suzuki badge and "WAGONR" (Suzuki trademarks); kept in `docs/brand` only as history |
| Owner's 360° car footage (`dev-assets/footage/360-quad-19s.mp4`, D86) | 2026-12-23 | Owner's own recording from their car; no third-party licence. Shows a public lane, house walls and parked cars; check for readable number plates before any public use | Owner, in chat, 23 Dec 2026 | 2026-12-23 | **Never shipped**: development and tests only, outside the app's source sets; CI fails if a video is in an APK or AAB. Do not publish it outside this repository |
| Kite app icon art (`store/graphics/source/kite-art.png`) and everything made from it by `tools/make_icons.py`: launcher layers (`ic_launcher_foreground*.webp`), `app_logo.webp`, `store/graphics/icon-512.png`, `tv-banner-320x180.png`, `feature-1024x500.png` | 2026-12-16 | Owner-supplied art, second version ("190054", sent 16 Dec 2026, replaces the first). The owner confirms the rights. If it was made with an AI image tool, the owner keeps that tool's terms on file. Small badges on the car's tailgate painted out and the black corners filled with the icon blue by Claude (D46). The one-colour K-road vectors (`ic_launcher_monochrome.xml`, `ic_stat_app.xml`) are own work. Banner and feature-graphic text use DejaVu Sans (Bitstream Vera / DejaVu licence: free use, rendered to PNG, no font file shipped) | Owner, in chat, 16 Dec 2026 | 2026-12-16 | Yes, both builds |
| Apache License 2.0 text (`res/raw/apache_2_0.txt`), shown on the Licences screen | 2.0 | The licence text itself (copying it verbatim is allowed) | raw.githubusercontent.com/Kotlin/kotlinx.serialization/master/LICENSE.txt | 2026-12-13 | Yes |
| Fault-code explanations (`core/VehicleHealth.kt`), about 60 codes | 2026-12-11 | Kite's own wording. The code numbers and their system groups follow SAE J2012 / ISO 15031-6 (facts, not copied text); no database or list was copied | Written in-house | 2026-12-11 | Yes |
| JUnit 4 (`junit:junit`), unit tests only | 4.13.2 | EPL-1.0 | repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom | 2026-12-10 | Not shipped (test only) |
| Android Gradle Plugin 8.13.0, Kotlin Gradle plugins, Gradle 8.13 | see `gradle/libs.versions.toml` | Apache-2.0 | build tools, not in the APK | 2026-12-13 | Not shipped (build only) |
| Android Emulator Runner GitHub Action (`reactivecircus/android-emulator-runner@v2`), store screenshots in CI | v2 | Apache-2.0 | github.com/ReactiveCircus/android-emulator-runner (LICENSE) | 2026-12-13 | Not shipped (CI only) |
| Pillow (`pillow`, PyPI), fits CI screenshots to Play sizes | latest | MIT-CMU (HPND) | github.com/python-pillow/Pillow (LICENSE) | 2026-12-13 | Not shipped (CI only) |
| OpenStreetMap data (roads, buildings, water, land use, places) in Kite's map files (the built-in `app/src/builtinMap/assets/maps/*.kmap` and the download tiles on the GitHub Release `maps`, made by `tools/map/build_pack.py` and `build_tiles.py`) | Overpass extract, date in each file | ODbL 1.0. Duties: show "© OpenStreetMap contributors" on the map (corner credit, tap for the licence lines), make clear the data is under ODbL (Licences screen and the map page link openstreetmap.org/copyright), and offer the derived map files under ODbL (in the APK and on the public GitHub Release, whose notes say they are offered under ODbL; the tools that make them are in this repo) | github.com/openstreetmap/openstreetmap-website `config/locales/en.yml` (the text of openstreetmap.org/copyright) | 2026-12-17 | Yes, with the credit (D56) |
| Copernicus DEM GLO-30 Public (ground height and hill shading in the map files) | 2021 release, AWS bucket `copernicus-dem-30m` | "Licence for Copernicus DEM instance COP-DEM-GLO-30-F Global 30m Full, Free & Open": grants "(a) reproduction; (b) distribution; (c) communication to the General Public; (d) adaptation, modification and combination with other data", free of charge, no non-commercial limit (the separate GLO-30-R licence, which is non-commercial, is for the restricted instance, not the public one). Obligations: for adapted data the notice "produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved"; the sentence "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30" in the notice; and later users bound by the same. Kite puts both in every map file with ground height, on the map credit (tap ⓘ) and on the Licences screen | dataspace.copernicus.eu `copernicus_contributing_mission_data_access_v2_cop_dem_licenses.pdf` (read by the CI "Map pack" job, 17 Dec 2026); github.com/awslabs/open-data-registry `datasets/copernicus-dem.yaml` | 2026-12-17 | Yes, with the notices (D56) |
| tifffile, imagecodecs, numpy, pypdf (PyPI), read the DEM and the licence PDF in the CI map job | 2026.12.12, 2026.11.11, 2.5.5, 7.4.0 | BSD-3-Clause (numpy: BSD-3-Clause and other permissive licences) | pypi.org JSON metadata | 2026-12-17 | Not shipped (CI only) |
| Copernicus Sentinel-2 L2A (satellite pictures, downloaded map layer `.sat.webp`, MAP-PLAN M4) | Scenes Dec 2023 – Mar 2025, AWS open-data copy, bucket `sentinel-cogs` (Element 84) | Sentinel Data Legal Notice: "free, full and open" access; reproduction, distribution, adaptation and commercial use allowed. Obligation: the notice "Contains modified Copernicus Sentinel data [years]" on derived products. Kite shows it on the map (ⓘ) and the Licences screen | github.com/awslabs/open-data-registry `datasets/sentinel-2-l2a-cogs.yaml` (links the Legal Notice) | 2026-12-17 | Yes, with the notice |
| ESA WorldCover 10 m 2021 v200 (land cover, downloaded map layer `.klc`, MAP-PLAN M4) | v200, bucket `esa-worldcover` | CC BY 4.0. Attribution: "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium" | github.com/awslabs/open-data-registry `datasets/esa-worldcover.yaml` ("CC-BY 4.0"); esa-worldcover.s3.amazonaws.com/readme.html (attribution text) | 2026-12-17 | Yes, with the credit |
| Unicode CLDR 49 (country and state names, `assets/places`, plan 4.3) | npm `cldr-core` and `cldr-localenames-full` 49.0.0; `common/subdivisions/en.xml` at tag `release-49` | Unicode License v3 (Unicode-3.0, OSI approved, permissive; keep the copyright notice) | `LICENSE` in the npm packages; github.com/unicode-org/cldr | 2026-12-17 | Yes, credit on the Licences screen |
| India Post All India Pincode Directory (PIN to district, plan 4.3) | data.gov.in, Department of Posts | Government Open Data License - India (GODL), credit required | Licence confirmed on the source page ("Government Open Data License-India"): www.data.gov.in/resource/all-india-pincode-directory-till-last-month, Department of Posts (CEPT Bengaluru), data till 2026-05-24, CSV 23.8 MB, resource 5c2f62fe-5afa-4119-a499-fec9d604d5bd. **File not added yet**: the direct file answers 403 without the site's download step, and the API needs a personal data.gov.in key. Third-party npm copies were not used (their source and licence are not stated). | 2026-12-17 | Yes once fetched, with the credit |
| Kite car catalogue and RTO list (`assets/cars`, `assets/places/in-districts-rto.tsv`, plan 4.3–4.5, D63) | Owner's `india_vehicles_master.sqlite` and `india_states_districts_rto.sqlite`, 17 Dec 2026, kept unchanged in `tools/data/sources/` (sha256 in `assets/cars/cars.json`) | Kite's own data: made by the owner with Google Gemini and supplied for this project. Google's terms leave generated output to the user. Content is facts (sizes, engine figures, office codes), no copied text or pictures. Cars the owner adds later with "Ask Gemini" stay on the device and are not shipped. Brand and model names are used only to name cars | The owner (upload in the Claude Code session, D63); analysis in `docs/CAR-DATA.md` | 2026-12-17 | Yes, as the project's own data. If any part turns out to be copied from a third-party site or database, remove that part |
| pyosmium (`osmium`, PyPI) and shapely (PyPI), read the OpenStreetMap extract and the district boundaries in the CI job `map-india.yml` (D69) | 4.4.0, 2.2.0 | BSD-2-Clause, BSD-3-Clause | pypi.org JSON metadata | 2026-12-18 | Not shipped (CI only) |
| osmium-tool (Ubuntu package), cuts each state's box out of the India extract in CI (D69) | Ubuntu 24.04 package | GPL-3.0. Used as a program on the CI machine only; nothing of it is copied into Kite or its map files, so Kite's own licence is not affected | packages.ubuntu.com `osmium-tool` copyright file | 2026-12-18 | Not shipped (CI only) |
| Geofabrik extract of OpenStreetMap for India (`india-latest.osm.pbf`), the source of the all-India district maps (D69) | monthly; data date in each map file and in `catalog.json` | Same data as OpenStreetMap: ODbL 1.0, with the same duties as the OpenStreetMap row above. Geofabrik asks for no extra terms for the free extracts | download.geofabrik.de (licence note on each region page). Fallback when Geofabrik cannot be reached: the same OpenStreetMap extract from OpenStreetMap France, download.openstreetmap.fr/extracts (ODbL, no extra terms) | 2026-12-19 | Yes, inside the map files (ODbL, with the credit) |
| rasterio, pyproj, Pillow (PyPI), read and write the pictures in the CI map job | 1.5.2 (bundles GDAL 3.12, MIT), 3.8.0, 13.0.0 | BSD-3-Clause, MIT, MIT-CMU (HPND) | pypi.org JSON metadata | 2026-12-17 | Not shipped (CI only) |
| miniz_oxide (Rust crate, inflate for `.kmap` files in the Rust core `core/`, D58) | 0.8.9 | MIT OR Zlib OR Apache-2.0 (Kite uses it under MIT or Apache-2.0) | github.com/Frommi/miniz_oxide `miniz_oxide/Cargo.toml` and crates.io metadata | 2026-12-17 | Yes |
| adler2 (Rust crate, pulled in by miniz_oxide) | 2.0.1 | 0BSD OR MIT OR Apache-2.0 | github.com/oyvindln/adler2 `Cargo.toml` and crates.io metadata | 2026-12-17 | Yes |
| cargo-ndk (builds the Rust core for Android in the CI job `core.yml`) | 4.1.2 | Apache-2.0 OR MIT | crates.io metadata, github.com/bbqsrc/cargo-ndk | 2026-12-17 | Not shipped (CI only) |
| Paparazzi (`app.cash.paparazzi`) | 2.0.0-alpha05.1 | Apache-2.0 | github.com/cashapp/paparazzi (LICENSE.txt) | 2026-12-13 | Checked, **not used**: needs Kotlin 2.3 (the app uses 2.0.21). Screenshots come from the emulator instead |

Indirect libraries pulled in by these (AndroidX lifecycle, coroutines and so on) are listed, with the licence from their POM, in `licences.txt` in the CI `reports` artifact. CI runs `./gradlew :app:licenceReport` and fails if any shipped library has a forbidden licence. Rows marked ASK or CHECK in that file need a person to read them.

Last report (2026-12-10, P2 Device and Graphics): 84 shipped libraries, all Apache-2.0, none to review.

## Sources used for these notes

- Depth Anything V2 licences: github.com/DepthAnything/Depth-Anything-V2 and roboflow.com/model-licenses/depth-anything-v2
- DPDP Rules 2025 timeline: PIB release of 17 November 2025, and legal commentary (Legal500, AZB & Partners)
- OpenFreeMap attribution: openfreemap.org
- Protomaps licensing: github.com/protomaps/basemaps and protomaps.com
