#!/usr/bin/env bash
# One command for every shared-module phase: build/test/manifest/cert drift + persisted identifiers + core rules.
#   tools/android-phase-gate.sh [~/TaxiAndroid]
# Exit 0 only when every check passes. Paste the full output into the phase report.
set -uo pipefail
T="${1:-$HOME/Documents/TaxiAndroid}"; HERE="$(cd "$(dirname "$0")" && pwd)"; fail=0
step(){ printf '\n=== %s\n' "$*"; }

step "1/4 build + unit tests + manifest/permission/cert drift"
CALLME_TASK_PREFIX=:callme MING_TASK_PREFIX=:mingalarpar bash "$HERE/android-verify.sh" check "$T" "$T" || fail=1

step "2/4 persisted identifiers (prefs files/keys, channels, work, files, actions)"
CORE=(); [ -d "$T/core/src/main" ] && CORE=("$T/core/src/main")
python3 -I "$HERE/android-identifiers.py" check callme "$T/callme/src/main" "${CORE[@]}" || fail=1
python3 -I "$HERE/android-identifiers.py" check mingalarpar "$T/mingalarpar/src/main" "${CORE[@]}" || fail=1

step "3/4 :core rules"
if [ -d "$T/core" ]; then
  # core must never reference an app module, a brand package or brand-only resources
  bad=$(grep -rnE 'com\.christayza\.pickuptaxi|com\.chris\.mingalarpar|BuildConfig\.APPLICATION_ID' "$T/core/src/main" 2>/dev/null | grep -v '^\s*//' | head -20)
  [ -z "$bad" ] && echo "PASS: core has no brand package / APPLICATION_ID references" || { echo "FAIL: brand references in core:"; echo "$bad"; fail=1; }
  # grep -c prints 0 AND exits 1 on no match, so never append a second value with `|| echo`.
  perms=$(grep -c 'uses-permission' "$T/core/src/main/AndroidManifest.xml" 2>/dev/null); perms=${perms:-0}
  [ "$perms" = 0 ] && echo "PASS: core manifest declares no permissions" || { echo "FAIL: core manifest declares $perms permission(s); permissions belong to the app modules"; fail=1; }
  grep -qE 'project\(":(callme|mingalarpar)"\)' "$T/core/build.gradle.kts" && { echo "FAIL: core depends on an app module"; fail=1; } || echo "PASS: core does not depend on app modules"
  # :core's own unit tests (android-verify only runs the app modules' tests; libraries test the debug variant)
  if (cd "$T" && ./gradlew --no-daemon -q :core:test >/dev/null 2>&1); then
    n=$(python3 -I -c "import glob,xml.etree.ElementTree as E;print(sum(int(E.parse(p).getroot().get('tests')) for p in glob.glob('$T/core/build/test-results/*/*.xml')))")
    echo "PASS: :core unit tests ($n)"
  else echo "FAIL: :core unit tests"; fail=1; fi
else
  echo "(no :core module yet)"
fi

step "4/4 parity (progress)"
PARITY_CALLME="$T/callme" PARITY_MING="$T/mingalarpar" python3 "$HERE/android-parity.py" 2>/dev/null | sed -n '5,13p'
echo "core: $(find "$T/core/src/main" -name '*.kt' 2>/dev/null | wc -l) Kotlin files"

[ $fail = 0 ] && printf '\nPHASE GATE: PASS\n' || { printf '\nPHASE GATE: FAIL\n'; exit 1; }
