#!/usr/bin/env bash
# The check of the paper fills: shows the last report, or with "ask" does an evening's work now (not from 07:00 to 18:00 New York on weekdays). Read-only.
set -euo pipefail
cd "$(dirname "$0")/.."
c() { docker compose -f fill-check/docker-compose.yml "$@"; }
[ -n "$(c ps -q fill-check 2>/dev/null)" ] || { echo "The fill check isn't running."; exit 1; }
mkdir -p reports/fill-check
if [ "${1:-}" = ask ]; then c exec -T fill-check java -Xmx128m -cp '/app/fill-check.jar:/app/lib/*' nz.co.ksktech.fillcheck.Main now || exit $?; fi
c exec -T fill-check sh -c 'cat /own/report.txt 2>/dev/null || echo "No report yet: it runs on weekdays at 18:20 New York."' | tee reports/fill-check/report.txt
