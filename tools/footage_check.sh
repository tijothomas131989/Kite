#!/usr/bin/env bash
# Footage check (D95): the device's own video path (decoder, GPU frames, FootageMotion) on the
# development clip, on a CI emulator. Writes OUT/motioncheck.log and OUT/gray_*.pgm, then
# tools/footage_check.py compares them with the same clip read on the computer.
# Usage: tools/footage_check.sh APK OUT_DIR
set -u
APK="$1"; OUT="$2"
PKG=app.kite.drive
ACT=$PKG/app.kite.probe.MainActivity
CLIP=dev-assets/footage/360-quad-19s.mp4
mkdir -p "$OUT"
adb wait-for-device
adb install -r -g "$APK" || exit 1
# Start once so the app's files folder exists, then copy the clip in while it is stopped.
timeout 60 adb shell am start -S -W -n "$ACT" > /dev/null || echo "am start did not return"
sleep 5
adb shell am force-stop $PKG
timeout 120 adb push "$CLIP" /data/local/tmp/footage.mp4 > /dev/null || exit 1
# One word per argument: adb shell joins them, so a quoted "sh -c '…'" would split on the device.
timeout 30 adb shell run-as $PKG mkdir -p files/shot || exit 1
timeout 60 adb shell run-as $PKG cp /data/local/tmp/footage.mp4 files/shot/footage.mp4 || exit 1
timeout 30 adb shell run-as $PKG ls -l files/shot
timeout 20 adb logcat -c || true
timeout 60 adb shell am start -W -n "$ACT" --es motion_check shot/footage.mp4 > /dev/null || echo "am start did not return"
for i in $(seq 1 200); do
  timeout 15 adb logcat -d -s Kite/motioncheck:I | grep -qE "Motion check (done|failed)" && break
  sleep 3
done
timeout 30 adb logcat -d -s Kite/motioncheck:I Kite/footage:I > "$OUT/motioncheck.log"
cat "$OUT/motioncheck.log"
for f in gray_050.pgm gray_300.pgm; do
  timeout 60 adb exec-out run-as $PKG cat "files/shot/$f" > "$OUT/$f" || echo "no $f"
done
# World check (D102): the whole world path as the reality view runs it; its splats come back
# for a render on the computer.
timeout 20 adb logcat -G 16M || true
timeout 20 adb logcat -c || true
timeout 60 adb shell am start -S -W -n "$ACT" --es world_check shot/footage.mp4 > /dev/null || echo "am start did not return"
for i in $(seq 1 330); do
  timeout 15 adb exec-out run-as $PKG cat files/shot/worldcheck.txt 2>/dev/null | grep -qE "World check (done|failed)" && break
  sleep 5
done
timeout 30 adb logcat -d -s Kite/worldcheck:I Kite/world:I Kite/footage:I > "$OUT/worldcheck.log"
cat "$OUT/worldcheck.log"
timeout 30 adb exec-out run-as $PKG cat files/shot/worldcheck.txt >> "$OUT/worldcheck.log" || echo "no worldcheck.txt"
echo "--- worldcheck.txt"; timeout 30 adb exec-out run-as $PKG cat files/shot/worldcheck.txt || true
for f in splats.bin track.csv; do
  timeout 120 adb exec-out run-as $PKG cat "files/shot/$f" > "$OUT/$f" || echo "no $f"
done
ls -l "$OUT"
