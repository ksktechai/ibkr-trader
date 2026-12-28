#!/usr/bin/env bash
# The small-cap history test on the downloaded prices (docs/SMALLCAP-HISTORY-TEST.md, docs/PRICE-DOWNLOAD.md).
#
#   scripts/past.sh check      is the program right? October to December 2026. Shows no profit and no loss.
#
# Its own container without a network, a key or a broker. Reads the prices and the bot's saved files, and can change neither.
set -euo pipefail
cd "$(dirname "$0")/.."

dir="${PRICES_DIR:-$HOME/google-ai/taihoro-prices}"
volume="${BOT_VOLUME:-taihoro-trader_trader-data}"

[ "${1:-}" = check ] || { sed -n '4p' "$0" | sed 's/^# *//'; exit 2; }
case "$dir" in
  /*) ;;
  *) echo "PRICES_DIR must be a full path" >&2; exit 2 ;;
esac
[ -d "$dir/grouped" ] || { echo "STOP: no prices in $dir yet. First: scripts/prices.sh count" >&2; exit 1; }
# Asked first, because "docker run" would quietly make an empty one.
docker volume inspect "$volume" >/dev/null 2>&1 || { echo "STOP: the bot's data ($volume) isn't there. Another name? Set BOT_VOLUME" >&2; exit 1; }
mkdir -p "$dir/wanted"

echo "Building ..."
docker build -q -t taihoro-past . >/dev/null
exec docker run --rm --network none --user "$(id -u):$(id -g)" --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges:true \
  -v "$dir:/prices:ro" -v "$dir/wanted:/wanted" -v "$volume:/bot:ro" \
  --entrypoint java taihoro-past -XX:MaxRAMPercentage=60 -cp "/app/app/*:/app/lib/main/*:/app/lib/boot/*" nz.co.ksktech.trader.past.Main check
