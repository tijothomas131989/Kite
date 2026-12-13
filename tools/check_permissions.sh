#!/usr/bin/env bash
# Fails if the APK asks for a permission not in tools/play-permissions.txt (D41).
# Usage: check_permissions.sh APK AAPT2
set -euo pipefail
APK="$1"; AAPT2="$2"
ALLOWED=$(grep -v '^#' "$(dirname "$0")/play-permissions.txt" | sed '/^$/d' | sort -u)
FOUND=$("$AAPT2" dump permissions "$APK" | grep -oE "uses-permission(-sdk-23)?: name='[^']+'" | sed -E "s/.*name='([^']+)'/\1/" | sort -u)
echo "Permissions in $APK:"
echo "$FOUND" | sed 's/^/  /'
EXTRA=$(comm -13 <(echo "$ALLOWED") <(echo "$FOUND") || true)
if [ -n "$EXTRA" ]; then
  echo "::error::Permissions not on the Play allow-list (tools/play-permissions.txt):"
  echo "$EXTRA" | sed 's/^/  /'
  exit 1
fi
echo "Permission check passed."
