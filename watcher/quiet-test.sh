#!/usr/bin/env bash
# Tests quiet.sh on a copy in a folder of its own.
set -euo pipefail
cd "$(dirname "$0")"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
cp quiet.sh "$tmp/"; q="$tmp/quiet.sh"; f="$tmp/control/quiet.csv"
export QUIET_NOW=1798560000
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; exit 1; fi; }
"$q" 90m tiger 'moving, "house"' >/dev/null
check "one line with both times" '[ "$(cat "$f")" = "2026-12-29T16:00:00Z,2026-12-29T17:30:00Z,tiger,moving house" ]'
"$q" 72h >/dev/null
check "all areas, 72 hours" '[ "$(tail -n 1 "$f")" = "2026-12-29T16:00:00Z,2027-01-01T16:00:00Z,all," ]'
for bad in "73h" "4321m" "0h" "x" "-5m" "5h everything"; do
  # shellcheck disable=SC2086
  check "refused: $bad" '! "$q" $bad >/dev/null 2>&1 && [ "$(wc -l <"$f")" -eq 2 ]'
done
"$q" off >/dev/null
check "off" '[ ! -e "$f" ] && "$q" | grep -q "No quiet time"'
echo "all passed"
