# Reality view, version 3: a real 3D world from the 360° footage (D93)

Owner, 24 Dec 2026: "too many glitches… fine-tune the reality view like a real surround view… make inbuilt depth analysis… deep research… picture memories to fill the unknown areas (under the car, both sides up, sky)… strong foundation, backend and frontend, no patchwork."

## 1. What the tablet recording shows (0:21–0:42 of the 2:59 video)

| Glitch | Cause |
|---|---|
| "Reversing" shown the whole time while the car drives forward | The motion reader takes brightness straight from the decoder's raw output. Our own copy of the same footage reads correctly (forward, up to 6.6 m/s), so on the tablet the decoded frames differ: most likely a 10-bit or other non-plain format, where reading one byte per pixel gives noise. A wrong direction also moves the ground memory the wrong way: the smeared streaks at the bottom. |
| Big flat grey panels | Walls are known only up to the height the cameras see; above that they are drawn in sky colour. In a tall, narrow (portrait) view this becomes large slabs. |
| Cars and fences stretched along walls | One wall per direction round the car: a car is a flat card at its nearest point, not a shape. |
| Ground smeared near walls | No real depth: every pixel is still placed on a guessed surface. |

The common root: **the view guesses the shape of the world instead of measuring it.** Version 2 (D92) measured only "something stands here" per direction. Version 3 measures depth for every pixel.

## 2. Research: how others do it

