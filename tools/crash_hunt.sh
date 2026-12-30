#!/usr/bin/env bash
# Crash hunt (owner, 18 Dec 2026: "check all possibilities for app crashing on tablet,
# phone and TV"; D72). Runs on a CI emulator with the debug build:
#   1. a fresh install with NO permissions: every screen and every Home card
#   2. every permission granted: every screen again
#   3. screen rotation and size changes on a few screens (phones and tablets)
#   4. the Android "monkey": thousands of random taps, swipes and keys
#      (D-pad and remote keys on TV), only inside Kite
# It fails with the crash text if Kite dies, and lists ANRs (app not responding).
# Usage: tools/crash_hunt.sh APK OUT_DIR phone|tablet|car|tv [monkey_events]
set -u
APK="$1"; OUT="$2"; KIND="$3"; EVENTS="${4:-3000}"
PKG=$(basename "$APK" | grep -q fieldtest && echo app.kite.probe || echo app.kite.drive)
ACT=$PKG/app.kite.probe.MainActivity
mkdir -p "$OUT"
adb wait-for-device
# The car test gets a 96 MB heap limit on every run: a quarter of what the real car unit gives
# Kite (384 MB, field reports of 16 and 18 Dec), so a leak still shows. Set here because the
# emulator image's own limit changed from run to run, down to 16 MB, which no device has (D137).
if [ "$KIND" = car ]; then
  adb root > /dev/null; adb wait-for-device
  adb shell setprop dalvik.vm.heapgrowthlimit 96m
  adb shell stop; adb shell setprop sys.boot_completed 0; adb shell start
  until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
  sleep 15
fi
echo "Heap limit: $(adb shell getprop dalvik.vm.heapgrowthlimit) (largest $(adb shell getprop dalvik.vm.heapsize))"
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put secure immersive_mode_confirmations confirmed
case "$KIND" in
  tablet) adb shell wm density 240 ;;
  car) adb shell wm size 1280x720; adb shell wm density 240 ;;  # the car unit of field report 1
  tv) : ;;
  *) adb shell wm density 420 ;;
esac
adb logcat -c
adb install -r "$APK" || { echo "::error::Install failed"; exit 1; }

FAILS=0
report() {
  adb logcat -d -b crash > "$OUT/crash.txt"
  adb logcat -d > "$OUT/logcat.txt"
  echo "----- crash buffer -----"
  grep -A40 "Process: $PKG" "$OUT/crash.txt" | head -60
  {
    echo "### Crash on $KIND: $1"
    echo '```'
    grep -A30 "Process: $PKG" "$OUT/crash.txt" | head -40
    echo '```'
  } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
}
alive() { adb shell pidof $PKG > /dev/null; }
crashed() { adb logcat -d -b crash | grep -q "Process: $PKG"; }
check() { # what was just done
  if alive && ! crashed; then
    # The app's heap in use ("Heap Alloc"), so a screen that creeps toward the limit shows early.
    local pid heap; pid=$(adb shell pidof $PKG | awk '{ print $1 }')
    heap=$(adb shell dumpsys meminfo "$pid" 2>/dev/null | awk '/Dalvik Heap/ { print int($(NF-1) / 1024); exit }')
    echo "ok   $1 (heap ${heap:-?} MB)"; return 0
  fi
  echo "::error::Kite died on $KIND at: $1"
  report "$1"
  FAILS=$((FAILS + 1))
  adb logcat -c
  return 1
}
open_screen() { # screen name, extra args...
  local s="$1"; shift
  adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen "$s" "$@" > /dev/null 2>&1
  sleep 4
  check "screen $s $*"
}

# Every screen of the app, read from the code so new screens are never missed.
SCREENS=$(sed -n '/^enum class Screen/,/}/p' app/src/main/java/app/kite/probe/ui/Screens.kt | tr -d ' \n' | sed 's/.*{//; s/}.*//' | tr ',' ' ')
CARDS="ENGINE FUEL TEMPS TRIP ELECTRICAL MOTION CAMERAS CODES"
echo "Screens: $SCREENS"

pass() { # label
  echo "== $1"
  for s in $SCREENS; do open_screen "$s"; done
  for c in $CARDS; do open_screen DASHBOARD --es shot_card "$c"; open_screen DASHBOARD --es shot_card "$c:full"; done
}

echo "== First start, welcome screen, no permissions"
adb shell am start -W -n "$ACT" > /dev/null; sleep 6; check "first start"
# What the app itself sees as its limit (StartupCheck writes it to the log).
adb logcat -d | grep -m1 -o "app uses [0-9]* of [0-9]* MB (class [0-9]* MB)"
pass "No permissions"

# The Back key from every screen: closing pages must not crash either.
for s in $SCREENS; do
  adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen "$s" > /dev/null 2>&1; sleep 3
  adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1
  # Back may close Kite (that is fine); only a crash counts.
  if crashed; then echo "::error::Kite crashed on $KIND going back from $s"; report "back from $s"; FAILS=$((FAILS + 1)); adb logcat -c; else echo "ok   back from $s"; fi
