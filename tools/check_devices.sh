#!/usr/bin/env bash
# Google Play hides an app from every device that lacks a feature the app "requires".
# Permissions add such requirements on their own (location, camera), so this fails the
# build if the Play APK requires any hardware at all: phone, tablet, TV and car unit
# must all stay eligible. Usage: check_devices.sh <apk> <aapt2>
set -euo pipefail
BADGING=$("$2" dump badging "$1")
REQUIRED=$(printf '%s\n' "$BADGING" | grep -E "^[[:space:]]*uses-feature: " || true)
if [ -n "$REQUIRED" ]; then
  echo "::error::The app requires hardware, so some devices cannot install it:"
  printf '%s\n' "$REQUIRED"
  printf '%s\n' "$BADGING" | grep -E "uses-implied-feature" || true
  echo "Declare each one with android:required=\"false\" in the manifest."
  exit 1
fi
if ! printf '%s\n' "$BADGING" | grep -q "leanback-launchable-activity"; then
  echo "::error::No TV launcher entry: TV devices would not list the app."
  exit 1
fi
echo "No hardware is required; TV launcher entry present."
printf '%s\n' "$BADGING" | grep -E "native-code|supports-screens|sdkVersion|targetSdkVersion" || true
