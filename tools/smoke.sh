#!/usr/bin/env bash
# Release smoke test (D43): installs the shrunk (R8) Play release build on an
# emulator, opens it like a new user, taps through the main screens, and fails
# with the de-obfuscated crash if the app dies.
# Usage: tools/smoke.sh APK MAPPING OUT_DIR PACKAGE
set -u
APK="$1"; MAP="$2"; OUT="$3"; PKG="$4"
mkdir -p "$OUT"
adb wait-for-device
adb logcat -c
adb install -r "$APK" || { echo "::error::Install failed"; exit 1; }

alive() { adb shell pidof $PKG > /dev/null; }

crash_report() {
  adb logcat -d -b crash > "$OUT/crash.txt"
  adb logcat -d > "$OUT/logcat.txt"
  echo "----- crash buffer (obfuscated) -----"
  tail -n 80 "$OUT/crash.txt"
  # A kill or a silent exit leaves the crash buffer empty: the system log still says who did it.
  echo "----- system log about $PKG -----"
  grep -E "$PKG|am_kill|am_proc_died|lowmemorykiller|ANR in|AndroidRuntime|System.exit|libc  |DEBUG  | Kite" "$OUT/logcat.txt" \
    | grep -v "uiautomator" | tail -n 120
  RT="$ANDROID_HOME/cmdline-tools/latest/bin/retrace"
  if [ -x "$RT" ] && [ -f "$MAP" ]; then
    "$RT" "$MAP" "$OUT/crash.txt" > "$OUT/crash-retraced.txt" 2>&1
    echo "----- crash, de-obfuscated -----"
    tail -n 80 "$OUT/crash-retraced.txt"
  fi
}

# Tap the first view whose text starts with $1 (Compose text is visible to UI Automator).
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml > "$OUT/ui.xml"
  local b
  b=$(python3 - "$1" "$OUT/ui.xml" <<'PY'
import re, sys
want, path = sys.argv[1], sys.argv[2]
xml = open(path, encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = re.search(r' text="([^"]*)"', n); d = re.search(r' content-desc="([^"]*)"', n)
    label = (t.group(1) if t else "") or (d.group(1) if d else "")
    if label.startswith(want):
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
PY
)
  if [ -z "$b" ]; then echo "  (no '$1' on screen)"; return 1; fi
  adb shell input tap $b
  echo "  tapped '$1' at $b"
}

step() { # name, then wait
  sleep "$2"
  if alive; then echo "ok   $1"; adb exec-out screencap -p > "$OUT/$1.png"; return 0; fi
  echo "::error::The app died at: $1"; crash_report; exit 1
}

echo "Start (first run, welcome screen)"
adb shell am start -W -n $PKG/app.kite.probe.MainActivity > /dev/null
step 01-start 6
# Every permission the welcome asks for is given beforehand, so "Continue" goes straight on
# without Android's boxes (the crash hunt covers an app with no permissions).
for P in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION CAMERA BLUETOOTH_CONNECT BLUETOOTH_SCAN POST_NOTIFICATIONS; do
  adb shell pm grant $PKG android.permission.$P 2>/dev/null || true
done
adb shell am start -W -n $PKG/app.kite.probe.MainActivity > /dev/null
# A slow emulator can still be drawing the welcome. A missed tap leaves nothing for the
# backup check at the end to bring back, so wait for the button and stop if it never shows.
for i in 1 2 3 4 5 6; do
  tap_text "Continue" && break
  if [ "$i" = 6 ]; then echo "::error::The welcome screen never showed 'Continue'"; exit 1; fi
  sleep 5
done
step 02-continue 8
# Leave the one-time setup page, so the taps below reach Home.
leave_setup() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  if adb shell cat /sdcard/ui.xml | grep -q 'text="Set up Kite"'; then
    adb shell input keyevent KEYCODE_BACK; step "$1" 4
  fi
}
leave_setup 02b-home
for t in Papers Expenses Health More Dash; do tap_text "$t"; step "03-$t" 4; done
tap_text "More"; step 04-more 3
tap_text "Open-source licences"; step 05-licences 4
adb shell input keyevent KEYCODE_BACK; step 06-back 2
echo "Restart (second run, welcome done)"
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/app.kite.probe.MainActivity > /dev/null
step 07-restart 8
echo "With every permission allowed (the Continue path)"
adb shell am force-stop $PKG
for P in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION CAMERA BLUETOOTH_CONNECT POST_NOTIFICATIONS; do
  adb shell pm grant $PKG android.permission.$P 2>/dev/null || true
done
adb shell am start -W --activity-clear-task -n $PKG/app.kite.probe.MainActivity > /dev/null
step 10-granted 10
leave_setup 10b-home
for t in Papers Expenses Health More Dash; do tap_text "$t"; step "11-$t" 4; done
echo "Rotate"
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; step 12-landscape 4
adb shell settings put system user_rotation 0; step 13-portrait 4
echo "Android backup (plan 4.2): back up, reinstall, and the welcome must not come back"
adb shell bmgr enable true > /dev/null
adb shell settings put secure backup_auto_restore 1
# The rules back up to the cloud only when it is end-to-end encrypted; the test transport says so on request.
adb shell settings put secure backup_local_transport_parameters "fake_encryption_flag=true,is_encrypted=true"
adb shell bmgr transport com.android.localtransport/.LocalTransport | tee "$OUT/bmgr.txt"
# Android skips an app that is on screen, and one that was force-stopped: go Home and wait.
adb shell input keyevent KEYCODE_HOME
sleep 6
adb shell bmgr backupnow $PKG 2>&1 | tee -a "$OUT/bmgr.txt"
adb shell dumpsys backup > "$OUT/dumpsys-backup.txt" 2>&1 || true
grep -iE "encrypt|$PKG" "$OUT/dumpsys-backup.txt" | head -8
adb uninstall $PKG > /dev/null
adb install -r "$APK" > /dev/null || { echo "::error::Reinstall failed"; exit 1; }
welcome_shown() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml > "$OUT/ui.xml"
  grep -q 'text="Your data stays on this device"' "$OUT/ui.xml"
}
adb shell am start -W -n $PKG/app.kite.probe.MainActivity > /dev/null
step 20-after-reinstall 8
if welcome_shown; then
  echo "  not restored on install; asking bmgr to restore"
  adb shell am force-stop $PKG
  # Newer Android wants the restore set token: "bmgr list sets" prints "<token> : <name>".
  adb shell bmgr list sets 2>&1 | tee -a "$OUT/bmgr.txt"
  TOKEN=$(adb shell bmgr list sets 2>/dev/null | tr -d '\r' | awk '$2 == ":" { print $1; exit }')
  if [ -n "$TOKEN" ]; then
    adb shell bmgr restore "$TOKEN" $PKG 2>&1 | tee -a "$OUT/bmgr.txt"
  else
    adb shell bmgr restore $PKG 2>&1 | tee -a "$OUT/bmgr.txt"
  fi
  sleep 3
  adb shell am start -W -n $PKG/app.kite.probe.MainActivity > /dev/null
  step 21-after-restore 8
fi
if welcome_shown; then echo "::error::Android backup did not bring back the settings (see bmgr.txt)"; exit 1; else echo "ok   Android backup restored the settings"; fi
crash_report > /dev/null
if [ -s "$OUT/crash.txt" ]; then echo "::warning::Crash buffer is not empty"; tail -n 40 "$OUT/crash.txt"; fi
echo "Release smoke test passed."
