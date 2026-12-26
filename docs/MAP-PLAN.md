# Kite real map: plan

Status: **M1 done 17 Dec 2026 (D56). Plan changed the same day by the owner (D57, D58): Kottayam district first, then the route to Kochi; maps come as Wi-Fi downloads in Settings → Maps instead of inside the APK; a Rust core runs the world (terrain, car motion, camera).** M1 is a 0.96 MB map of Kottayam town, built in: 3,910 roads, 38,930 buildings, 569 areas, 298 waterways, 1,222 places, ground height 254 × 290. Owner's brief: "KITE: Kerala Geospatial World & Navigation Engine" (pasted 17 Dec 2026). This file says what Kite takes from it, what changes, and in which order.

## Owner's update, 17 Dec 2026

> "Kottayam district, then the route to Kochi. … To download the map through WiFi can be good for real world conditions instead of keep on APK. So in settings page make a section for maps there all of these map data can download. Like satellite view, bitmap, height data … And all must work with our rust based backend system. Because rust will use for camera based world generation. Like car descending to a hill, in tablet car motion and camera angle must change that manner, for ascending, turning, reverse etc. … We are not living in Kottayam town. We are in Kottayam district only."

What this changes:

1. **Coverage.** Kottayam district (about 2,200 km²) first, then the roads from Kottayam to Kochi. Kerala later, area by area.
2. **Downloads, not the APK.** The district would be tens of MB, too big for the APK. Maps live on this repo's GitHub Releases and are downloaded on Wi-Fi from Settings → Maps (Play build). This brings D45 part 1 forward for maps only (D57).
3. **Layers you choose.** For each area: Map (roads, buildings, water, places), Height (hills and slopes), and later Satellite. Hill shading is drawn on the tablet from the height layer, so it needs no download.
4. **Rust world core (D58).** One Rust library (`core/`) reads the same map files and works out terrain, car motion and the follow camera. The screens stay Kotlin and Compose. This matches D7 ("the Rust core starts at R1"). It changes the "no Rust" part of D48, D51 and D56.

## What we keep from the brief

The core idea stays as written:

