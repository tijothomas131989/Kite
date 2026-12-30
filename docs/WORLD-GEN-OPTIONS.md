# 3D world from the car's footage: what is possible (24 Dec 2026)

Owner's ask (24 Dec): the reality view still glitches with "no changes at all". Find another way
to make a 3D world from the footage, on the spot, photorealistic, for example Gaussian splats
built with depth. This note covers every route found, what each needs, and which fit Kite's
4 GB budget tablet (MT6768, Mali-G52) and its rules (offline, no non-commercial licences).

## First: why the owner saw no change

The owner's screen recording (3d217b00, 24 Dec) shows the text "Reversing" for the whole video.
That text comes from the app's own motion pass over the video (`FootageMotion` through
`FrameDecoder` and `GlFrames`). On this machine the same `FootageMotion` code, fed the same
clips decoded on the CPU, says the car drives forward (clip b: 29 m forward, never backward;
clip c: 27 m forward). So **on the device the frames reach the motion code in a different form**
(flipped, swapped quarters, or wrong timing). Every 3D method below places the pictures by this
motion. With the motion backwards, any world (the old one, the measured one, or splats) is built
in the wrong place and the view falls back to the old look. This must be fixed first, and it can
be found without the car: a CI emulator test that plays a made-up 360 video of a road moving
forward through the device's own decoder and GPU path, and checks the motion says "forward".

The measured world (V3.3 to V3.4) is also built only after a second full pass over the video,
and its status line is hidden in full screen, so on a phone it can easily never have shown.

## The routes

| # | Route | Photoreal? | On the tablet? | Licence | Verdict |
|---|---|---|---|---|---|
| A | **Depth splats, no training.** Every pixel of each flat camera view becomes a small coloured Gaussian disc at its measured depth (Depth Anything V2 Small, already in the app, made metric by the road fit), facing the camera. Key frames add up; overlapping discs are merged, weak ones pruned. Drawn with a sorted splat renderer (GLES 3). | Yes near the camera paths: it *is* the cameras' own pixels. Stretches and holes when the view moves far from where a camera was. | Yes, in the background: about 1 key moment a second or two on a Mali-G52 (model 0.4–0.8 s a view, estimate). | All ours plus DA-V2 Small (Apache-2.0). | **Recommended first.** |
| B | **A, then a short on-device refinement** of each 20–30 m stretch with Brush (Rust, Apache-2.0, trains on Android GPUs through wgpu). Sharpens edges and joins the cameras without seams. | Better than A. | Slow: papers report about 4 min a small scene on an iPhone 15 (PocketGS) and 2–3 h for a full scene on Android phones (Cross3DGS). On a Mali-G52, hours for a 3-minute drive: an "overnight while charging" job, not on the spot. | Brush Apache-2.0 (licence-check before adding). Rust stays in `core/`. | Later, optional. |
| C | **Feed-forward driving splat networks** (DrivingForward AAAI 2025, VGD, MCSplat, XYZCylinder, GeoForward, Envision4D): one pass of a network turns surround-camera frames into splats. | Best per-frame quality. | No: desktop-GPU models, trained on nuScenes pinhole cameras; our fisheye quad would need retraining. | Mostly unclear (DrivingForward: no licence file seen). | Desktop replay (R2) research only. |
| D | **3D foundation models**: MapAnything (Meta; an Apache-2.0 checkpoint exists), VGGT-1B-Commercial (custom licence, no military use), Depth Anything 3 (its own splat head is only on the Giant model, which is CC BY-NC). Poses, depth and points from many views at once. | Very good geometry. | No: about 1 billion parameters; needs a desktop GPU. | MapAnything-Apache OK; DA3 Large/Giant **forbidden** (non-commercial); VGGT custom terms to review. | Desktop (R2), could also give better poses than ours. |
| E | **Per-scene full splat training** (Street Gaussians, OmniRe and the like, with moving cars handled). | Best possible. | No: an hour or more per drive on a desktop GPU. | Varies. | Desktop only. |
| F | **Generative fill** for parts no camera ever saw (sky gaps, under the car before it moved, high walls). Image inpainting: LaMa (code Apache-2.0; a 44 MB int8 build runs about 90 ms on a flagship NPU; Qualcomm's own build has a proprietary licence, so we would convert the Apache weights ourselves). Single-photo splat models such as Apple SHARP are research-only licence: **forbidden**. Video diffusion: far too big for the tablet. | Plausible, not true. | LaMa maybe, once per panorama, slowly. | LaMa Apache-2.0 (own conversion). | Small add-on to A, later. |
| G | **"Tesla" or "GTA" look.** Tesla draws detected cars and lanes as stock 3D models on a plain road; GTA is hand-made game art. Neither is photoreal from the footage. | No. | Yes. | — | Not what was asked. |

Fast splat drawing on phones is solved in research (Mobile-GS: about 116 frames a second on a
Snapdragon 8 Gen 3; plain 3DGS 2–9 frames a second on weak devices). For a Mali-G52 we keep the
splat count small (about 300 000 near the car, level of detail farther out) and draw at reduced
resolution.

## What "photorealistic" can and cannot mean here

Route A shows the real pixels, so seen from near where the cameras were, it looks like the
video. Seen from far above or behind things, it shows what the cameras never saw as gaps or
smears. Only training (B, E) or generative fill (F) makes those parts look whole. Our four
fisheyes look mostly down and sideways, so the tops of walls and trees are thin everywhere.

## Recommended plan

1. **Motion right on the device** (prerequisite): the CI emulator test above finds the bug; fix
   it; the report logs forward and reverse speeds so a field test confirms it.
2. **Route A, depth splats**, reusing what is built and tested: GPU frames, the depth model, the
   road fit, key frames and the world file (a splat file replaces the 10 cm column grid). The
   column renderer of V3.4 is removed. Splats are built while the video plays, nearest first,
   and the view uses them as they come; the old camera bowl stays only where nothing is built yet.
3. Then, if wanted: B (refine while charging) and F (fill the sky and under the car).

## Sources

- DrivingForward: https://github.com/fangzhou2000/DrivingForward , https://arxiv.org/pdf/2409.12753
- VGD: https://arxiv.org/pdf/2510.19578 ; XYZCylinder: https://arxiv.org/pdf/2510.07856 ; MCSplat: https://arxiv.org/pdf/2610.25345 ; GeoForward: https://arxiv.org/pdf/2610.23895 ; Envision4D: https://arxiv.org/pdf/2606.10656
- DepthSplat: https://github.com/cvg/depthsplat
- Depth Anything 3: https://arxiv.org/pdf/2511.10647 , https://pypi.org/project/depth-anything-3/
- MapAnything Apache checkpoint: https://huggingface.co/facebook/map-anything-apache ; VGGT commercial: https://huggingface.co/facebook/VGGT-1B-Commercial
- PocketGS: https://arxiv.org/abs/2601.17354 ; Cross3DGS: https://arxiv.org/pdf/2611.22240 ; Brush: https://github.com/ArthurBrussee/brush
- Mobile-GS: https://arxiv.org/abs/2603.11531 ; mobile 3DGS baseline speeds: https://arxiv.org/pdf/2506.09070
- Apple SHARP (research-only model licence): https://huggingface.co/apple/Sharp
- LaMa on device: https://huggingface.co/qualcomm/LaMa-Dilated , https://aihub.qualcomm.com/models/lama_dilated
