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
| | | | | | |

## Sources used for these notes

- Depth Anything V2 licences: github.com/DepthAnything/Depth-Anything-V2 and roboflow.com/model-licenses/depth-anything-v2
- DPDP Rules 2025 timeline: PIB release of 17 November 2025, and legal commentary (Legal500, AZB & Partners)
- OpenFreeMap attribution: openfreemap.org
- Protomaps licensing: github.com/protomaps/basemaps and protomaps.com
