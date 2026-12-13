#!/usr/bin/env bash
# Store screenshots from the real app on a CI emulator (D41).
# Usage: tools/shots.sh APK OUT_DIR phone|tablet
# The debug build reads screenshot extras (ui/ScreenshotHook.kt): sample
# papers and expenses, the demo car, and which screen to open.
set -u
APK="$1"; OUT="$2"; KIND="$3"
PKG=in.gaadidash.app
ACT=$PKG/app.kite.probe.MainActivity
mkdir -p "$OUT"

adb wait-for-device
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
if [ "$KIND" = tablet ]; then adb shell wm density 240; else adb shell wm density 420; fi
adb shell wm size
adb shell wm density

# Clean status bar: fixed clock, full battery, no notifications.
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0930
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false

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
shot 04-health 12 --ez shot_seed true --es shot_screen HEALTH
shot 05-themes 5 --ez shot_seed true --es shot_screen THEMES
shot 06-dashboard-racing 27 --ez shot_seed true --es shot_screen DASHBOARD --ei shot_theme 2
shot 07-more 5 --ez shot_seed true --es shot_screen SETTINGS --ei shot_theme 0

# No crash: the app must still be running.
adb shell pidof $PKG > /dev/null || { echo "::error::The app is not running after the screenshots"; adb logcat -d -b crash | tail -50; exit 1; }
adb logcat -d -b crash > "$OUT/crash-log.txt"
if [ -s "$OUT/crash-log.txt" ]; then echo "::warning::Crash buffer is not empty"; cat "$OUT/crash-log.txt" | tail -40; fi
exit 0
