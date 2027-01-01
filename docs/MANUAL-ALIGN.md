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
Home, the live camera views, the real view and the cameras as recorded stay as they were. With it
on, the reality view opens on the 3D drone view, the one that uses the dots (D186).

## The idea

A dot is a point on the road (car frame: x right, y forward, metres). Each camera has four. They
start at fixed points well inside that camera's view (`ManualAlign.defaults`). Moving a dot moves
the piece of picture under it: the whole picture is stretched by the one perspective warp
(homography) that takes the four starting points to the four dots.

## Outlines, joins and reach (D178–D180)

Owner, 31 Dec 2026: a fallen post was right in the editor but broken in the 3D drone view; a dot
could not be moved up on the left camera; the outline covered only a small part of each picture.

- **The editor is the 3D view.** Each spot comes from one camera, split by a join about 45° out
  from each corner of the car (`RealityThread.STITCH`, one shader for both). The joins are drawn
  as dashed lines. Correct a spot with the dots of the camera that paints it; the editor says which
  one when it is not the selected camera. **Overlap** lays the selected camera over the rest.
- **Standing things** (a post, a car) are seen by two cameras from places up to 2 m apart, so at a
  join they line up only if both cameras have a dot on the thing itself. A car beside us is painted
  flat on the road and wall: dots move it, but cannot stand it up.
- **Outline:** the edge of each camera's whole picture, with 8 dots (corners and side middles).
  A moved one is kept like an added dot; "Put dot back" lets it go.
- **Reach:** a dot can go wherever the lens still sees what it holds, also past the old edge of the
  picture. In Fisheye view a camera ends at its own height.

## Saving each dot, and checking the result (D184, D185)

- The selected dot's card says **Saved ✓**, **Not saved**, or **Not held: it moves with the
  picture** (an outline dot nobody has moved). **Save dot** saves that dot alone. Saving a dot that
  is not held pins it where it shows now.
- A dot that fits what is saved only together with the camera's other changes asks to save the
  whole camera. **Save all** (top bar) saves everything; the editor stays open.
- The **result** view, beside or under the editing one, plays the video as the dots stand now,
  saved or not, from above or on the 3D bowl, with nothing drawn over it. Its label counts the
  dots not saved. **Edit this moment** takes the editing view to the time on show. **Bigger**
  gives either view the whole space.

Both the editing view and the result view match the four cameras' colours and even out the seams
as the 3D views do (D187).

## While the car moves

The park message covers the editor (rule 4). The editor is not closed: when the car stands
again it is as it was, and the dots are also kept as a draft on the device.

## Where to put dots

A dot moves a piece of the picture, and a piece of picture is a line of sight, not a place. It is
right for whatever lies at the height it was set for. Put dots by marks **flat on the road**. A
thing that stands up misleads: the front camera is 0.55 m up, so the top of a 20 cm thing 4 m ahead
looks to it like a road mark 6.3 m ahead. Dots that make it fit bend the road by that much, which
shows as soon as the car moves and flat road passes through the same part of the picture.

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

## Added dots inside a picture (D175)

Owner, 31 Dec 2026: correcting one corner moved what had been put right before; with a white line
on both edges and in the middle, fixing the middle spoilt the other. Four corner dots make one
perspective warp, so only the four points under them are held. The added dots hold more.

- **Add dot**, then tap a spot that looks wrong. Nothing changes: the new dot holds the piece of
  picture shown there. Drag it (or use the arrows) to where that spot belongs. Up to 24 a camera
  with the moved outline dots, on the road, and in 3D bowl mode also on the wall. Corrected and fisheye keep their own.
- A dot keeps its place in metres (x right, y ahead, z up) and the pixel of the camera's picture it
  holds there. **Only the user moves or removes it.** Moving another dot, or a corner dot, changes
  the picture between the dots, not under them. A move that would fold the picture, put two dots
  on nearly one spot of the picture, or lose sight of a dot is refused whole, with the reason.
- **The maths** (`PinWarp`): where the corner warp reads pixel `p`, the picture is read at
  `p + shift(p)`. The shift is a sum of smooth bumps (Wendland C2, reach 240 pixels) solved so that
  it is exactly right at each added dot and zero at the four corner dots. A new dot's shift is what
  is there already, so adding changes nothing. Each camera's shift is baked on a 121×96 grid, wider
  than its picture, into one small texture the camera shader reads, so the bowl, drone view, 3D world live layers and the
  editor follow it alike.
- Between dots the picture bends smoothly. To keep a line straight, put a few dots along it.

