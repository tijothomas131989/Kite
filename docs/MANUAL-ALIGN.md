# Manual camera alignment (experiment, owner 31 Dec 2026)

## What the owner asked

Place each camera's picture roughly in the 3D world, give each picture a dot on each of its four
corners (16 dots), and let the user move them by touch until the picture fits the world. Move one
dot or one side. When a dot is selected, a card shows it close up with arrows in 8 directions.
Choose between the corrected and the fisheye picture. Save, and use the result for this video and
the next ones until changed. It is an experiment: the user compares it with the app's own placing.

## Where

Files → Reality view → **Adjust cameras**. Parked only (rule 4).

**It is an extra tool** (owner, 31 Dec 2026: keep what is there as it is). Nothing changes until
**My alignment** is switched on, and then only the bowl view and 3D world of the reality view.
Home, the live camera views, the real view and the cameras as recorded stay as they were.

## The idea

A dot is a point on the road (car frame: x right, y forward, metres). Each camera has four. They
start at fixed points well inside that camera's view (`ManualAlign.defaults`). Moving a dot moves
the piece of picture under it: the whole picture is stretched by the one perspective warp
(homography) that takes the four starting points to the four dots.

## The maths, and why nothing else has to change

The views already place a camera's pixels with three directions per camera (forward, right, up).
A warp of the road is a straight-line (linear) change of the directions seen from the camera:

- `G` = the homography from the user's dots back to the starting points (road to road).
- `M` turns a road point `(x, y, 1)` into the direction from the camera: `[[1,0,-Cx],[0,1,-Cy],[0,0,-Cz]]`.
- `N = M G M⁻¹` does the warp on directions. The three camera vectors become `Nᵀd`, `Nᵀr`, `Nᵀu`.

So the surround bowl, the 3D drone view, the 3D world's live picture and their colour matching
follow the dots with no change to their shaders. Road points land exactly where the
dots say. What stands above the road (walls of the bowl) follows the same warp.

**Fisheye** places the raw picture instead: a second homography from road to raw pixels, fitted so
that the starting points show what the lens shows there. No lens curve is removed between the
dots. A raw picture stretched like this can only cover road seen from above (below the camera), so
the walls stay empty. That is the point of the comparison.

The real view (looking out from the car), the side close-ups and the sky are each camera's own
picture, not a placing on the road, so they are not changed.

## Limits, said plainly

- Each camera has four dots: enough to fit a flat road exactly, not to bend it.
- Things that stand up (a lorry, a wall) cannot line up in two cameras at once: the cameras see
  them from places up to 2 m apart.
- The camera picture at 3 m has about 1.5 cm to a pixel. Dots move in steps of 1 mm, but what can be
  seen is coarser.
- The saved 3D world (test) was measured with the app's own placing and does not move. Its live
  camera layers do.

## Layers

| Layer | File | What |
|---|---|---|
| domain | `model/CameraAlignment.kt` | dots per camera for corrected and fisheye, on/off |
| domain | `usecase/ManualAlign.kt` | starting dots, moving a dot or side, what is allowed, the warp maths, the top view's screen ↔ road, text form for saving |
| domain | `repository/AlignmentStore.kt` | load, save |
| data | `align/PrefsAlignmentStore.kt` | preferences `alignment`, in the backup |
| domain | `usecase/AlignOrbit.kt` | the 3D mode: the bowl's shape, where a dot shows on it, the viewpoint, screen ↔ road, arrows |
| ui | `AlignRender.kt` | reads the video frame with the video decoder and the GPU; draws the top view, the 3D bowl and the close-up (off screen, GLES 3), with the same camera shader as the views |
| ui | `RealityGl.kt` | draws with a given alignment; only the reality view gives one |
| presentation | `align/AlignViewModel.kt`, `AlignScreen.kt` | the editor |

## Editor

- Two ways of looking, chosen on the picture: **Top view** (the road from above) and **3D bowl** (D171:
  the reality view's bowl from any side). Both show one video moment (a slider picks it) and the same
  16 dots; what is moved in one is moved in the other.
- 3D bowl: a finger on a dot drags it along the surface (a dot beyond the flat road is drawn on the
  wall, where the line from its camera meets it); elsewhere it turns the view round the car and up or
  down; two fingers zoom and move. Picking a camera turns the view to it. Arrows move as seen on the
  screen, along the car's own axes. The close-up is a narrow look from the same place.
- Top view: one finger on a dot or a side square drags it; on the road it moves the view; two fingers zoom.
- Camera chips; show this camera alone, with its two neighbours, or all four. The card with the dot
  is beside the picture on a wide screen (the car unit) and under it on a tall one.
- Card: the selected dot close up (this camera over its neighbour, half and half, with a cross), its
  x and y, 8 arrows, step 1 mm / 1 cm / 5 cm, reset dot.
- Save and use · reset this camera · reset all. Leaving with unsaved moves asks first.
- **Export the dots** (D174): share, save or copy a small JSON file with the dots on screen (corrected
  and fisheye, the same for top view and 3D bowl), the starting dots and the app version, so a good
  placing can be built into a later version. It is not part of the diagnostics report. When building
  it in: keep the starting dots as the warp's reference (`ManualAlign.DEFAULTS`) and ship the placed
  dots as the dots.
- On the reality view, **My alignment** on/off compares the two.
