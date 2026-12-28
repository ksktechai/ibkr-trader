#!/usr/bin/env bash
# Practice for the gateway watchdog (docs/WATCHDOG.md): freezes IB Gateway on purpose and checks that the watchdog
# notices, restarts it, and that it logs in again. Places no orders. Takes about 2 minutes; the bot loses its
# connection meanwhile. Refuses while the US market is open or about to be.
set -euo pipefail
cd "$(dirname "$0")/.."

day="$(TZ=America/New_York date +%u)"
hour="$((10#$(TZ=America/New_York date +%H)))"
if [ "$day" -le 5 ] && [ "$hour" -ge 4 ] && [ "$hour" -lt 20 ]; then
  echo "Not now: it is $(TZ=America/New_York date '+%A %H:%M') in New York. Run this at the weekend, or on a weekday before 04:00 or after 20:00 New York." >&2
  exit 2
fi

in_gateway() { docker compose exec -T "$@"; }
check() { in_gateway ib-gateway bash /watchdog/watchdog.sh; }
# The same check with its own notes: Docker runs the real one every minute, and the two must not mix up their counts.
practice() {
  in_gateway -e WATCHDOG_DIR=/tmp/watchdog-practice -e WATCHDOG_ANYTIME=true -e WATCHDOG_GRACE=0 -e WATCHDOG_GAP=0 \
    ib-gateway bash /watchdog/watchdog.sh
}
restarts() { docker inspect -f '{{.RestartCount}}' "$(docker compose ps -q ib-gateway)"; }

echo "1. Is it healthy now?"
in_gateway ib-gateway rm -rf /tmp/watchdog-practice || true
if ! practice; then
  echo "FAIL IB Gateway doesn't answer the watchdog. Nothing was changed. If it was started less than 2 minutes ago, wait and try again."
  exit 1
fi
before="$(restarts)"

echo "2. Freezing IB Gateway, as if it hung ..."
trap 'in_gateway ib-gateway pkill -CONT java >/dev/null 2>&1 || true' EXIT
in_gateway ib-gateway pkill -STOP java

echo "3. The watchdog's checks (normally one a minute):"
for _ in 1 2 3 4 5; do
  practice || true
  sleep 2
done
# Ending takes a few seconds. Should the main process refuse to stop, the next check ends it.
for n in $(seq 1 20); do
  if [ "$(restarts)" != "$before" ]; then break; fi
  if [ "$n" -eq 10 ]; then practice || true; fi
  sleep 2
done
if [ "$(restarts)" = "$before" ]; then
  echo "FAIL The watchdog didn't restart the container. Unfreezing IB Gateway again; send /status to the bot in a minute."
  exit 1
fi

trap - EXIT
echo "4. Waiting for the new login (up to 4 minutes) ..."
for _ in $(seq 1 48); do
  if check >/dev/null 2>&1; then
    echo "OK   The watchdog restarted IB Gateway and it answers again. Now send /status to the bot: it should say connected."
    exit 0
  fi
  sleep 5
done
echo "FAIL IB Gateway isn't back. Restart it by hand: docker compose restart ib-gateway"
exit 1