### The far road curving

The 3D bowl is flat for 3 m round the car and then rises as a wall. The front camera is only about
0.55 m up, so the road from 6 m to the horizon is painted onto the low foot of that wall, and its
lines lean in towards the middle: a line 2 m to the right is painted 1.7 m right at 6 m, 0.8 m at
12 m, 0.5 m at 20 m. That is the shape, not the placing. Dots on the wall can pull the far line
out, but the far road is only a few pixels of the picture, so it stays soft. A real cure is a
different far shape (flat road farther out), not done: it changes the 3D views.

## Limits, said plainly

- The four corner dots alone fit a flat road exactly and cannot bend it; added dots bend the picture,
  and only as far as the picture stays unfolded.
- Things that stand up (a lorry, a wall) cannot line up in two cameras at once: the cameras see
  them from places up to 2 m apart.
- The camera picture at 3 m has about 1.5 cm to a pixel. Dots move in steps of 1 mm, but what can be
  seen is coarser.
- The saved 3D world (test) was measured with the app's own placing and does not move. Its live
  camera layers do.

## Layers

| Layer | File | What |
|---|---|---|
| domain | `model/CameraAlignment.kt` | corner and added dots per camera for corrected and fisheye, on/off |
| domain | `usecase/ManualAlign.kt` | starting dots, moving a dot or side, what is allowed, the warp maths, the top view's screen ↔ road, text form for saving |
| domain | `usecase/PinWarp.kt` | the added dots' bend: solving, baking, fold check (D175) |
| domain | `usecase/Outlines.kt` | each camera's outline and its 8 dots, from its own picture (D180) |
| domain | `repository/AlignmentStore.kt` | load, save, the unsaved draft |
| data | `align/PrefsAlignmentStore.kt` | preferences `alignment`, in the backup; `alignment_draft` for an edit not yet saved |
| domain | `usecase/AlignOrbit.kt` | the 3D mode: the bowl's shape, where a dot shows on it, the viewpoint, screen ↔ road, arrows |
| domain | `usecase/AlignDots.kt` | saving one dot at a time, and what is saved (D184) |
| ui | `AlignRender.kt` | reads the video frame with the video decoder and the GPU; draws the top view, the 3D bowl and the close-up (off screen, GLES 3), with the same camera shader and stitching as the views |
| ui | `AlignPlayer.kt` | plays the video into the same drawing for the result view (D185) |
| ui | `RealityGl.kt` | draws with a given alignment; only the reality view gives one |
| presentation | `align/AlignViewModel.kt`, `AlignScreen.kt`, `ResultPane.kt` | the editor and its result view |

## Editor

- Two ways of looking, chosen on the picture: **Top view** (the road from above) and **3D bowl** (D171:
  the reality view's bowl from any side). Both show one video moment (a slider picks it) and the same
  dots, outlines and joins; what is moved in one is moved in the other.
- A finger on a dot drags it along the surface (a road box dot beyond the flat road is drawn on the
  wall, where the line from its camera meets it).
- 3D bowl: elsewhere it turns the view round the car and up or
  down; two fingers zoom and move. Picking a camera turns the view to it. Arrows move as seen on the
  screen, along the car's own axes. The close-up is a narrow look from the same place.
- Top view: one finger on a dot or a side square drags it; on the road it moves the view; two fingers zoom.
- Camera chips; show this camera alone, with its two neighbours, or all four. The card with the dot
  is beside the picture on a wide screen (the car unit) and under it on a tall one.
- Card: the selected dot close up (this camera over its neighbour, half and half, with a cross), its
  x, y (and z up), 8 arrows, step 1 mm / 1 cm / 5 cm, reset dot, remove dot for an added one, or put
  back a moved outline dot.
- Added dots are numbered and are taken on the selected camera only, so none moves by a slip.
- Save dot · Save all · reset this camera · reset all (the resets ask first). Leaving with unsaved
  moves asks first. Every change is also kept as a draft on the device, so a car unit that loses power
  loses no dots; the editor brings them back as unsaved.
- **Export the dots** (D174): share, save or copy a small JSON file with the dots on screen (corrected
  and fisheye, the same for top view and 3D bowl), the added dots, the starting dots and the app version, so a good
  placing can be built into a later version. It is not part of the diagnostics report. When building
  it in: keep the starting dots as the warp's reference (`ManualAlign.DEFAULTS`) and ship the placed
  dots as the dots.
- On the reality view, **My alignment** on/off compares the two.
