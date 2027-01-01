"""Builds several videos one after another, by name, and keeps each one's results apart.

    python batch.py /kaggle/input Drive1 Drive2 Drive4:90 --seconds 15 --out /kaggle/working
    python batch.py /kaggle/input Drive1:all --seconds 30 --out /kaggle/working

Drive4:90 starts that video at second 90; the others start at --start. Drive1:all builds the
whole video, --seconds at a time: one world and one results file a part, because one world over a
long drive comes out blurred. A video that fails does not
stop the rest, and no new one is begun when the time left looks too short for it.
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time

import cv2

from kite_studio import frames

RUN = os.path.join(os.path.dirname(os.path.abspath(__file__)), "run.py")


def pattern(name):
    """Drive1 also means "drive 1", "drive_1" and "Drive-01", but never Drive10."""
    word, number = re.fullmatch(r"(.*?)[\s_-]*0*(\d*)", name.strip()).groups()
    if not number:
        return re.compile(re.escape(word), re.IGNORECASE)
    return re.compile(rf"{re.escape(word)}[\s_-]*0*{number}(?!\d)", re.IGNORECASE)


def videos_under(root):
    """Every folder under root with the videos in it, by name."""
    return {d: sorted(f for f in files if f.lower().endswith(frames.VIDEO_TYPES)) for d, _, files in os.walk(root)}


def find(root, name):
    """The video called name under root, or else the videos of a folder called so, or else that
    number's video in a folder that holds several, called like "Drive 1 to 5"."""
    wanted = pattern(name)
    word, number = re.fullmatch(r"(.*?)[\s_-]*0*(\d*)", name.strip()).groups()
    several = re.compile(rf"{re.escape(word)}[\s_-]*\d+(?:[\s_-]*to[\s_-]*|\s*-\s*)\d+(?!\d)", re.IGNORECASE)
    another = re.compile(rf"{re.escape(word)}[\s_-]*\d", re.IGNORECASE)  # some other Drive's name

    def is_it(text):
        return wanted.match(text) and not several.match(text)

    videos = videos_under(root)
    folders = sorted(videos)
    named = {}
    for folder in folders:
        for f in videos[folder]:
            if is_it(f):
                named.setdefault(f, os.path.join(folder, f))  # the same video in two datasets counts once
    if named:
        return [named[f] for f in sorted(named)]
    for folder in folders:
        files = videos[folder]
        if files and is_it(os.path.basename(folder)) and not any(another.match(f) for f in files):
            return [os.path.join(folder, f) for f in files]
    for folder in folders:
        files = videos[folder]
        if number and several.match(os.path.basename(folder)) and 0 < int(number) <= len(files):
            return [os.path.join(folder, files[int(number) - 1])]
    return []


def seconds_of(files):
    """How long a drive is. The frames are counted: the car unit's files do not say truly."""
    total = 0.0
    for path in files:
        video = cv2.VideoCapture(path)
        rate = video.get(cv2.CAP_PROP_FPS) or 25.0
        count = 0
        while video.grab():
            count += 1
        video.release()
        total += count / rate
    return total


def parts(length, seconds, shortest=8.0):
    """(start, seconds) for each part of a drive `length` seconds long. A short end goes to the
    part before it."""
    starts = [i * seconds for i in range(max(1, int(length // seconds)))]
    if length - (starts[-1] + seconds) >= shortest:
        starts.append(starts[-1] + seconds)
    return [(s, seconds if n < len(starts) - 1 else max(seconds, length - s)) for n, s in enumerate(starts)]


def run_studio(command):
    return subprocess.run(command).returncode


def main(argv=None, run=run_studio, clock=time.time):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("root", help="the folder that holds the videos")
    ap.add_argument("names", nargs="+", help="video names, each optionally with :second to start at, or :all")
    ap.add_argument("--start", type=float, default=60.0, help="second to start each video at")
    ap.add_argument("--seconds", type=float, default=15.0, help="how much of each video to build")
    ap.add_argument("--out", default="out")
    ap.add_argument("--hours", type=float, default=11.0, help="Kaggle stops a run at 12")
    ap.add_argument("--cameras", choices=("fitted", "measured"), default="fitted", help="passed on to run.py")
    args = ap.parse_args(argv)

    os.makedirs(args.out, exist_ok=True)
    started, longest, lines = clock(), 0.0, []

    def note(name, text):
        lines.append(f"{name}: {text}")
        print(f"=== {lines[-1]}", flush=True)
        with open(os.path.join(args.out, "summary.txt"), "w") as f:  # survives a stopped run
            f.write("\n".join(lines) + "\n")

    for folder, files in sorted(videos_under(args.root).items()):  # for the log, if a name finds nothing
        for f in files:
            print(f"=== there is: {os.path.relpath(os.path.join(folder, f), args.root)}", flush=True)

    jobs = []  # (label, files, start, seconds)
    for item in args.names:
        name, _, at = item.partition(":")
        files = find(args.root, name)
        if not files:
            jobs.append((name, None, 0.0, 0.0))  # said in its turn
        elif at.lower() == "all":
            length = seconds_of(files)
            cut = parts(length, args.seconds)
            print(f"=== {name}: {length:.0f} seconds, in {len(cut)} parts", flush=True)
            jobs += [(f"{name}-part{n}", files, start, long) for n, (start, long) in enumerate(cut, 1)]
        else:
            jobs.append((name, files, float(at) if at else args.start, args.seconds))

    for label, files, start, long in jobs:
        if files is None:
            note(label, "no video of this name")
            continue
        if longest and clock() - started + 1.2 * longest > args.hours * 3600:
            note(label, "not begun, too little time left: run it next time")
            continue
        out = os.path.join(args.out, label)
        shutil.rmtree(out, ignore_errors=True)
        print(f"=== {label}: {', '.join(os.path.basename(f) for f in files)}, from second {start:g}", flush=True)
        began = clock()
        # the Adjust cameras export, if one was uploaded with the videos, is found under the same folder
        code = run([sys.executable, RUN, *files, "--start", f"{start:g}", "--seconds", f"{long:g}", "--align", args.root, "--cameras", args.cameras, "--out", out])
        longest = max(longest, clock() - began)
        shutil.rmtree(os.path.join(out, "work"), ignore_errors=True)  # large, and left behind by a failure
        results = os.path.join(out, "results.zip")
        if code != 0 or not os.path.exists(results):
            note(label, f"failed; its log is {os.path.join(out, 'log.txt')}")
            continue
        shutil.copyfile(results, os.path.join(args.out, f"{label}-results.zip"))
        with open(os.path.join(out, "report.json")) as f:
            numbers = json.load(f)
        note(label, f"done in {numbers['minutes']} min, {numbers['psnr_db']} dB (road {numbers['road_psnr_db']}), "
             f"download {label}-results.zip")

    print("\n" + "\n".join(lines), flush=True)
    return lines


if __name__ == "__main__":
    main()
