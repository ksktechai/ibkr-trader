#!/usr/bin/env bash
# Quiet times for the watcher, for planned work. They end by themselves, after 72 hours at the latest. Nothing in any bot changes.
#   watcher/quiet.sh 90m [area] [reason]     quiet from now on, for 90 minutes (or 6h)
#   watcher/quiet.sh                         what is set
#   watcher/quiet.sh off                     none any more
# area: all (if you leave it out), ibkr, tiger, collector, c2 or watcher
set -euo pipefail
cd "$(dirname "$0")"
f=control/quiet.csv
case "${1:-}" in
  "") if [ -s "$f" ]; then cat "$f"; else echo "No quiet time is set."; fi; exit 0 ;;
  off) rm -f "$f"; echo "No quiet time any more."; exit 0 ;;
esac
[[ "$1" =~ ^([1-9][0-9]{0,3})([mh])$ ]] || { echo "How long? For example 90m or 6h" >&2; exit 2; }
minutes="${BASH_REMATCH[1]}"; [ "${BASH_REMATCH[2]}" = m ] || minutes=$((minutes * 60))
[ "$minutes" -le 4320 ] || { echo "72 hours at most" >&2; exit 2; }
area="${2:-all}"
case "$area" in all | ibkr | tiger | collector | c2 | watcher) ;; *) echo "area: all, ibkr, tiger, collector, c2 or watcher" >&2; exit 2 ;; esac
now="${QUIET_NOW:-$(date +%s)}"
at() { date -u -r "$1" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d "@$1" +%Y-%m-%dT%H:%M:%SZ; }   # macOS, or Linux
reason="$(printf '%s' "${*:3}" | tr -cd '[:alnum:] .:-')"
mkdir -p control
printf '%s,%s,%s,%s\n' "$(at "$now")" "$(at $((now + minutes * 60)))" "$area" "$reason" >>"$f"
echo "Quiet for $area until $(at $((now + minutes * 60))) (UTC). Urgent messages too."
