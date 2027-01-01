#!/usr/bin/env python3
"""Kite Studio trial: one quad video in; a splat world, comparison pictures and videos out.

    python run.py <video.mp4> --out <folder>
"""

import argparse
import json
import os
import shutil
import sys
import threading
import time
import zipfile

import cv2
import numpy as np
import torch

# gsplat builds its renderer with 10 compilers at once unless told otherwise; use one a core.
os.environ.setdefault("MAX_JOBS", str(min(os.cpu_count() or 2, 4)))
# Its "please wait" animation writes hundreds of lines into a notebook. A plain terminal gets none.
os.environ["TERM"] = "dumb"

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from kite_studio import align, colour, frames, movers, poses, report, rig, things, train  # noqa: E402


def build_renderer(log, every=60):
    """gsplat compiles itself on first use. Say once a minute that it is still going."""
    log("building the renderer (took 4 minutes on a 4-core test machine)")
    built = threading.Event()

    def tick():
        minutes = 0
        while not built.wait(every):
            minutes += 1
            log(f"still building the renderer, {minutes} min so far")

    threading.Thread(target=tick, daemon=True).start()
    try:
        from gsplat.cuda._backend import _C  # noqa: F401
    finally:
        built.set()
    log("renderer ready")


def main(argv=None, render=train.gsplat_render, device=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("video", nargs="+", help="one drive: a video, several that follow on, or a folder of them")
    ap.add_argument("--out", default="out")
    ap.add_argument("--steps", type=int, help="training steps; set from the number of pictures when left out")
    ap.add_argument("--moments", type=int, default=400, help="the most moments of the drive to use")
    ap.add_argument("--move", type=float, default=3.0, help="picture movement between two moments, pixels")
    ap.add_argument("--drive", type=int, default=1, help="which drive to build, when the videos hold several")
    ap.add_argument("--start", type=float, default=0.0, help="begin this many seconds into the drive")
    ap.add_argument("--keep-moving", action="store_true", help="do not leave out people, vehicles and animals")
    ap.add_argument("--seconds", type=float, help="use only this much of it; all of it when left out")
    ap.add_argument("--align", help="the Adjust cameras export from the app, or a folder that holds it")
    ap.add_argument("--cameras", choices=("fitted", "measured"), default="fitted",
                    help="fitted: correct each camera's angles from the road; measured: leave them")
    args = ap.parse_args(argv)

    if device is None:
        if not torch.cuda.is_available():
            sys.exit("No NVIDIA graphics card. On Kaggle: Settings, Accelerator, GPU T4 x2, then run again.")
        device = "cuda"
    os.makedirs(args.out, exist_ok=True)
    work = os.path.join(args.out, "work")
    started = time.time()

    def log(message):
        line = f"[{(time.time() - started) / 60:5.1f} min] {message}"
        print(line, flush=True)
        with open(os.path.join(args.out, "log.txt"), "a") as f:  # survives a lost session
            f.write(line + "\n")

    if render is train.gsplat_render:
        # Built first, so that a machine that cannot build it says so at once.
        build_renderer(log)

    calibration = rig.load()
    found = frames.drives(frames.videos(args.video))
    for number, group in enumerate(found, 1):
        log(f"drive {number}: " + ", ".join(os.path.basename(f) for f in group))
    if not 1 <= args.drive <= len(found):
        sys.exit(f"There is no drive {args.drive}: the videos hold {len(found)}.")
    files = found[args.drive - 1]
    if len(found) > 1:
        log(f"building drive {args.drive} only; add --drive with its number for another")
    if args.start or args.seconds:
        log(f"only part of the drive: from second {args.start:g}, " + (f"{args.seconds:g} seconds" if args.seconds else "to the end"))
    kept = frames.select(files, step=args.move, limit=args.moments, start=args.start, seconds=args.seconds)
    log(f"{len(kept)} moments where the car had moved")
    # First, where the cameras really look: everything after is built on it.
    measured = calibration
    calibration, cameras = align.correct(calibration, kept, path=args.align, log=log, fit=args.cameras == "fitted")
    middle = kept[len(kept) // 2][1]
    joins = [align.seen_from_above(c, middle) for c in (measured, calibration)]
    cv2.imwrite(os.path.join(args.out, "joins.jpg"), np.hstack([joins[0], np.full((len(joins[0]), 12, 3), 255, np.uint8), joins[1]]))
    # Then the colour, so that everything after sees the four cameras as one.
    kept, calibration, colour_gains = colour.match(calibration, kept, log=log)
    views = rig.make_views(calibration)
    hidden, hidden_share, sighted, detections = {}, 0.0, {}, {}

    def seen(view, number, picture, boxes):
        detections[(view.name, number)] = boxes
        sighted.setdefault(number, []).extend(things.sight(view, number, picture, boxes, movers.KINDS))

    if not args.keep_moving:
        detector = movers.Detector(movers.fetch(work))
        hidden, hidden_share = movers.find(views, kept, detector, rig.render_view, log=log, seen=seen)
        log(f"left out {100 * hidden_share:.1f}% of the picture area: people, vehicles and animals")
    scene = poses.spaced(poses.solve(work, views, kept, log=log, hidden=hidden))
    log(f"pictures used from {scene.report['moments_used']} moments, at least 0.6 m apart")
    around = things.build(sighted, scene.car_path)
    log("found: " + (", ".join(f"{n} x {k}" for k, n in things.counts(around).items()) or "nothing"))
    # What surely stayed parked is built from the pictures, paint and shape; the rest are stand-ins.
    hidden = movers.unhide(hidden, detections, things.parked_boxes(around))
    stand_ins = [t for t in around if not t.parked]
    log(f"{len(around) - len(stand_ins)} parked vehicle(s) built from the real pictures, {len(stand_ins)} thing(s) drawn as stand-ins")

    learn, test = train.load_samples(scene, views, kept, device, hidden)
    settings = train.Settings.for_drive(len(learn), scene.report["path_length_m"], args.steps)
    unused = len(scene.shots) - len(learn) - len(test)
    log(f"learning from {len(learn)} pictures, keeping {len(test)} to test with"
        + (f"; {unused} not used, almost all of them hidden" if unused else ""))
    K = torch.tensor(rig.intrinsics(), dtype=torch.float32, device=device)
    trainer = train.Trainer(scene, learn, K, settings, render=render, device=device)
    trainer.run(log=log)

    log("comparing with the pictures it never saw")
    numbers = report.compare(trainer, test, args.out)
    numbers.update({"splats": len(trainer.params["means"]), "steps": settings.steps, "left_out_percent": round(100 * hidden_share, 1), "colour_gains": colour_gains, "cameras": cameras, "things": things.counts(around), "parked_from_pictures": len(around) - len(stand_ins), "camera_path": scene.report})
    report.save_ply(trainer.params, os.path.join(args.out, "splats.ply"))
    log("making the videos")
    report.replay(trainer, scene, views, kept, args.out)
    report.fly_through(trainer, scene, args.out, objects=stand_ins)
    report.chase(trainer, scene, calibration["body"], args.out, objects=stand_ins)
    report.around(trainer, scene, kept, calibration, args.out, objects=stand_ins)
    report.road_from_above(trainer, scene, args.out, objects=stand_ins)
    numbers["minutes"] = round((time.time() - started) / 60, 1)
    report.write(os.path.join(args.out, "report.json"), numbers)
    shutil.rmtree(work, ignore_errors=True)
    log("done")
    # One small file to fetch on a phone: everything but the splats.
    with zipfile.ZipFile(os.path.join(args.out, "results.zip"), "w") as z:
        for name in ("compare.jpg", "road.jpg", "joins.jpg", "report.json", "log.txt", "replay.mp4", "free.mp4", "car.mp4", "around.mp4"):
            z.write(os.path.join(args.out, name), name)
    print(json.dumps(numbers, indent=1))
    return numbers


if __name__ == "__main__":
    main()