done

for P in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION CAMERA BLUETOOTH_CONNECT BLUETOOTH_SCAN POST_NOTIFICATIONS; do
  adb shell pm grant $PKG android.permission.$P 2>/dev/null || true
done
pass "Every permission allowed"

if [ "$KIND" != tv ]; then
  echo "== Rotation and size changes"
  adb shell settings put system accelerometer_rotation 0
  for s in DASHBOARD MAP SETTINGS MAPS FAMILY PROFILE CAR_PROFILE OBD_HELPER; do
    adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen "$s" > /dev/null 2>&1; sleep 3
    adb shell settings put system user_rotation 1; sleep 3; check "$s turned"
    adb shell settings put system user_rotation 0; sleep 3; check "$s turned back"
  done
  # Split screen / small window sizes: a quick size change while open.
  adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen DASHBOARD > /dev/null 2>&1; sleep 3
  adb shell wm size 800x1280; sleep 3; check "small size"
  adb shell wm size reset; sleep 3; check "size back"
  case "$KIND" in car) adb shell wm size 1280x720 ;; esac
  # Font size at the largest common setting.
  adb shell settings put system font_scale 1.3; sleep 2
  adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen SETTINGS > /dev/null 2>&1; sleep 4; check "large text"
  adb shell settings put system font_scale 1.0
fi

echo "== Low memory: Android stops Kite in the background, then it comes back"
adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen DASHBOARD > /dev/null 2>&1; sleep 4
adb shell input keyevent KEYCODE_HOME; sleep 2
adb shell am kill $PKG; sleep 1
adb shell am start -W -n "$ACT" > /dev/null; sleep 5; check "back after being stopped"

# An OutOfMemoryError's trace shows only the last straw. On the car unit, snapshot the heap
# once it is past what any screen uses, and again as it grows, so a crash says what piled up.
watch_heap() {
  local next=40 pid heap
  while sleep 2; do
    pid=$(adb shell pidof $PKG | awk '{ print $1 }'); [ -n "$pid" ] || continue
    heap=$(adb shell dumpsys meminfo "$pid" 2>/dev/null | awk '/Dalvik Heap/ { print int($(NF-1) / 1024); exit }')
    [ "${heap:-0}" -ge "$next" ] || continue
    echo "monkey: heap ${heap} MB"
    adb shell am dumpheap -g "$pid" /data/local/tmp/kite.hprof > /dev/null 2>&1; sleep 5
    adb pull /data/local/tmp/kite.hprof "$OUT/heap.tmp" > /dev/null 2>&1 && mv "$OUT/heap.tmp" "$OUT/heap.hprof" && next=$((heap + 12))
  done
}

echo "== Monkey: $EVENTS random events"
adb shell am start -W -n "$ACT" > /dev/null; sleep 4
if [ "$KIND" = tv ]; then
  MIX="--pct-touch 0 --pct-motion 0 --pct-trackball 0 --pct-nav 60 --pct-majornav 30 --pct-syskeys 0 --pct-appswitch 5 --pct-anyevent 5"
else
  MIX="--pct-touch 55 --pct-motion 20 --pct-nav 5 --pct-majornav 10 --pct-syskeys 0 --pct-appswitch 5 --pct-anyevent 5"
fi
WATCH=
if [ "$KIND" = car ]; then watch_heap & WATCH=$!; fi
adb shell monkey -p $PKG -s 4242 --throttle 120 $MIX --ignore-security-exceptions --monitor-native-crashes -v "$EVENTS" > "$OUT/monkey.txt" 2>&1
[ -z "$WATCH" ] || kill $WATCH
tail -5 "$OUT/monkey.txt"
if grep -q "// CRASH: $PKG" "$OUT/monkey.txt" || crashed; then
  grep -A30 "// CRASH" "$OUT/monkey.txt" | head -40
  echo "::error::Kite crashed during the monkey test on $KIND"
  report "monkey"
  echo "----- Kite's last log lines -----"
  grep -E "Kite/" "$OUT/logcat.txt" | tail -40
  if [ -f "$OUT/heap.hprof" ]; then
    echo "----- what filled the heap -----"
    python3 "$(dirname "$0")/hprof_top.py" "$OUT/heap.hprof"
  fi
  FAILS=$((FAILS + 1))
else
  echo "ok   monkey ($EVENTS events)"
fi

adb logcat -d > "$OUT/logcat.txt"
if grep -q "ANR in $PKG" "$OUT/logcat.txt"; then
  echo "::warning::Kite stopped responding (ANR) on $KIND:"
  grep -A6 "ANR in $PKG" "$OUT/logcat.txt" | head -30
fi
adb logcat -d -b crash > "$OUT/crash.txt"
if [ "$FAILS" -gt 0 ]; then echo "::error::$FAILS crash(es) on $KIND"; exit 1; fi
echo "Crash hunt on $KIND: no crash."
