#!/usr/bin/env bash
# Store screenshots from the real app on a CI emulator (D41).
# Usage: tools/shots.sh APK OUT_DIR phone|tablet|car853|car1024|tv
#   car853  = the car unit of field report 1: 1280x720 px at 240 dpi = 853x480 dp
#   car1024 = a 1024x600 head unit at 160 dpi (plan step 1.10)
#   tv      = an Android TV emulator, 1920x1080
# The debug build reads screenshot extras (ui/ScreenshotHook.kt): sample
# papers and expenses, the demo car, and which screen to open.
set -u
APK="$1"; OUT="$2"; KIND="$3"
PKG=app.kite.drive
ACT=$PKG/app.kite.probe.MainActivity
mkdir -p "$OUT"

adb wait-for-device
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
case "$KIND" in
  tablet) adb shell wm density 240 ;;
  car853) adb shell wm size 1280x720; adb shell wm density 240 ;;
  car1024) adb shell wm size 1024x600; adb shell wm density 160 ;;
  tv) : ;; # the TV image's own size and density
  *) adb shell wm density 420 ;;
esac
adb shell wm size
adb shell wm density

# Clean status bar: fixed clock, full battery, no notifications.
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0930
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
# Home hides the system bars on wide screens (plan 3.12). Android's one-time
# "Viewing full screen" tip would cover the screenshots, so mark it as seen.
adb shell settings put secure immersive_mode_confirmations confirmed

adb install -r -g "$APK" || exit 1

shot() { # name, wait seconds, extras...
  local name="$1" wait="$2"; shift 2
  adb shell am start -S -W -n "$ACT" "$@" > /dev/null
  sleep "$wait"
  adb exec-out screencap -p > "$OUT/$name.png"
  echo "shot $name: $(python3 -c "import struct,sys;d=open(sys.argv[1],'rb').read(24);print(struct.unpack('>II',d[16:24]))" "$OUT/$name.png")"
}

# 1. Welcome and consent screen (first start).
shot 00-welcome 4 --es shot_welcome reset
# Seed once; later starts keep the sample data on disk.
# Dashboard: the demo car reaches 60 km/h between 20 s and 40 s of its loop.
shot 01-dashboard 27 --ez shot_seed true --es shot_screen DASHBOARD
shot 02-papers 6 --ez shot_seed true --es shot_screen PAPERS
shot 03-expenses 6 --ez shot_seed true --es shot_screen EXPENSES
shot 03b-files 6 --ez shot_seed true --es shot_screen FILES
shot 04-health 12 --ez shot_seed true --es shot_screen HEALTH
shot 05-themes 5 --ez shot_seed true --es shot_screen THEMES
shot 06-dashboard-racing 27 --ez shot_seed true --es shot_screen DASHBOARD --ei shot_theme 2
shot 07-more 5 --ez shot_seed true --es shot_screen SETTINGS --ei shot_theme 0
# Settings → Maps (D57): downloads in the Play build, map files in both.
shot 21-maps 6 --ez shot_seed true --es shot_screen MAPS
# Settings → Backup and restore (plan 4.1).
shot 22-backup 5 --ez shot_seed true --es shot_screen BACKUP
shot 23-profile 5 --ez shot_seed true --es shot_screen PROFILE
# Settings → Car check (one button, test details) and Settings → Diagnostics.
shot 27-car-check 6 --ez shot_seed true --es shot_screen CAR_CHECK
shot 28-diagnostics 5 --ez shot_seed true --es shot_screen DIAGNOSTICS
# The same page scrolled to its charts and report buttons (D173).
read -r DW DH <<< "$(adb shell wm size | tr -d '\r' | awk -F'[ x]' '/size/{a=$3; b=$4} END{print a" "b}')"
case "$KIND" in phone|tv) ;; *) if [ "$DW" -lt "$DH" ]; then t=$DW; DW=$DH; DH=$t; fi ;; esac
timeout 20 adb shell input swipe $((DW / 2)) $((DH * 4 / 5)) $((DW / 2)) $((DH / 5)) 600; sleep 3
adb exec-out screencap -p > "$OUT/28b-diagnostics-charts.png"
echo "shot 28b-diagnostics-charts"
# Settings → Connect to family (D71).
shot 26-family 5 --ez shot_seed true --es shot_screen FAMILY
# Car settings: plate with its RTO, the car picked from Kite's list (plan 4.4–4.5, D63).
shot 24-car 5 --ez shot_seed true --es shot_screen CAR_PROFILE
# The same screen scrolled to the car card and its colour cards (D64).
SIDE=$(adb shell wm size | tr -d '\r' | awk -F'[ x]' '/size/{a=$3; b=$4} END{print (a<b)?a:b}')
for _ in 1 2; do adb shell input swipe $((SIDE/2)) $((SIDE*3/4)) $((SIDE/2)) $((SIDE/6)) 500; sleep 1; done
sleep 2
adb exec-out screencap -p > "$OUT/25-car-colours.png"
echo "shot 25-car-colours"

