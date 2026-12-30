#!/usr/bin/env bash
# Builds the fill check from this folder and runs it a single time, read-only (docs/FILL-CHECK.md). For trying it before it is installed: nothing keeps running afterwards.
# It reads the bot's journal, asks the paper gateway for past executions and prices and Nasdaq for its halt list. No key, no order, no bot is touched.
# Result: reports/fill-check/report.txt. Not from 07:00 to 18:00 New York on weekdays. Takes about 5 minutes.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f lib/TwsApi.jar ] || { echo "lib/TwsApi.jar is missing in this folder. Nothing was done." >&2; exit 1; }
bots="${FILL_CHECK_BOTS:-taihoro-trader}"
docker volume inspect "${bots}_trader-data" >/dev/null 2>&1 || { echo "The bot's storage isn't here. Nothing was done." >&2; exit 1; }
gateway="$(docker ps -q --filter "label=com.docker.compose.project=$bots" --filter label=com.docker.compose.service=ib-gateway | head -n 1)"
[ -n "$gateway" ] || { echo "IB Gateway isn't running here. Nothing was done." >&2; exit 1; }
net="$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' "$gateway" | awk '{print $1}')"
echo "Building (with all tests) ..."
docker build -q -f fill-check/Dockerfile -t taihoro-fill-check . >/dev/null
echo "Asking (about 5 minutes) ..."
mkdir -p reports/fill-check
# The evidence goes into the same storage the installed program will use, so nothing is asked twice.
docker run --rm --network "$net" --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges:true --memory 384m \
  -v "${bots}_trader-data:/source/trader:ro" -v taihoro-fill-check_fill-check-data:/own taihoro-fill-check now | tee reports/fill-check/report.txt
