# Kite Studio

Makes a photorealistic splat world from the car's quad video (`docs/WORLD3D-PLAN.md`). It runs
where there is an NVIDIA graphics card; the car unit and the app stay offline.

State: **trial** (stage 2 of the plan). It answers whether the cameras are good enough.

## Run it on Kaggle

1. On kaggle.com: **Create → New Notebook → File → Import Notebook**, then give it
   `studio/kite-splat-trial.ipynb` (upload the file, or paste its GitHub address).
2. Session options: **Accelerator GPU T4 x2**, **Internet On**.
3. **Save Version → Save & Run All**. It then runs in the background. Do not use ▷ for the
   whole run: Kaggle stops a live session that is left alone, and its results are lost.
4. When the version shows as successful, its files are under **Output → trial**.

## Several recordings

Videos that carry on from one another are one drive; any other recording is a drive of its own. The
log lists them. The Studio builds one: `--drive 2` picks the second.

## Your own drive

Videos of your own stay private: never add them to this repository.

1. In the notebook: **Add Input → Upload → New Dataset**, choose the videos, keep it **Private**.
2. Run the Studio on the folder: `python run.py /kaggle/input --out /kaggle/working/trial`.
   It sorts the videos there by file name (the car unit names its files by the time).

About a minute of driving is the most that stays sharp. For a longer video, build one part:
`--start 70 --seconds 30` takes 30 seconds from 1:10. Choose slow, quiet road in even light.

**A whole video:** in the notebook write its name in `OWN` (for example `OWN = "Drive1"`). It is
built in 30-second parts, one world and one `…-results.zip` each. Each part takes about 40 to 50
minutes, so 3 minutes take about 4 to 5 hours. Several videos go in one run (`"Drive1 Drive2"`),
but Kaggle stops a run at 12 hours and gives about 30 GPU hours a week: two 3-minute videos a run,
so five videos are three runs and 20 to 25 hours.

**The camera dots.** In the app: Adjust cameras → Export the dots → Save file. Put the
`kite-alignment-….json` in the same dataset as the videos (or give `--align FILE` to `run.py`).

`joins.jpg` is one moment's road from above, each camera with a hard edge to the next: the cameras as
measured on the left, as used on the right. A drive of about a minute takes around an hour. **Output → trial → results.zip** holds the
pictures, numbers and videos (`road.jpg` is the road from straight above, where a painted line or a
kerb should run straight across the cameras; `car.mp4` is the drive seen from behind a see-through car; in `around.mp4` the
camera circles the car at three places, with the real camera's picture in the corner); `splats.ply` is the 3D world itself and is large.

## Several videos in one run

`python batch.py /kaggle/input Drive1 Drive2 Drive3 Drive4:90 Drive5 --seconds 15 --out /kaggle/working`

Each name finds a video (`Drive1` also finds `drive 1.ts`, a folder called `drive1`, or the first
video in a folder called `Drive 1 to 5`) and builds 15 seconds of it, from second 60
or from the number after the colon. Each one's results are `Drive1-results.zip` and so on, and
`summary.txt` says how each went. A video that fails does not stop the others. No new one is begun
if it would not finish before `--hours` (11; Kaggle stops a run at 12).

## What it does

`run.py` → moments while the car moves, every second frame, later thinned to 0.6 m apart (`frames.py`, `poses.py`) → where the cameras really look (`align.py`, D192): the owner's Adjust cameras dots, read exactly as the app reads them, then each camera's angles and focal length moved until two cameras put one spot of road in one place (`--cameras measured` turns the moving off; the notebook's short test builds the clip both ways, because only a training run can say which gives the better world) → the four cameras brought to one colour from the road two of them see, then shaded along each seam for what changes with distance, as the app does it (`colour.py`, D190) → eight flat views of each (`rig.py`, the
calibration in `calibration/quad-rig.json`, the same numbers as the app's `QuadRig.kt`) → camera
path with COLMAP (global mapper), the four cameras held as one rig, scale read from the road (`poses.py`) → splat
training with gsplat (`train.py`) → comparison pictures, numbers, videos, `.ply` (`report.py`).

One pretrained network (`movers.py`): a detector that finds people, vehicles and animals, which are
then left out while the camera path is solved (`--keep-moving` turns this off). Otherwise the loss
compares pixels and the start points come from geometry.

A vehicle that surely stayed parked (seen near, for a while, as we went past) is then shown again,
so that the world is built from its real pictures (D193). Everything else left out comes back in the
videos as solid shapes of its real size and build, where it stood or moved, in the colours the camera
saw (`things.py`). They are stand-ins: no camera sees their far side, and their distance is only as
good as the road is flat.

## Tests (no graphics card needed)

`python -m unittest discover -s studio/tests`
