#!/usr/bin/env bash
# Development videos (dev-assets/, D86) must never reach users: fails when an APK or AAB
# holds a video file. Usage: tools/check_no_media.sh file.apk file.aab ...
set -euo pipefail
fail=0
for f in "$@"; do
  hits=$(unzip -Z1 "$f" | grep -Ei '\.(mp4|mov|m4v|3gp|mkv|webm|avi|ts|h264|h265|hevc)$' || true)
  if [ -n "$hits" ]; then
    echo "::error::$f contains video files (development footage must stay out of the app):"
    echo "$hits"
    fail=1
  else
    echo "No video files in $(basename "$f")."
  fi
done
exit $fail
