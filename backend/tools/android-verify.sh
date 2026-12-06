#!/usr/bin/env bash
# Build-and-compare gate for the Android apps. Captures (or checks against) a baseline of everything that
# must NOT change during the shared-module migration: package ids, versions, permissions, components,
# exported surface, signing certificate, unit test counts, and the parity report.
#
#   tools/android-verify.sh capture  <callme-project-dir> <mingalarpar-project-dir>   # writes docs/android-baseline/
#   tools/android-verify.sh check    <callme-project-dir> <mingalarpar-project-dir>   # builds, compares, exit 1 on drift
#
# For the migrated single project, pass the same dir twice and set CALLME_TASK_PREFIX / MING_TASK_PREFIX
# (e.g. ":callme" and ":mingalarpar"); defaults are ":app" for the current two separate projects.
set -euo pipefail
MODE="${1:?capture|check}"; C_DIR="${2:?callme project}"; M_DIR="${3:?mingalarpar project}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"; BASE="$(cd "$ROOT/.." && pwd)/docs/android-baseline"; OUT="$(mktemp -d)"
BT="${ANDROID_BUILD_TOOLS:-$HOME/Android/Sdk/build-tools/$(ls "$HOME/Android/Sdk/build-tools" | sort -V | tail -1)}"
CP="${CALLME_TASK_PREFIX:-:app}"; MP="${MING_TASK_PREFIX:-:app}"
mkdir -p "$BASE"

snapshot(){ # <name> <dir> <task-prefix>
  local name=$1 dir=$2 tp=$3 apk mod=${3#:}
  (cd "$dir" && ./gradlew --no-daemon -q "$tp:testReleaseUnitTest" "$tp:assembleRelease")
  [ "$mod" = app ] || [ -n "$mod" ] || mod=app
  apk=$(ls -t "$dir/$mod/build/outputs/apk/release/"*.apk | head -1)
  "$BT/aapt2" dump badging "$apk" | grep -E "^(package|sdkVersion|targetSdkVersion|uses-permission|application-label|launchable)" | sort > "$OUT/$name.badging"
  "$BT/aapt2" dump xmltree --file AndroidManifest.xml "$apk" | grep -E "E: (activity|service|receiver|provider)|A: [^ ]*android:(name|exported|foregroundServiceType|permission)\(" \
    | sed -E 's/\(Raw: [^)]*\)//; s/ \(line=[0-9]+\)//; s#http://schemas.android.com/apk/res/##; s/\(0x[0-9a-f]+\)//; s/^ +//' > "$OUT/$name.components"
  "$BT/apksigner" verify --print-certs "$apk" 2>/dev/null | grep -E "certificate SHA-256" > "$OUT/$name.cert" || true
  python3 -I - "$dir/$mod/build/test-results/testReleaseUnitTest" > "$OUT/$name.tests" <<'PY'
import sys,glob,xml.etree.ElementTree as E
t=f=0
for p in glob.glob(sys.argv[1]+'/*.xml'):
    r=E.parse(p).getroot(); t+=int(r.get('tests')); f+=int(r.get('failures'))+int(r.get('errors'))
print(f"tests={t} failed={f}")
PY
  echo "$name: $(cat "$OUT/$name.tests"), apk $(du -h "$apk" | cut -f1)"
}
snapshot callme "$C_DIR" "$CP"; snapshot mingalarpar "$M_DIR" "$MP"
python3 -I "$ROOT/tools/android-parity.py" > "$OUT/parity.md" 2>/dev/null || true

if [ "$MODE" = capture ]; then cp "$OUT"/* "$BASE/"; echo "baseline captured in $BASE"; exit 0; fi
fail=0
for f in callme.badging callme.components callme.cert mingalarpar.badging mingalarpar.components mingalarpar.cert; do
  if ! diff -u "$BASE/$f" "$OUT/$f" > "$OUT/$f.diff"; then echo "DRIFT in $f:"; cat "$OUT/$f.diff"; fail=1; fi
done
for n in callme mingalarpar; do
  read -r bt _ < <(tr '=' ' ' < "$BASE/$n.tests" | awk '{print $2}'); now=$(sed -E 's/tests=([0-9]+).*/\1/' "$OUT/$n.tests")
  grep -q "failed=0" "$OUT/$n.tests" || { echo "FAIL: $n unit tests failing: $(cat "$OUT/$n.tests")"; fail=1; }
  [ "$now" -ge "$bt" ] || { echo "FAIL: $n test count dropped $bt -> $now"; fail=1; }
done
echo "parity now:"; sed -n '5,13p' "$OUT/parity.md"
[ $fail = 0 ] && echo "RESULT: no drift (outputs in $OUT)" || { echo "RESULT: DRIFT (outputs in $OUT)"; exit 1; }
