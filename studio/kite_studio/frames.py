"""Reads a quad video and keeps a moment each time the car has moved far enough.

A still car gives no new viewpoints, so those frames are skipped.
"""

import itertools
import os

import cv2
import numpy as np

VIDEO_TYPES = (".mp4", ".mov", ".mkv", ".avi", ".ts")


def videos(paths):
    """The video files named, in order. A folder stands for every video in it or below it,
    sorted by file name (the car unit names its files by the time)."""
    out = []
    for path in paths:
        if not os.path.isdir(path):
            out.append(path)
            continue
        found = [os.path.join(d, f) for d, _, files in os.walk(path) for f in files if f.lower().endswith(VIDEO_TYPES)]
        out.extend(sorted(found, key=os.path.basename))
    if not out:
        raise ValueError(f"no videos in {paths}")
    return out


def _ends(path):
    """The first and the last frame of a video, small and grey."""
    video = cv2.VideoCapture(path)
    if not video.isOpened():
        raise ValueError(f"cannot open the video {path}")
    ok, first = video.read()
    if not ok:
        raise ValueError(f"no frames in {path}")
    last = first
    while video.grab():
        ok, frame = video.retrieve()
        if ok:
            last = frame
    video.release()
    return [cv2.cvtColor(cv2.resize(f, (160, 90), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY) for f in (first, last)]


def drives(files, alike=0.75):
    """Groups videos that carry on from one another. A video that begins with a different picture
    from the one the last ended with is a drive of its own.

    Measured: two files of one drive, 0.9 to 1.0; unrelated recordings, 0.5 to 0.65.
    """
    out, previous = [], None
    for path in files:
        first, last = _ends(path)
        joins = previous is not None and np.corrcoef(previous.ravel(), first.ravel())[0, 1] >= alike
        if joins:
            out[-1].append(path)
        else:
            out.append([path])
        previous = last
    return out


def motion(prev, cur):
    """How far the picture moved between two 320x180 grey quad frames, in pixels.

    Looks at the lower half of the front and rear quarters and takes the larger median: what
    the cameras looking along the road see of our own movement.
    """
    moved = []
    for x0 in (0, 160):  # front, rear quarters of the small frame (top row)
        a = prev[30:80, x0 + 25 : x0 + 135]
        b = cur[30:80, x0 + 25 : x0 + 135]
        flow = cv2.calcOpticalFlowFarneback(a, b, None, 0.5, 3, 15, 3, 5, 1.1, 0)
        moved.append(float(np.median(np.hypot(flow[..., 0], flow[..., 1]))))
    return max(moved)


def read(paths, start=0.0, seconds=None):
    """The frames of one drive: one video, or several that follow on from each other.

    start and seconds pick a part of it, for a drive too long to build in one go.
    """
    video = cv2.VideoCapture(paths[0])
    rate = video.get(cv2.CAP_PROP_FPS) or 25.0
    video.release()
    first = round(start * rate)
    last = None if seconds is None else first + round(seconds * rate)
    return itertools.islice(_frames(paths), first, last)


def _frames(paths):
    for path in paths:
        video = cv2.VideoCapture(path)
        if not video.isOpened():
            raise ValueError(f"cannot open the video {path}")
        while True:
            ok, frame = video.read()
            if not ok:
                break
            yield frame if frame.shape[:2] == (720, 1280) else cv2.resize(frame, (1280, 720), interpolation=cv2.INTER_AREA)
        video.release()


def due(moved, since, step, soonest=2, latest=2):
    """Whether to keep this frame: the picture moved `moved` pixels in `since` frames.

    How far the picture moved says nothing about the metres driven (a sunlit plain road shows
    little movement even at speed), and a world built from a picture every 2 m is much blurrier
    than one from a picture every 0.6 m. So while the car moves at all, a moment is kept every
    `latest` frames; poses.spaced drops those that turn out to be too close together.
    """
    if since < soonest:
        return False
    return moved >= step or (since >= latest and moved >= step / 3)


def select(paths, step=3.0, limit=400, start=0.0, seconds=None):
    """Returns [(frame number, 1280x720 BGR picture)] for the moments worth keeping.

    Frame numbers run on from one video to the next.

    step: how much the small picture must have moved since the last kept moment.
    limit: the most moments kept; when more qualify, they are thinned evenly.
    """
    kept, prev, moved, last = [], None, 0.0, 0
    for n, frame in enumerate(read([paths] if isinstance(paths, str) else paths, start, seconds)):
        small = cv2.cvtColor(cv2.resize(frame, (320, 180), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
        if prev is None:
            kept.append((n, frame))
        else:
            d = motion(prev, small)
            moved += d if d > 0.15 else 0.0  # less than this is noise on a standing car
            if due(moved, n - last, step):
                kept.append((n, frame))
                moved, last = 0.0, n
        prev = small
    if not kept:
        raise ValueError(f"no frames in {paths} from second {start:g}: is the start past the end of this drive?")
    if len(kept) > limit:
        pick = np.linspace(0, len(kept) - 1, limit).round().astype(int)
        kept = [kept[i] for i in pick]
    return kept