# OBD connect wizard (plan 2.6) on every screen: USB cable at "Find", Bluetooth after the type step.
shot 08b-obd-usb 6 --ez shot_seed true --es shot_screen OBD_HELPER --es shot_obd usb
shot 08c-obd-bluetooth 6 --ez shot_seed true --es shot_screen OBD_HELPER --es shot_obd bluetooth

# Layout checks for car units and TV (plan step 1.10): the OBD helper and Screen layout.
case "$KIND" in
  car853|car1024|tv)
    shot 08-obd-helper 6 --ez shot_seed true --es shot_screen OBD_HELPER
    shot 09-screen-layout 5 --ez shot_seed true --es shot_screen SCREEN_LAYOUT
    shot 18-map-page 8 --ez shot_seed true --es shot_screen MAP
    shot 19-papers-in-health 8 --ez shot_seed true --es shot_screen PAPERS
    ;;
  phone)
    # Phones have no swipe pages: Map opens from the heading row on Home (plan 3.10).
    shot 18-map-page 8 --ez shot_seed true --es shot_screen MAP
    ;;
esac

# TV remote smoke test (plan 3.11): from Home, D-pad left until the page changes.
# The first press only puts focus on Home; at its left edge the next opens Map.
if [ "$KIND" = tv ]; then
  adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen DASHBOARD > /dev/null
  sleep 8
  for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_LEFT; sleep 1; done
  sleep 2
  adb exec-out screencap -p > "$OUT/20-dpad-left-to-map.png"
  echo "shot 20-dpad-left-to-map"
fi

# The Home detail cards (plan 3.4): all 8 on the car unit's size, two on the others.
case "$KIND" in
  car853) CARDS="ENGINE FUEL TEMPS TRIP ELECTRICAL MOTION CAMERAS CODES" ;;
  car1024|tv) CARDS="ENGINE CODES" ;;
  phone) CARDS="ENGINE" ;;
  *) CARDS="" ;;
esac
n=10
for c in $CARDS; do
  shot "$n-card-$(echo "$c" | tr 'A-Z' 'a-z')" 12 --ez shot_seed true --es shot_screen DASHBOARD --es shot_card "$c"
  n=$((n + 1))
done

