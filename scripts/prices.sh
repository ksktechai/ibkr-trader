#!/usr/bin/env bash
# Downloads old prices for the small-cap history test (docs/PRICE-DOWNLOAD.md). Has nothing to do with the running bots:
# its own container, no broker keys, no access to the bots' data.
#
#   scripts/prices.sh count      first steps, then the exact number of requests; waits for your go (about 3 hours)
#   scripts/prices.sh go         the minutes (days); the same command goes on after a stop or a restart
#   scripts/prices.sh details    what scripts/past.sh check asked for: share types on the exact day, company sizes
#   scripts/prices.sh dividends  what stocks paid, for the dips test (some minutes); nothing else is asked
#   scripts/prices.sh logs       what it is doing (Ctrl+C leaves the download running)
#   scripts/prices.sh status     what is there
#   scripts/prices.sh stop       stop for now
#   scripts/prices.sh delete     show the downloaded prices and delete them after you type "delete"
#
# Where: ~/google-ai/taihoro-prices, or PRICES_DIR. Never inside a Git repository.
set -euo pipefail
cd "$(dirname "$0")/.."

name=taihoro-prices
key="$PWD/secrets/massive_api_key.txt"
dir="${PRICES_DIR:-$HOME/google-ai/taihoro-prices}"
what="${1:-}"

running() { [ -n "$(docker ps -q --filter "name=^/$name\$")" ]; }

case "$what" in
  logs) exec docker logs --tail 40 -f "$name" ;;
  stop) if running; then docker stop "$name" >/dev/null; echo "Stopped. The same command goes on from here."; else echo "It isn't running."; fi; exit 0 ;;
  count|go|details|dividends|status|delete) ;;
  *) sed -n '5,12s/^# \{0,1\}//p' "$0"; exit 2 ;;
esac

case "$dir" in
  /*) ;;
  *) echo "PRICES_DIR must be a full path" >&2; exit 2 ;;
esac
# Checked before the folder is made: the program in the container can't see what is around it.
up="$dir"
while [ ! -d "$up" ]; do up="$(dirname "$up")"; done
up="$(cd "$up" && pwd -P)"
while :; do
  if [ -e "$up/.git" ]; then echo "STOP: $dir is inside a Git repository ($up). Prices never go there." >&2; exit 1; fi
  [ "$up" = / ] && break
  up="$(dirname "$up")"
done
extra=()
if [ "$what" = details ]; then
  contact="$PWD/secrets/sec_contact.txt"
  [ -s "$contact" ] || { echo "STOP: put your name and e-mail address in secrets/sec_contact.txt first (docs/PRICE-DOWNLOAD.md)" >&2; exit 1; }
  extra=(-v "$contact:/run/keys/sec_contact.txt:ro")
fi
if [ "$what" = count ] || [ "$what" = go ] || [ "$what" = details ] || [ "$what" = dividends ]; then
  [ -s "$key" ] || { echo "STOP: put your Massive key in secrets/massive_api_key.txt first (docs/PRICE-DOWNLOAD.md)" >&2; exit 1; }
  if running; then echo "It is already running. See: scripts/prices.sh logs"; exit 1; fi
fi
mkdir -p "$dir"

docker build -q -t "$name" price-download >/dev/null
common=(--user "$(id -u):$(id -g)" --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges:true -v "$dir:/prices")

case "$what" in
  status) exec docker run --rm --network none "${common[@]}" "$name" status ;;
  delete)
    if running; then echo "Stop the download first: scripts/prices.sh stop"; exit 1; fi
    exec docker run --rm -i --network none "${common[@]}" "$name" delete ;;
esac
docker rm "$name" >/dev/null 2>&1 || true   # the last, finished run
docker run -d --name "$name" --log-opt max-size=10m --log-opt max-file=3 "${common[@]}" \
  -v "$key:/run/keys/massive_api_key.txt:ro" ${extra[@]+"${extra[@]}"} "$name" "$what" >/dev/null
echo "Started. See what it does: scripts/prices.sh logs"
