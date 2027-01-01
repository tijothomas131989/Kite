#!/usr/bin/env bash
# The screen recording Play asks for with the foreground service declaration: the real app on a
# CI emulator. Home → Recording → Record now → leave Kite → Stop in the notice → back to Kite.
# Usage: tools/demo_video.sh APK OUT_DIR
set -u
APK="$1"; OUT="$2"
PKG=app.kite.drive
ACT=$PKG/app.kite.probe.MainActivity
mkdir -p "$OUT"

adb wait-for-device
# A just-booted emulator is slow: its own launcher can stop answering and cover the app with a
# pop-up. Keep those pop-ups off the screen and let it settle first.
adb shell settings put global hide_error_dialogs 1
sleep 90
adb shell wm density 420
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system screen_off_timeout 600000
adb install -r -g "$APK" || exit 1
# Past the welcome screen, with a sample car; then a normal start, as a user would.
timeout 60 adb shell am start -S -W -n "$ACT" --ez shot_seed true --es shot_screen DASHBOARD > /dev/null
sleep 8
adb shell am force-stop $PKG
adb shell input keyevent KEYCODE_HOME
sleep 15

# A moving GPS position, so the recording has a place to write.
( i=0; while true; do adb emu geo fix "76.52$((200 + i))" "9.59$((100 + i))" > /dev/null 2>&1; i=$((i + 3)); sleep 2; done ) &
GPS=$!

ui() { timeout 30 adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; timeout 15 adb exec-out cat /sdcard/ui.xml 2>/dev/null; }
# Where on screen a text or button label is: "x y", or nothing.
find_text() { ui | python3 -c '
import re, sys
want = sys.argv[1].lower()
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    a = dict(re.findall(r"([\w-]+)=\"([^\"]*)\"", node))
    # Menu rows end in an arrow ("Recording ›"), cards add their state ("Recording: …").
    names = [a.get(k, "").lower().split(":")[0].rstrip(" \u203a>").strip() for k in ("text", "content-desc")]
    if want in names:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", a["bounds"]))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
' "$1"; }
tap_text() { # label; scrolls down a little if it is not on screen
  for try in 1 2 3 4; do
    local at; at=$(find_text "$1")
    if [ -n "$at" ]; then adb shell input tap $at; echo "tapped '$1' at $at"; return 0; fi
    adb shell input swipe 540 1400 540 800 600; sleep 1
  done
  echo "::error::'$1' is not on screen"; snap "missing"; return 1
}
snap() { timeout 30 adb exec-out screencap -p > "$OUT/$1.png"; echo "frame $1"; }
texts() { ui | grep -o 'text="[^"]\+"' | cut -d'"' -f2 | tr '\n' '|'; echo; }

adb shell screenrecord --bit-rate 6000000 --time-limit 170 /sdcard/demo.mp4 &
REC=$!
sleep 2
FAIL=0
timeout 60 adb shell am start -W -n "$ACT" > /dev/null; sleep 5; snap 1-home
tap_text "More" || FAIL=1; sleep 3; echo "menu: $(texts)"
tap_text "Recording" || FAIL=1; sleep 3; snap 2-recording-page
tap_text "Record now" || FAIL=1; sleep 10; snap 3-recording; echo "page: $(texts)"
echo "service:"; adb shell dumpsys activity services $PKG | grep -E "RecorderService|isForeground|types=" | head -8
adb shell input keyevent KEYCODE_HOME; sleep 3; snap 4-left-kite
adb shell cmd statusbar expand-notifications; sleep 4; snap 5-notice; echo "shade: $(texts)"
if [ -z "$(find_text Stop)" ]; then
  # A folded notice hides its button: pull it open.
  at=$(find_text "Kite is recording")
  [ -n "$at" ] && adb shell input swipe $at ${at% *} $(( ${at#* } + 400 )) 400 && sleep 2
fi
tap_text "Stop" || FAIL=1; sleep 3; snap 6-stopped
adb shell cmd statusbar collapse; sleep 2
timeout 60 adb shell am start -W -n "$ACT" > /dev/null; sleep 6; snap 7-back-in-kite; echo "page: $(texts)"

adb shell pkill -INT screenrecord; wait $REC; sleep 3
kill $GPS 2> /dev/null
timeout 120 adb pull /sdcard/demo.mp4 "$OUT/kite-recording-demo.mp4" || exit 1
ls -l "$OUT"
exit $FAIL