- **Real data decides the geography.** OpenStreetMap gives roads, buildings, water, land use and places. Copernicus DEM GLO-30 gives ground height.
- **Estimates are kept apart and always marked.** Examples are road widths from the road class, or building heights from floors × 3.2 m.
- **GPS, the compass and OBD decide how the car moves.**
- Every map file carries its sources, licences and data date.
- **Offline first.** The map lives in a file on the device, cut into small cells, and only the cells on screen are drawn.
- **Kerala first, never hard-coded.** The pipeline takes any bounding box. The first test area is Kottayam town, as the brief suggests.
- **Heading.** GPS course while moving and the compass when parked, as in D54. Two more pieces come from the brief: true north from the compass (Android's built-in World Magnetic Model, `GeomagneticField`), and later a mount calibration for tablets that have a compass.
- **Separate engines.** The map data (`MapPack`), car position and heading (`HeadingMonitor`, `GpsMonitor`) and drawing (`MapCanvas`) do not know about each other's internals.

## What changes from the brief, and why

| Brief says | Kite does | Why |
|---|---|---|
| Rust core, Flutter UI | Rust core for the world (map files, terrain, car motion, camera, later the camera-built world). Kotlin and Compose for every screen. Python only in the CI data pipeline | D58. Flutter stays rejected (D48): a rewrite with weaker TV support. Rust is where the heavy maths lives and can later be shared with iOS and desktop replay (R2) |
| GDAL, PROJ, SpatiaLite on the device | No GIS libraries on the device. CI turns OSM, DEM and satellite data into compact tiles; the app and the Rust core only read them | Smaller app, nothing to break on a 4 GB head unit, fewer licences |
| UTM 43N | A local flat projection (metres east and north) around a point near the car. Each tile is stored around its own centre; tiles are moved into the shared projection when loaded | For up to about 50 km the error is under 0.15%. Simpler, and the same everywhere |
| District download manager | Settings → Maps: areas made of 0.1° tiles (about 11 × 11 km), Wi-Fi only, while parked, resumable, with sizes shown and a delete button | D45 and D57. A tile is small enough to retry on a weak Wi-Fi |
| Satellite view | Copernicus Sentinel-2, 10 m per pixel, cloud-free dry-season picture (M4) | It is the only free satellite picture that may ship in a commercial app. Honest limit: fields, rivers, roads and town blocks show; single houses do not. Google, Bing, Esri and Bhuvan pictures may not be copied into an app |
| Filament 3D now | 2D first; 3D world in M6 | The brief warns against pretty 3D before the data is checked |
| Kalman filter fusion | M5, in the Rust core, tuned from a real drive log | Tuning a filter without real data is guessing |
| CartoDEM, KSDI, Overture | Researched later, not used yet | Licence terms and access must be read first (licence-check skill) |

## Areas

| Area | Tiles | What is in it |
|---|---|---|
| Kottayam district | every 0.1° tile that touches the district boundary (worked out in CI from OSM; the boundary itself is never shipped or drawn) | Kottayam, Changanassery, Pala, Vaikom, Ettumanoor, Kanjirappally, Erattupetta, Mundakayam and the villages between |
| Route to Kochi | 9.7–10.1° N, 76.2–76.6° E, minus tiles already in the district | Both usual routes (via Vaikom and Thripunithura, and via Piravom), Ernakulam, Vyttila, Kakkanad, Edappally, Fort Kochi |

Sizes are measured by CI and shown in Settings before downloading. Estimate: district map and height 30–60 MB, route to Kochi 20–40 MB, satellite about 10 MB more per area.

## Milestones

**M1: a real 2D map, offline (done 17 Dec 2026).** Kottayam town built in; `.kmap` v1; car with heading; North up or heading up; zoom; follow; hill shade; ground height; demo car on a real road; true north. The town stays built into the **field-test** build, which never goes online. The Play build drops it once downloads work (M2).

**M2: downloads. Published 17 Dec 2026 (run 50092298520): GitHub Release `maps` holds 41 tiles, each with its `.kmap`, `.sat.webp` and `.klc`, 27 MB in all. Kottayam district: 31 tiles, 15.7 MB maps + 3.0 MB satellite + 1.2 MB land cover. Kochi route: 16 tiles (some shared with the district), 9.4 + 1.4 + 0.8 MB. Waits for a check on a real device (Settings → Maps on Wi-Fi).**
1. Pipeline: cut each area into 0.1° tiles. Roads, rivers and land areas are clipped at the tile edge; a building belongs to the tile its first corner is in. Each tile is a normal `.kmap` with its own ground height.
2. CI publishes the tiles and `catalog.json` (areas, tiles, layers, sizes, SHA-256, data date, credits) to the GitHub Release `maps` of this repo. It rebuilds on request (about monthly), never on every push.
3. Play build only: INTERNET and network-state permissions. Android's own download service fetches files on Wi-Fi only (resumes after a drop). Every file is checked against its SHA-256 before use. The CI guard changes to "INTERNET only in the Play build, and no analytics, crash or ads libraries".
4. (Changed 17 Dec by D67: one row per district with one Download button; queued until Wi-Fi; details under "More options"; no file import in the Play build; the Map page is full screen with floating buttons.) Settings → Maps: each area with its layers and sizes, Download, progress, Pause, Delete, "Update available", and the storage used. Only while parked. A first-setup prompt asks to stay on Wi-Fi (D45).
5. Map page: loads the tiles around the car (and around where the map is looking), draws them seamlessly, and says "Download your area in Settings → Maps" when there is nothing near.
6. Privacy policy (both copies), Data safety notes and `store/PLAY-CONSOLE.md`: map files come from GitHub, which sees the IP address and which tiles are fetched, like any website; Kite sends nothing else.

**M2b: all of India by district (D69, 18 Dec 2026).** `tools/map/build_india.py` with `.github/workflows/map-india.yml`: plan (states and districts from OSM admin levels 4 and 5 in the Geofabrik India extract), one job per state (osmium extract, tiles, one ZIP per district with a SHA-256 manifest, GitHub Release `maps-<state>`), then `catalog.json` format 2 (states → districts) on the release `maps` and in the Play app. Started by a commit message with `[publish-india]` or `[publish-india KL TN]`. In the app: Settings → Maps with your district, the download queue (pause, resume, cancel, pause all), the districts on the device (update, delete) and "All of India" by state with search; Kite's own download job on Wi-Fi with HTTP Range resume (`MapDownloads`, `MapDownloadJob`, pure rules in `MapQueue`, `MapDistricts`). Satellite and land cover stay where CI holds the pictures (Kottayam, Kochi) until a later run builds more.

**World outline and seamless tiles (D91, 23 Dec 2026).** Every country's outline (Natural Earth, India's point of view) is built in; the Map page draws every downloaded tile in its own place on it, tile by tile (overview far out, full detail close in), instead of the 2 × 2 block around the car. Districts side by side read as one map; the built-in or a loaded map gives way where a downloaded tile covers it.

**M3: Rust core, first part (17 Dec 2026: reader, ground height, grade and slope, CI job `core.yml`; JNI bridge in the app, Map page shows "Road ahead" or "Ground slope here").** Crate in `core/` (`kite-core`): the `.kmap` reader (the same test files as the Kotlin reader; CI checks both agree), ground height, slope and the road grade ahead. CI runs `cargo test`, builds the Android libraries with cargo-ndk (arm64-v8a and armeabi-v7a, 16 KB pages) and checks their size. A thin JNI bridge; the 2D map shows the grade ("5% downhill") from the core. Every crate goes through the licence check. The bridge (`core/src/jni.rs` ↔ `data/world/WorldNative.kt`) is written by hand against the JNI function table, so the core still has one dependency. Gradle builds the core with cargo-ndk in CI (`rustAndroid`, plus x86_64 for the emulator) and a host copy for `WorldNativeTest`, which runs the real bridge on the JVM. Without the library (local builds) the app runs without terrain answers.

