#!/usr/bin/env bash
# shellcheck disable=SC2016  # the quoted part runs inside the container, where its $variables expand
# Takes one wrong row out of the SPY forward record: 25 December 2026, a holiday, on which 24 December was counted again.
#
#   scripts/remove-holiday-row.sh            only shows what would change
#   scripts/remove-holiday-row.sh --apply    makes a backup, checks it, then removes that one row
#
# Install the fixed bot first (docker compose up -d --build ibkr-trader): the old one writes the row again.
# It stops without changing anything unless there is exactly one such row and it repeats 24 December's numbers. Running it
# again is harmless. The backup stays beside the file, in the bot's data.
set -euo pipefail
cd "$(dirname "$0")/.."

case "${1:-}" in
  "") MODE=show ;;
  --apply) MODE=apply ;;
  *) echo "usage: scripts/remove-holiday-row.sh [--apply]" >&2; exit 2 ;;
esac

docker compose exec -T ibkr-trader sh -s -- "$MODE" <<'INSIDE'
set -eu
f="${FORWARD_FILE:-/app/data/forward/spy-chart-exit.csv}"
stop() { echo "STOP: $1. Nothing was changed."; exit 1; }
[ -f "$f" ] || stop "$f is not there"
before="$(sha256sum <"$f")"
row="$(grep '^2026-12-25,' "$f" || true)"
if [ -z "$row" ]; then echo "OK: no row for 2026-12-25, nothing to do."; exit 0; fi
[ "$(grep -c '^2026-12-25,' "$f")" -eq 1 ] || stop "more than one row for 2026-12-25"
eve="$(grep '^2026-12-24,' "$f" || true)"
[ "${row#2026-12-25,}" = "${eve#2026-12-24,}" ] || stop "the row for 2026-12-25 does not repeat 2026-12-24"
echo "stays:   $eve"
echo "goes:    $row"
if [ "$1" != apply ]; then echo "Nothing was changed. To remove it: scripts/remove-holiday-row.sh --apply"; exit 0; fi

backup="$f.before-holiday-fix-$(date +%Y%m%d-%H%M%S)"
[ ! -e "$backup" ] || stop "$backup already exists"
cp -p "$f" "$backup"
[ "$(sha256sum <"$backup")" = "$before" ] || stop "the backup is not the same as the file"
grep -v '^2026-12-25,' "$f" >"$f.new"
if [ "$(($(wc -l <"$f") - 1))" -ne "$(wc -l <"$f.new")" ] || [ "$(sha256sum <"$f")" != "$before" ]; then
  rm -f "$f.new"
  stop "the new file is not exactly one row shorter, or the bot wrote to it just now"
fi
mv "$f.new" "$f"
echo "OK: removed. Backup: $backup"
echo "The record now:"
cat "$f"
INSIDE
