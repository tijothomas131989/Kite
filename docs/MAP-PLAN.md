# Kite real map: plan

Status: **started 17 Dec 2026 (D56).** M1 built 17 Dec: Kottayam town (3 910 roads, 38 930 buildings, 569 areas, 298 waterways, 1 222 places, ground height 254 × 290), 0.96 MB, in both builds. Waiting for a drive in Kottayam (or a map file for the car's own area) to check it against real GPS. Owner's brief: "KITE: Kerala Geospatial World & Navigation Engine" (pasted 17 Dec 2026). This file says what Kite takes from it, what changes, and in which order.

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

## What changes, and why

| Brief says | Kite does | Why |
|---|---|---|
| Rust core, Flutter UI | Kotlin and Compose in the app. Python in the CI data pipeline | D48: one language in the app; no JNI or second toolchain to debug from a phone. Pipeline work runs on GitHub Actions, never on the tablet |
| GDAL, PROJ, SpatiaLite on the device | No GIS libraries on the device. CI turns OSM and DEM data into one compact `.kmap` file; the app only reads it | Smaller APK, nothing to break on a 4 GB head unit, no new licences in the app |
| UTM 43N | A local flat projection around the centre of each map file (metres east and north). Stored as WGS84 in the source and pipeline | For areas up to about 50 km the error is under 0.1%. It is simpler and the same everywhere (not only zone 43N) |
| Filament 3D now | 2D map first (M1–M3). 3D is M5, after the field report and only if the 2D map is right | The brief itself warns against pretty 3D before the data is checked |
| District download manager now | M1: one map built into the app, plus "load a map file" from the phone's storage. Downloads come with D45 (Play build, Wi-Fi, Phase 6) | No INTERNET permission until D45. The field-test build stays offline |
| Kalman filter fusion | M4, after a real drive log shows what the GPS and OBD speeds look like | Tuning a filter without real data is guessing |
| CartoDEM, KSDI, Overture | Researched in M2, not used in M1 | Licence terms and access must be read first (licence-check skill) |

## Milestones

**M1: a real 2D map, offline (now)**
1. `tools/map/build_pack.py`: Overpass (OSM) and Copernicus DEM for a bounding box go into a `.kmap` file (gzip, varint deltas). Self-test with made-up data.
2. CI workflow `map-pack.yml` builds the Kottayam test area and commits it to `app/src/main/assets/maps/`.
3. App: `KmapReader` (data), `MapPack`, `LocalProjection`, `DemSampler` and `RoadStyle` (domain, unit-tested).
4. Map page:
   - Draws land use, water, rivers, buildings, roads by class, places, and terrain shading from the DEM.
   - Shows the car with its heading and the GPS track.
   - North up or heading up; follow the car; zoom by pinch or with + and − buttons (TV D-pad too).
   - The credit line is always visible.
5. Readouts: ground height from the DEM next to GPS altitude, and the distance to the map area when the car is outside it.
6. Demo mode: the demo car drives along a real road in the map.
7. Compass: true north from magnetic north (`GeomagneticField`).

**M2: data quality.** Compare Copernicus with CartoDEM for Kottayam. Check Overture buildings (licence first). Write a map report for the field helper: roads seen by GPS but missing in OSM.

**M3: more of Kerala.** CI builds packs per area on request. "Load a map file" handles several files. Road matching snaps the car to the nearest road and shows the road name and speed limit (a reading only, never a driving instruction).

**M4: better heading.** Mount calibration (tablets with a compass) and a simple filter for GPS + OBD speed + compass, tuned from a real drive log.

**M5: 3D (R7).** Terrain mesh from the DEM, extruded buildings, a follow camera. Filament from Kotlin (D48). Only after the field report and the 2D map are right.

## Rules that still apply

- No INTERNET permission. Map files come built in or from the phone's storage.
- Nothing needs the driver's attention while the car moves (rule 4). The map is a display: no forms, no route guidance.
- Licences (rule 6): OSM data is ODbL. The credit "© OpenStreetMap contributors" is always on the map, and the map file itself is offered under ODbL. Copernicus DEM needs its credit too. Both are listed in `docs/LICENCES-AND-LEGAL.md`, and Kite ships them only after their licence pages have been read.
- India: Kite only draws local streets. No country or state borders are drawn or shipped. The Survey of India 2021 guidelines are to be read before M3 (higher-accuracy data).
- 4 GB tablets: flat arrays and cached paths per 256 m cell. Nothing is created per frame.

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
