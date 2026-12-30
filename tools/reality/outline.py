"""Where our own car is in each lens's picture (D134), for QuadRig's OUTLINES.

The glossy paint mirrors the road, so it never looks still; its edges do stay put. Over some
eighty moving frames of a clip, the mean edge (direction and size) traces the body exactly.
Run from a folder holding <clip>/frames and <clip>/track.csv for the clips real, clipb and
clipc:  python outline.py   — prints the Kotlin lines. Needs numpy and opencv."""
import csv, glob, warnings
import cv2
import numpy as np

CLIPS = ('real', 'clipb', 'clipc')
STRONG = 60.0


def strength(clip):
    """The lasting edge at each pixel of the 640 × 360 picture (quarters 320 × 180)."""
    rows = list(csv.DictReader(open(f'{clip}/track.csv')))
    n = min(len(glob.glob(f'{clip}/frames/*.jpg')), len(rows))
    at = np.array([[float(r['x']), float(r['y'])] for r in rows[:n]])
    idx = [0]
    for i in range(1, n):
        if np.hypot(*(at[i] - at[idx[-1]])) > 0.15:
            idx.append(i)
    idx = idx[::max(1, len(idx)//80)]
    st = [cv2.resize(cv2.imread(f'{clip}/frames/f{i+1:04d}.jpg', 0), (640, 360)).astype(np.float32) for i in idx]
    gx = np.mean([cv2.Sobel(f, cv2.CV_32F, 1, 0) for f in st], 0)
    gy = np.mean([cv2.Sobel(f, cv2.CV_32F, 0, 1) for f in st], 0)
    return np.hypot(gx, gy)


def first_edges(s):
    """Per quarter, per column: the first lasting edge from the middle down (-1: none)."""
    out = []
    for ox, oy in ((0, 0), (320, 0), (0, 180), (320, 180)):
        strong = (s[oy:oy+180, ox:ox+320] > STRONG).astype(np.uint8)
        strong[:81] = 0
        strong[177:] = 0
        strong[:, :3] = 0
        strong[:, 317:] = 0
        out.append(np.where(strong.any(0), strong.argmax(0), -1))
    return out


if __name__ == '__main__':
    lines = [first_edges(strength(c)) for c in CLIPS]
    # Camera, the columns where the car shows, and the rows its edge may be on (half-size pixels).
    for cam, spans, band in ((1, [(2, 114), (232, 317)], (88, 178)), (2, [(3, 317)], (95, 172)), (3, [(3, 317)], (95, 172))):
        for x0, x1 in spans:
            T = np.array([[a[cam][x] if band[0] <= a[cam][x] <= band[1] else np.nan for x in range(x0, x1)] for a in lines], float)
            with warnings.catch_warnings():
                warnings.simplefilter('ignore')
                med = np.nanmedian(T, 0)
            ok = ~np.isnan(med)
            xs = np.arange(x0, x1)
            med = np.interp(xs, xs[ok], med[ok])
            smooth = [np.median(med[max(0, i-7):i+8]) for i in range(len(med))]
            pts = [(int(2*xs[i]), int(round(2*smooth[i]))) for i in np.unique(np.r_[np.arange(0, len(xs), 16), len(xs)-1])]
            if pts[0][0] <= 8:
                pts = [(0, pts[0][1])] + pts
            if pts[-1][0] >= 630:
                pts = pts + [(640, pts[-1][1])]
            print(f'        {cam} to intArrayOf({", ".join(f"{x}, {y}" for x, y in pts)}),')
