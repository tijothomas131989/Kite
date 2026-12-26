#!/usr/bin/env bash
# Photoreal reality view prototype (D88). Needs python3 with numpy and Pillow, ffmpeg,
# kotlinc (for the motion track) and the development clip. Everything is written to a
# work folder, never into the app.
#   tools/reality/run.sh [work-folder]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
WORK="${1:-/tmp/kite-reality}"; mkdir -p "$WORK/real/frames"; cd "$WORK"
CLIP="$ROOT/dev-assets/footage/360-quad-19s.mp4"
# 1. Frames (full 1280x720) and the 640x360 gray stream for the motion track.
[ -f real/frames/f0001.jpg ] || ffmpeg -loglevel error -y -i "$CLIP" -q:v 3 real/frames/f%04d.jpg
[ -f real/gray640.raw ] || ffmpeg -loglevel error -y -i "$CLIP" -vf scale=640:360,format=gray -f rawvideo real/gray640.raw
# 2. Motion track from the same Kotlin code the app runs (FootageMotion).
if [ ! -f real/track.csv ]; then
  kotlinc "$ROOT/app/src/main/java/app/kite/probe/domain/usecase/FootageMotion.kt" "$HERE/Track.kt" -include-runtime -d real/track.jar
  java -jar real/track.jar real/gray640.raw real/track.csv
fi
cp "$HERE"/*.py real/
# 3. Lens circles, still-pixel mask, 16 flat views, drone video.
python3 - <<'PY'
import numpy as np, glob
from PIL import Image
fs=sorted(glob.glob('real/frames/*.jpg'))
acc=None
for f in fs[::20]:
    a=np.asarray(Image.open(f).convert('L'),dtype=np.float32); acc=a if acc is None else np.maximum(acc,a)
Image.fromarray(acc.astype(np.uint8)).save('real/max.png')
PY
python3 real/fit.py
python3 real/mask.py
python3 real/split16.py 400
python3 real/world.py 2 real/vid
ffmpeg -loglevel error -y -framerate 12.5 -i real/vid/v%04d.jpg -c:v libx264 -pix_fmt yuv420p -crf 23 reality-drone.mp4
echo "Done: $WORK/reality-drone.mp4 and $WORK/real/split16_400.jpg"
