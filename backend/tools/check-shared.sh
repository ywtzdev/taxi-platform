#!/usr/bin/env bash
# Files listed in SHARED_FILES must be byte-identical in callme/ and mingalarpar/.
#   tools/check-shared.sh                 check (exit 1 and list differences)
#   tools/check-shared.sh --sync callme   copy the callme/ version over mingalarpar/ (or --sync mingalarpar)
set -euo pipefail
cd "$(dirname "$0")/.."
from="${2:-}"; bad=0
while IFS= read -r f; do
  [ -n "$f" ] && [ "${f:0:1}" != "#" ] || continue
  if ! cmp -s "callme/$f" "mingalarpar/$f"; then
    if [ "${1:-}" = --sync ] && [ -n "$from" ]; then
      to=$([ "$from" = callme ] && echo mingalarpar || echo callme); mkdir -p "$(dirname "$to/$f")"; cp "$from/$f" "$to/$f"; echo "synced $f -> $to"
    else echo "DIFFERS: $f"; bad=1; fi
  fi
done < SHARED_FILES
exit $bad
