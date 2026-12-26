#!/usr/bin/env bash
# Tests scripts/remove-holiday-row.sh with a stand-in for docker and a file of its own. Touches no container.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin"
printf '#!/bin/sh\n# compose exec -T ibkr-trader COMMAND...\nshift 4\nexec "$@"\n' >"$tmp/bin/docker"
chmod +x "$tmp/bin/docker"
export PATH="$tmp/bin:$PATH" FORWARD_FILE="$tmp/f.csv"

HEAD="date,version,direction,entry,stop,exit,reason,r,r_stressed"
EVE="2026-12-24,spy-chart-exit-v1,long,737.5400,736.2700,740.0900,close-out,0.250,0.235"
DAY25="2026-12-25,${EVE#*,}"
NEXT="2026-12-28,spy-chart-exit-v1,none,0,0,0,no signal,0.000,0.000"
write() { printf '%s\n' "$@" >"$FORWARD_FILE"; rm -f "$FORWARD_FILE".before-*; }
backups() { find "$tmp" -name 'f.csv.before-*' | wc -l | tr -d ' '; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; exit 1; fi; }
run() { scripts/remove-holiday-row.sh "$@" >"$tmp/out" 2>&1; }

write "$HEAD" "$EVE" "$DAY25" "$NEXT"; cp "$FORWARD_FILE" "$tmp/original"
run
check "without --apply nothing changes" 'cmp -s "$FORWARD_FILE" "$tmp/original" && [ "$(backups)" = 0 ] && grep -q "^goes: *2026-12-25" "$tmp/out"'
run --apply
check "only that row goes" '[ "$(cat "$FORWARD_FILE")" = "$(printf "%s\n" "$HEAD" "$EVE" "$NEXT")" ]'
check "the backup is the original" '[ "$(backups)" = 1 ] && cmp -s "$tmp"/f.csv.before-* "$tmp/original"'
run --apply
check "a second run does nothing" '[ "$(backups)" = 1 ] && grep -q "nothing to do" "$tmp/out"'
write "$HEAD" "$EVE" "${DAY25/0.250/0.300}"; cp "$FORWARD_FILE" "$tmp/original"
check "a row with other numbers is left alone" '! run --apply && cmp -s "$FORWARD_FILE" "$tmp/original" && [ "$(backups)" = 0 ]'
write "$HEAD" "$EVE" "$DAY25" "$DAY25"; cp "$FORWARD_FILE" "$tmp/original"
check "two such rows are left alone" '! run --apply && cmp -s "$FORWARD_FILE" "$tmp/original"'
rm -f "$FORWARD_FILE"
check "no file: it says so" '! run --apply && grep -q "is not there" "$tmp/out"'
check "an unknown option is refused" '! run --yes'
echo "all passed"