- **Car surround view (Valeo, Continental and others):** a fixed "bowl" (flat near the car, rising farther out), with depth used to reshape the bowl so nearby objects are less distorted ([survey, arXiv 2205.13281](https://arxiv.org/html/2205.13281v2); [Open-3D-Surround-View](https://github.com/nick8592/Open-3D-Surround-View)). This is what versions 1 and 2 were.
- **Tesla's view** is not projected video. Its cameras feed an occupancy network (a 3D grid of filled space), and the screen draws a synthetic scene from that grid ([occupancy survey, arXiv 2405.05173](https://arxiv.org/html/2405.05173v2)). "GTA-style" means a reconstructed world with real shapes.
- **Photoreal reconstruction (Gaussian splatting, NeRF), e.g. OmniRe / DriveStudio:** best quality, but it needs desktop GPUs and hours per clip ([OmniRe](https://ziyc.github.io/omnire)). Not for a 4 GB tablet; a later desktop step (R2) could use it.
- **Fisheye depth networks** (FisheyeDistanceNet, SVDistNet, SurroundDepth, VFDepth): trained on WoodScape or nuScenes rigs, with unclear or research-only licences, and for other cameras ([SVDistNet](https://arxiv.org/pdf/2104.04420), [VFDepth Apache-2.0](https://github.com/42dot/VFDepth), [SurroundDepth MIT](https://github.com/weiyithu/surrounddepth)). Kite would have to train them itself on its own footage first.
- **General depth model, Depth Anything V2 Small:** Apache-2.0, 25 M parameters, INT8 about 25–27 MB ([ONNX export](https://huggingface.co/onnx-community/depth-anything-v2-small)), about 31 ms on a Pixel 7 CPU ([report](https://mvpfactory.io/blog/wiring-android-s-camerax-to-a-quantized-depth-estimation-model-building-real); a budget tablet will be several times slower). It is trained on normal (perspective) pictures and degrades on raw fisheye, so the fisheye is first turned into flat views ([Depth Any Camera, arXiv 2501.02464](https://arxiv.org/html/2501.02464)). Its depth is relative. Metric scale comes from the road, because each camera's height is known: fit scale and offset so the road pixels land on the road plane ([ground-plane scale recovery, arXiv 2409.14850](https://arxiv.org/html/2409.14850v1)).
- **Runtime:** LiteRT (Google's TensorFlow Lite, Apache-2.0) with its GPU delegate, from Google's Maven ([LiteRT Android](https://developers.google.com/edge/litert/android)).

**Choice:** Depth Anything V2 Small on flat views of each fisheye, made metric by the road plane, fused over time into a world model. It runs on the device, offline and in the background, when a video is opened. It is the only option that is licence-clean, runs on the target hardware and measures shape.

## 3. Architecture

```
video ──► Frame source ──► Motion (pose) ─────────┐
              │                                     ▼
              └──► Depth (per key frame, 4 cameras) ──► World builder ──► .kworld (cache) ──► Renderer
                                                         ground · height · sides · sky        (live cameras + world)
```

1. **Frame source (backend).** Decode the video to a GL surface and read back fixed-size RGBA (the 1280×720 quad and a 640×360 grey copy). These are the same pixels the player shows, for every codec, bit depth and colour format. Motion, depth and the world builder all read from it. This replaces the raw-plane reader, which is the root cause of the "Reversing" bug.
2. **Motion.** FootageMotion on the new frames now. Later it is refined with depth: ground points at metric scale give speed directly instead of the `M_PER_PX` guess.
3. **Depth.** Key frames at about 2 per second. Each camera's fisheye becomes 2 flat views (about 100° wide, tilted down), at a model size a multiple of 14 (e.g. 266×196). The depth network runs on each. Scale and offset come from a robust fit of the road pixels to the road plane (known camera height, D89 rig), with frames where the fit fails dropped. The output is a metric distance per direction for each camera (a 128×128 map in lens coordinates), kept with the key frame.
4. **World builder.** Fuses all key frames by pose into world layers:
   - ground: colour plus the sharpest detail, for the whole trip (this fills under the car and behind it);
   - height and occupancy: 10 cm columns with height ranges, built from depth points (cars, walls, poles get real heights);
   - sides: the colour of each column face, from the camera that saw it sharpest;
   - sky: a panorama from the pixels above the horizon, with no depth.
   Everything is stored as `.kworld`: a versioned binary file (header, tiles, checksums) in the app's cache next to the video. It has a tested reader and writer, and is built once per video.
5. **Renderer (frontend).** A height-field mesh drawn from the occupancy layer, textured by the live cameras where they see it (with a depth test, so a car in front hides what is behind it), else by the world layers, then the sky. The car model sits on top. The pixel-quality ladder stays.
6. **Screen.** Progress while the world builds ("Building 3D world 40 %"). The view works at once with version 2 and switches to version 3 when the world is ready. A quality setting and an honest status (depth ok, pose confidence) are shown.

## 4. Steps and gates

| Step | What | Gate |
|---|---|---|
| V3.0 | Feasibility on the 3 clips (here, Python and ONNX): flat views, depth, road-plane scale, point clouds, a fused height map. | Parked cars and walls get believable shapes and heights. If not, stop and report. |
| V3.1 | Frame source via GL readback; motion reads it (fixes "Reversing"). Unit tests on fixed frames. | CI green; the owner's video reads forward. |
| V3.2 | LiteRT and the depth model in the app, run in the background; timing logged per device. Licence register updated. | Timing on the tablet in the report. |
| V3.3 | `.kworld` format, reader, writer and tests; world builder. | Round-trip tests; build time logged. |
| V3.4 | Renderer for the height field, live depth test, world fallback, sky. | Harness renders on the clips; CI green. |
| V3.5 | Screen: progress, status, quality; field test on the tablet. | Owner's review. |

### Progress

- **V3.0 (24 Dec):** depth works on the owner's clips. The road line fits exactly where road is seen; parked cars stand clearly off it. Eleven key frames over 5 s fused into a 10 cm grid give the lane's real width, the walls on both sides and the parked cars as solid shapes, and the ground under our car fills from earlier frames (render sent to the owner). Prototype: `obs/fuse.py`, `obs/grid.py` (scratch, to move into `tools/reality`). Views with no road (a camera fully covered by a car) are left out for now; they will be fitted against the world already built (V3.3).
- **V3.1 (24 Dec, build after 6af5881):** the decoder draws into a GPU texture and a shader makes the 640×360 grey frame (`footage/GlFrames.kt`), the same pixels the player shows; the raw brightness plane is only a logged fallback. The log names the decoder's colour format, profile and HDR transfer.
- **V3.2 (24 Dec, started):** model file built in CI from pinned sources (`tools/depth/`, workflow "Depth model", Release "models", sha256 in `app/depth-model.sha256`; the same bytes built here and in CI). LiteRT 1.4.2 in the app (D94). Flat views drawn on the GPU (`GlFrames.view`), the model runner (`footage/DepthModel.kt`), the road fit (`domain/usecase/RoadScale.kt`) and the views (`DepthViews.kt`) with unit tests. While a video is read, four moments go through all twelve views and the log says how long the model takes on this device and where the road fit holds (`footage/DepthProbe.kt`). Nothing is drawn from it yet.
- **V3.3 (24 Dec, built, waiting for the tablet):** `WorldGrid` (10 cm cells in 6.4 m tiles: road colour and how sure, height of what stands there, side colour; tiles the car has left are packed to 8 bytes a cell), `KWorld` (the `.kworld` file: versioned, deflated, CRC-checked, the same bytes for the same world; damaged files are refused and built again), `WorldBuilder` (depth view to points, at the car's pose), `KeyPicker` (a moment every metre or 10° of turn). `FrameDecoder` is now the one decoder for both passes. After the movement is read, `WorldJob` builds the world in the background (all twelve views a moment) and `WorldStore` keeps it in the cache; the screen shows "Building the 3D world… %". Unit tests: flat road with a box comes out as a flat road with that box, at the right place for any pose; file round trip; damaged files. Not drawn yet: V3.4 feeds the world into the reality view.
- **V3.4a (24 Dec):** the reality view takes the world when it is ready (`RealityVideoView.setWorld`). `WorldWindow` cuts the part round the car into two textures, uploaded only when the world arrives or a grid moves (about every 10 m): heights on the occupancy grid (things the world measured count as surely found, so walls and parked cars stand where they really are, also before the cameras come near them), and road colours on the memory grid (where this drive has not shown the road sharply yet, for example under the car at the start, the world's colour fills it as a fair view; a sharp live view still wins). Shaders checked with glslangValidator. Next: measured heights for the walls' tops and the sky panorama in the world file.
- **V3.4b (24 Dec):** the reality view draws the measured world itself. Each screen ray walks the world's height grid (10 cm, cell by cell) and stops on the first thing's side or top, painted from the cameras where one sees that spot now, else in the thing's own measured colour, lit by the sun. With the world on, the old one-wall-per-direction model is only the edge of the free road; it made the tall grey slabs. Two root causes in the world itself are fixed: (1) where our own car drove nothing stands (`WorldGrid.drove`, every frame): depth slips on the road no longer put things on the car's path; (2) pixels on a depth edge are left out (`WorldBuilder`, 8 % jump to a neighbour): the model blends the near thing and what is behind it there, which stood in the air as streaks. The height map is cleaned as an occupancy map is (lone cells dropped, median height of the neighbourhood). World files are now version 2; older ones are built again. Harness: `tools/reality/kworld.py` builds a clip's world, `WORLD=1 node gl/run.js …` draws it. Next: smoother surfaces (normals from the height map, not the cell faces) and the sky panorama in the world file.

## 5. Rules kept

- Offline: the model ships inside the app; nothing is downloaded at run time.
- Licences: Depth Anything V2 **Small only** (Apache-2.0; Base, Large and Giant are non-commercial). LiteRT is Apache-2.0. Both go into `docs/LICENCES-AND-LEGAL.md` before they are added.
- Budget tablet: depth runs only in the background build, never per drawn frame. Buffers are made once.
- Size: about +25 MB for the model, +2 MB a device type for the runtime.
- The owner approved on-device depth for the reality view now (D93); other Phase 5–6 ML still waits for the field report.