# Reality view (D86): the owner's 19 s 360° clip from dev-assets/ (never in the APK) is copied
# into the debug app's files, opened, read, then shown paused at a few moments of the drive.
reality_at() { # name, seconds, extras...
  local name="$1" t="$2"; shift 2
  # Every adb call has a time limit: on a busy emulator one can hang for good (seen in CI, D89).
  timeout 20 adb logcat -c || echo "logcat -c did not return"
  # Single top: a running Kite gets the new moment in onNewIntent (without it Android only brings the task forward).
  timeout 60 adb shell am start -W --activity-single-top -n "$ACT" "$@" --es shot_screen REALITY --ef shot_reality_at "$t" || echo "am start did not return"
  for i in $(seq 1 90); do
    timeout 15 adb logcat -d -s Kite/shot:I | grep -q "Reality view at $t" && break
    sleep 2
  done
  timeout 15 adb logcat -d -s Kite/shot:I Kite/footage:I | tail -n 4
  sleep 5
  timeout 30 adb exec-out screencap -p > "$OUT/$name.png" || echo "screencap did not return"
  echo "shot $name"
}
# Reality view shots: off unless REALITY_SHOTS=1. Every CI emulator (phone, tablet, car, TV) died
# on the reality view's GPU work in its software GPU; real tablets run it (D91).
case "${REALITY_SHOTS:-0}:$KIND" in
  1:tablet)
    CLIP=dev-assets/footage/360-quad-19s.mp4
    if [ -f "$CLIP" ]; then
      adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen DASHBOARD > /dev/null
      sleep 3
      adb exec-in run-as $PKG sh -c 'mkdir -p files/shot && cat > files/shot/footage.mp4' < "$CLIP" \
        || { adb push "$CLIP" /data/local/tmp/footage.mp4 && adb shell run-as $PKG sh -c 'mkdir -p files/shot && cp /data/local/tmp/footage.mp4 files/shot/footage.mp4'; }
      # A night-style copy of the clip (D89), copied the same way while the app is stopped.
      NIGHT=dev-assets/footage/360-quad-night-8s.mp4
      HAVE_NIGHT=""
      # adb push, not exec-in: a second exec-in hung adb on some emulators.
      if [ -f "$NIGHT" ] && timeout 120 adb push "$NIGHT" /data/local/tmp/night.mp4 > /dev/null \
        && timeout 60 adb shell run-as $PKG cp /data/local/tmp/night.mp4 files/shot/night.mp4; then HAVE_NIGHT=1; fi
      adb shell run-as $PKG ls -l files/shot
      adb shell am force-stop $PKG
      # The emulators' software GPU stalls on the full view: draw at most 45 % of the pixels here.
      reality_at 30-reality-reversing 3.0 --ez shot_seed true --es shot_footage shot/footage.mp4 --ef shot_reality_scale 0.45
      reality_at 31-reality-stopped 8.0
      reality_at 32-reality-turning 13.0
      reality_at 33-reality-driving 17.5
      # Full screen (D89), then back to the page for the readout.
      reality_at 35-reality-full 13.0 --ez shot_reality_full true
      reality_at 33-reality-driving 17.5 --ez shot_reality_full false
      # The readout under the pictures: speed, turn, path and what the video shows.
      timeout 20 adb shell input swipe 500 500 500 80 800
      sleep 3
      timeout 30 adb exec-out screencap -p > "$OUT/34-reality-details.png"
      echo "shot 34-reality-details"
      # The same clip made dark like night video: the colour fix (D89) should bring it up.
      if [ -n "$HAVE_NIGHT" ]; then
        reality_at 36-reality-night 7.0 --es shot_footage shot/night.mp4
      fi
    else
      echo "::warning::$CLIP missing, no reality view screenshots"
    fi
    ;;
esac

# Home with the camera behind (the emulator's own camera): the picture must reach every edge
# behind the icons. Last but for the reality shots, since it changes the view Home keeps.
case "$KIND" in
  tablet|car853)
    shot 40-home-camera 12 --ez shot_seed true --es shot_screen DASHBOARD --es shot_home_view CAMERAS
    ;;
esac