**M4: satellite and ground pictures (done 17 Dec 2026; published for all 41 tiles).** Licences checked (Sentinel Data Legal Notice; ESA WorldCover CC BY 4.0; register rows in `docs/LICENCES-AND-LEGAL.md`). `tools/map/build_imagery.py` makes, per tile:
- `<tile>.sat.webp`: 1024 × 1024 (about 11 m a pixel), the per-pixel median of the 8 clearest dry-season Sentinel-2 L2A scenes (December–March, 2023–2025), clouds, shadows and cirrus masked by the scene classification. About 35–150 kB a tile.
- `<tile>.klc`: ESA WorldCover 2021 classes on the same grid (gzip, "KLC1" header with the tile's corners). About 60–80 kB a tile. Read by `LandCoverReader.kt` and by the Rust core (`core/src/landcover.rs`, `World::land_cover`).

Settings → Maps has a switch per layer (satellite, land cover; on by default; off deletes the files). The Map page has a "Satellite view" switch when the tiles have pictures, draws land cover under OpenStreetMap's own land use otherwise, and shows "Land here" from the Rust core. The built-in town map (debug and field-test builds) carries its four tiles' pictures.

**M5: car motion (Rust core). 17 Dec 2026: `core/src/motion.rs` and `core/src/camera.rs` with tests on made-up drives (`core/tests/motion.rs`); in the app through `core/src/drive.rs` (one step per GPS fix, `WorldNative.driveStep`). The Map page shows a side view that tilts with the hill, a rear view that leans in bends, "Reversing", and where the M6 follow camera would sit; the demo car drives it on a real road. A line a minute goes to the app log for the field report.**
- Pitch from the height of the road 50–100 m behind and ahead (the DEM is a surface model on a 30 m grid, so trees and roofs add noise; smoothed along the road).
- Roll from turning (the body leans out of a bend: about 0.5° per m/s² sideways, at most 5°). Not from the cross slope after all: roads on a hillside are cut level, and the 30 m ground grid would tilt the car with the hill, not the road.
- Turn rate from GPS course and compass.
- Speed from GPS and OBD.
- Reverse: GPS course opposite to the car's heading at low speed, OBD gear where the car reports it, or the rear camera turning on. Done for GPS: below 29 km/h, after two fixes agree (one noisy bearing does not flip the car); a trusted compass breaks the tie on the first move.

Shown in 2D first (grade, a small side-view car tilting) and logged in the report, so the field helper's drive can check it.

**M6: 3D world (R7).** Terrain mesh from the height tiles, buildings raised from their mapped or estimated heights, roads draped on the ground, satellite or land-cover colours. The follow camera comes from the Rust core:
- Downhill: rises and looks down the slope.
- Uphill: drops and looks up the slope.
- Turning: looks into the bend (0.8 s of turn ahead, at most 25°) and, with the smoothing, swings a little to the outside.
- Reverse: turns to look behind the car.

The renderer (Filament from Kotlin, or wgpu from Rust) is chosen by measuring both on the car unit. After the field report.

**Later (R1 onwards): camera-built world.** Camera frames, depth (Depth Anything V2 Small, D10) and car motion from the core are fused onto the map tiles. Same Rust core, same tiles.

## `.kmap` file, version 1

The file is gzip-compressed, big-endian, written by `tools/map/build_pack.py` and read by `data/map/KmapReader.kt`.

**Header:** `KMAP`, u16 version, then name, built-at (UTC), sources text, origin lat/lon, bounds S W N E (f64), then the names table.

**Sections:** each starts with u8 tag and a varint count.

| Tag | Layer | Each feature holds |
|---|---|---|
| 1 | Roads | class, flags (one-way, bridge, tunnel), mapped width (dm, 0 = unknown), lanes, max speed, name, line |
| 2 | Buildings | mapped height (dm), floors, kind, ring |
| 3 | Areas | kind (water, wetland, park, forest, farmland, grass, residential, commercial, industrial), name, ring |
| 4 | Waterways | kind (river, canal, stream, drain), name, line |
| 5 | Places | kind (fuel, hospital, police, school, worship, shop, food, bus stop, …), name, point |
| 6 | Ground height | DEM grid: first-row lat, first-column lon, step in degrees, rows, cols, i16 decimetres per point (−32768 = none) |
| 0 | End of file | — |

**Points:** zig-zag varint deltas in decimetres east and north of the origin.
