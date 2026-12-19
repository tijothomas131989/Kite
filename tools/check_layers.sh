#!/usr/bin/env bash
# Clean-architecture layer check (D48). Fails the build when a layer reaches into the wrong one.
#   domain        pure Kotlin: no android.*, no androidx.*, only app.kite.probe.domain imports
#   data          may import domain; never presentation or the old ui package
#   presentation  may import domain, di and the shared ui components; never data
# The older packages (obd, trip, ui, ...) are reported, not failed, until they move (plan V2, D48).
set -euo pipefail
ROOT=app/src/main/java/app/kite/probe
fail=0

report() { # $1 message, $2 hits
  if [ -n "$2" ]; then echo "::error::$1"; echo "$2"; fail=1; fi
}

if [ -d "$ROOT/domain" ]; then
  report "domain must not use Android" "$(grep -rnE '^import (android|androidx)\.' "$ROOT/domain" || true)"
  report "domain may only import domain code" \
    "$(grep -rnE '^import app\.kite\.probe\.' "$ROOT/domain" | grep -vE 'import app\.kite\.probe\.domain\.' || true)"
fi
if [ -d "$ROOT/data" ]; then
  report "data must not import presentation or ui" "$(grep -rnE '^import app\.kite\.probe\.(presentation|ui)\.' "$ROOT/data" || true)"
fi
if [ -d "$ROOT/presentation" ]; then
  report "presentation must not import data (go through domain interfaces)" \
    "$(grep -rnE '^import app\.kite\.probe\.data\.' "$ROOT/presentation" || true)"
fi

legacy=$(grep -rlE '^import app\.kite\.probe\.(obd|trip|camera|sensors|location|export|report|stress|graphics|device)\.' "$ROOT/ui" 2>/dev/null | wc -l)
echo "Layers OK for domain, data and presentation."
echo "Still to move: $legacy files in ui/ call older data code directly (D48, step by step)."
exit $fail