# The camera alignment editor (D168) on the development clip: the real view, then the editor's layout
# on the car unit's size and a phone, a camera moved, saved and read back. No demo car (it moves,
# and the editor waits for a parked car). Buttons are found by name, so the layout can change.
tap() { # text or description, times
  local at
  # The emulator's software GPU can be slow enough for Android to offer to close the app: wait it out.
  [ "$1" = Wait ] || tap Wait > /dev/null 2>&1 || true
  timeout 30 adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
  # The first that says so; with TAP=last, the last (the editor's two views have the same chips).
  at=$(timeout 15 adb exec-out cat /sdcard/ui.xml | python3 -c '
import re,sys
want=sys.argv[1]
found=[]
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    a=dict(re.findall(r"([\w-]+)=\"([^\"]*)\"", n))
    if want in (a.get("text"), a.get("content-desc")):
        x0,y0,x1,y1=map(int,re.findall(r"\d+", a["bounds"]))
        found.append(((x0+x1)//2,(y0+y1)//2))
if found: print(*found[-1 if sys.argv[2]=="last" else 0])' "$1" "${TAP:-first}")
  if [ -z "$at" ]; then echo "::warning::No '$1' on screen"; return 1; fi
  for _ in $(seq 1 "${2:-1}"); do timeout 15 adb shell input tap $at; sleep 0.3; done
}
case "$KIND" in
  car853|phone)
    CLIP=dev-assets/footage/360-quad-19s.mp4
    if [ -f "$CLIP" ] && timeout 120 adb push "$CLIP" /data/local/tmp/footage.mp4 > /dev/null \
      && timeout 30 adb shell run-as $PKG mkdir -p files/shot \
      && timeout 60 adb shell run-as $PKG cp /data/local/tmp/footage.mp4 files/shot/footage.mp4; then
      # Plays to 8 s and pauses; then the 3D view as the app places the cameras (before), the editor,
      # a camera moved and saved (after), and "My alignment" off again (compare).
      adb shell am force-stop $PKG
      reality_at 50-reality-align-real 8.0 --es shot_footage shot/footage.mp4 --ef shot_reality_scale 0.2
      timeout 15 adb logcat -d -s Kite/reality:I | grep "Colour matching"
      SIZE=$(adb shell wm size | tr -d '\r' | awk -F'[ x]' '/size/{a=$3; b=$4} END{print (a>b)?a" "b:b" "a}')
      [ "$KIND" = phone ] && SIZE=$(echo "$SIZE" | awk '{print $2" "$1}')
      read -r W H <<< "$SIZE"
      down() { timeout 20 adb shell input swipe $((W / 8)) $((H * 4 / 5)) $((W / 8)) $((H / 5)) 600; sleep 2; }
      up() { for _ in 1 2; do timeout 20 adb shell input swipe $((W / 8)) $((H / 3)) $((W / 8)) $((H * 9 / 10)) 300; sleep 1; done; sleep 2; }
      grab() { timeout 30 adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
      # The editor over the real view (cheap to draw): a moved camera, the fisheye picture, saved, and
      # the editor again after a restart. The 3D drone view is left out: a frame of it takes seconds on
      # the emulator's software GPU and the app stops answering.
      down; tap "Adjust cameras" && sleep 10 && grab 52-reality-align-editor
      timeout 15 adb logcat -d -s Kite/align:I Kite/footage:I | tail -n 25
      tap "Right" && tap "Up" 20 && sleep 4 && grab 53-reality-align-moved
      # A dot added inside the right camera's picture, about 1.9 m right of the car, then dragged
      # (D175); then the dot at the top of that camera's outline, 5.8 m out, pulled in (D180). The
      # top view shows 17 m across its smaller side, the car in its middle.
      # The dot just moved is saved by itself (D184); the result view beside it plays (D185).
      tap "Save dot" && sleep 2 && grab 53a-reality-align-dot-saved
      tap "Play" && sleep 5 && grab 53e-reality-align-result-playing && tap "Pause" && sleep 2
      TAP=last tap "3D bowl" && sleep 8 && grab 53f-reality-align-result-bowl
      TAP=last tap "Top view" && sleep 3
      if tap "＋ Add dot"; then
        read -r PX PY SPAN <<< "$(timeout 15 adb exec-out cat /sdcard/ui.xml | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    a=dict(re.findall(r"([\w-]+)=\"([^\"]*)\"", n))
    if a.get("content-desc","").startswith("Road from above"):
        x0,y0,x1,y1=map(int,re.findall(r"\d+", a["bounds"]))
        print((x0+x1)//2,(y0+y1)//2,min(x1-x0,y1-y0)); break')"
        if [ -n "${SPAN:-}" ]; then
          AT=$((PX + SPAN * 112 / 1000))
          timeout 15 adb shell input tap $AT $PY; sleep 3
          timeout 20 adb shell input swipe $AT $PY $AT $((PY - SPAN / 34)) 900
          sleep 4; grab 53b-reality-align-dot
          OUT_X=$((PX + SPAN * 342 / 1000)); OUT_Y=$((PY - SPAN * 104 / 1000))
          timeout 20 adb shell input swipe $OUT_X $OUT_Y $((OUT_X - SPAN / 16)) $OUT_Y 900
          sleep 4; grab 53c-reality-align-outline
        fi
      fi
      # The overlap switch is below the card: the panel is scrolled to it and back.
      timeout 20 adb shell input swipe $((W - 40)) $((H * 4 / 5)) $((W - 40)) $((H * 2 / 5)) 600; sleep 2
      tap "Overlap" && sleep 4 && grab 53d-reality-align-overlap && tap "Overlap" && sleep 1
      for _ in 1 2; do timeout 20 adb shell input swipe $((W - 40)) $((H * 3 / 5)) $((W - 40)) $((H * 9 / 10)) 300; sleep 1; done
      tap "Fisheye view" && sleep 4 && grab 54-reality-align-fisheye && tap "Corrected view" && sleep 1
      # The 3D bowl mode (D171): turned to the right camera, a dot moved there, then the front.
      tap "3D bowl" && sleep 8 && grab 56-reality-align-bowl
      tap "Front" && sleep 6 && tap "Up" 10 && sleep 6 && grab 57-reality-align-bowl-front
      # The export of the dots (D174), at the foot of the panel.
      for _ in 1 2; do timeout 20 adb shell input swipe $((W - 40)) $((H * 4 / 5)) $((W - 40)) $((H / 4)) 400; sleep 2; done
      tap "Copy" && sleep 3; grab 57b-reality-align-export
      for _ in 1 2 3; do timeout 20 adb shell input swipe $((W - 40)) $((H * 2 / 5)) $((W - 40)) $((H * 9 / 10)) 300; sleep 1; done
      tap "Top view" && sleep 4
      # A drive seen by GPS covers the editor, and stopping brings it back as it was (D182).
      if [ "$KIND" = car853 ]; then
        for i in $(seq 1 14); do timeout 10 adb emu geo fix 19.2600 "$(python3 -c "print(42.4400 + $i * 0.0001)")" 50 8 14 > /dev/null; sleep 1; done
        grab 57c-reality-align-moving
        for _ in $(seq 1 8); do timeout 10 adb emu geo fix 19.2600 42.4414 50 8 0 > /dev/null; sleep 1; done
        grab 57d-reality-align-stopped
        timeout 15 adb logcat -d -s Kite/drive:I | tail -n 10
      fi
      # Saving switches to the 3D view, which can take the phone emulator itself down: the saved
      # settings are read back on the car unit's size only.
      if [ "$KIND" = car853 ]; then
        # The device log is kept as it comes: should the emulator die drawing the 3D view, it is all there is.
        adb logcat -v time > /tmp/save-logcat.txt 2>&1 &
        LOG_PID=$!
        tap "Save all" && sleep 2
        echo "after Save: $(timeout 10 adb shell echo device answers 2>&1)"
        timeout 30 adb shell am force-stop $PKG
        timeout 60 adb shell am start -W -n "$ACT" --es shot_screen REALITY --es shot_footage shot/footage.mp4 --ez shot_align true > /dev/null || echo "am start did not return"
        sleep 25
        tap "Right" && sleep 4 && grab 55-reality-align-reopened
        kill "$LOG_PID" 2>/dev/null || true
        grep -E "Kite|FATAL|AndroidRuntime|DEBUG  |libc  |EGL|GLES|emuglGLES|lowmemory|ANR in" /tmp/save-logcat.txt | grep -v "Colour matching" | tail -n 80
      fi
      echo "--- editor log"; timeout 15 adb logcat -d -s Kite/align:I | tail -n 60
      timeout 15 adb logcat -d -s Kite/reality:I | tail -n 20
      timeout 15 adb logcat -d | grep -E "ANR in|Input dispatching timed out|Skipped [0-9]+ frames" | tail -n 8
      # Files page: a recording plays inside Kite, and a cut-off one says so (D172).
      timeout 30 adb shell am force-stop $PKG
      timeout 60 adb shell run-as $PKG sh -c "'mkdir -p files/sessions/shot/media && cp files/shot/footage.mp4 files/sessions/shot/media/drive.mp4 && echo cut > files/sessions/shot/media/cut.mp4'"
      for video in drive cut; do
        timeout 60 adb shell am start -S -W -n "$ACT" --es shot_screen FILES > /dev/null || echo "am start did not return"
        sleep 6
        for _ in 1 2 3 4; do tap "shot $video.mp4" > /dev/null 2>&1 && break; down; done
        sleep 6; grab "58-files-video-$video"
      done
      timeout 30 adb shell run-as $PKG rm -rf files/sessions/shot
      timeout 30 adb shell am force-stop $PKG
      timeout 60 adb shell am start -W -n "$ACT" > /dev/null || echo "am start did not return"
      sleep 5
    else
      echo "::warning::No clip, no alignment screenshots"
    fi
    ;;
esac

# No crash: the app must still be running.
timeout 30 adb shell pidof $PKG > /dev/null || { echo "::error::The app is not running after the screenshots"; adb logcat -d -b crash | tail -50; exit 1; }
adb logcat -d -b crash > "$OUT/crash-log.txt"
if [ -s "$OUT/crash-log.txt" ]; then echo "::warning::Crash buffer is not empty"; cat "$OUT/crash-log.txt" | tail -40; fi
exit 0
