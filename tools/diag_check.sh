#!/usr/bin/env bash
# Recorder check (docs/DIAGNOSTICS-PLAN.md) on a CI emulator: freeze the screen, crash the
# app, kill it in use and in the background, then "Run all" and kill it in the middle of a
# Home view. The problem records and the run's steps must say what happened.
# Usage: tools/diag_check.sh APK OUT_DIR
set -u
APK="$1"; OUT="$2"
PKG=app.kite.drive
ACT=$PKG/app.kite.probe.MainActivity
mkdir -p "$OUT"
fail=0

adb wait-for-device
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put global hide_error_dialogs 1
adb install -r -g "$APK" || exit 1

start() { timeout 90 adb shell am start -S -W -n "$ACT" "$@" > /dev/null || echo "am start did not return"; }
problems() { timeout 30 adb shell "run-as $PKG sh -c 'cat files/diagnostics/problems/*.txt 2>/dev/null'"; }
titles() { problems | grep '^title=' ; }
count() { titles | grep -c "$1"; }
check() { # description, command...
  local what="$1"; shift
  if "$@"; then echo "ok   $what"; else echo "::error::Recorder check failed: $what"; fail=1; fi
}
has() { [ "$(count "$1")" -ge 1 ]; }
tests() { timeout 30 adb shell "run-as $PKG cat shared_prefs/car_tests.xml 2>/dev/null"; }

start --ez shot_seed true
sleep 20

echo "== a frozen screen"
start --ez shot_seed true --es diag_test freeze
sleep 30
check "a freeze is recorded with its length" has "Screen frozen [0-9]* s"
check "the record shows where the main thread was" eval 'problems | grep -q "ScreenshotHook"'

echo "== closed while on screen"
timeout 30 adb shell am force-stop $PKG
start
sleep 15
check "closing by itself is recorded" has "Closed by itself"

echo "== a crash"
adb shell input keyevent 3; sleep 4; timeout 30 adb shell am force-stop $PKG
start --es diag_test crash
sleep 15
start
sleep 10
check "a crash is recorded" has "Crash: IllegalStateException"

echo "== closed in the background is not a problem"
before=$(count "Closed by itself")
adb shell input keyevent 3; sleep 8
timeout 30 adb shell am force-stop $PKG
start
sleep 10
check "no record for a background close" [ "$(count "Closed by itself")" -eq "$before" ]

echo "== Run all, killed while a Home view shows"
start --es diag_test run_all
for i in $(seq 1 150); do
  tests | grep -qE 'name="VIEW_[A-Z]+">RUNNING' && break
  sleep 3
done
tests > "$OUT/tests-before-kill.xml"
check "a Home view test was reached" eval 'grep -qE "VIEW_[A-Z]+\">RUNNING" "$OUT/tests-before-kill.xml"'
sleep 3
adb exec-out screencap -p > "$OUT/view-test.png"
timeout 30 adb shell am force-stop $PKG
start
sleep 4
adb exec-out screencap -p > "$OUT/resumed.png"
for i in $(seq 1 150); do
  tests | grep -q 'name="active" value="false"' && break
  sleep 3
done
tests > "$OUT/tests.xml"
check "the test that was cut short is marked" eval 'grep -qE "VIEW_[A-Z]+\">CRASHED" "$OUT/tests.xml"'
check "the run went on to the report" eval 'grep -qE "REPORT\">DONE" "$OUT/tests.xml"'

start --es shot_screen CAR_CHECK
sleep 8; adb exec-out screencap -p > "$OUT/car-check.png"
start --es shot_screen DIAGNOSTICS
sleep 8; adb exec-out screencap -p > "$OUT/diagnostics.png"
start --es shot_screen SETTINGS
sleep 8; adb exec-out screencap -p > "$OUT/settings.png"

problems > "$OUT/problems.txt"
timeout 60 adb shell "run-as $PKG sh -c 'cat files/diagnostics/journal-*.log'" > "$OUT/journal.log"
echo "--- problems"; titles
echo "--- steps"; cat "$OUT/tests.xml"
echo "--- journal (last 80 lines)"; tail -n 80 "$OUT/journal.log"
exit $fail
