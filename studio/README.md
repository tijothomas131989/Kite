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

## What it does

`run.py` → moments where the car moved (`frames.py`) → eight flat views of each (`rig.py`, the
calibration in `calibration/quad-rig.json`, the same numbers as the app's `QuadRig.kt`) → camera
path with COLMAP, the four cameras held as one rig, scale read from the road (`poses.py`) → splat
training with gsplat (`train.py`) → comparison pictures, numbers, videos, `.ply` (`report.py`).

No pretrained network: the loss compares pixels, the start points come from geometry.

## Tests (no graphics card needed)

`python -m unittest discover -s studio/tests`
