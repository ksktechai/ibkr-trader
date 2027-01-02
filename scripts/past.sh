#!/usr/bin/env bash
# The small-cap history test on the downloaded prices (docs/SMALLCAP-HISTORY-TEST.md, docs/PRICE-DOWNLOAD.md).
#
#   scripts/past.sh check      is the program right? October to December 2026. Shows no profit and no loss.
#   scripts/past.sh stage1     the verdict on January 2025 to September 2026. ONCE, after the review and the owner's own yes.
#
# Its own container without a network, a key or a broker. Reads the prices and the bot's saved files, and can change neither.
set -euo pipefail
cd "$(dirname "$0")/.."

dir="${PRICES_DIR:-$HOME/google-ai/taihoro-prices}"
volume="${BOT_VOLUME:-taihoro-trader_trader-data}"

what="${1:-}"
case "$what" in
  check|stage1) ;;
  *) sed -n '4,5p' "$0" | sed 's/^# *//'; exit 2 ;;
esac
# The account shown for information only: the money of the bot's weekly report, and a risk of its own. Read from .env, never printed here.
amount() { [ -f .env ] && sed -n "s/^$1=//p" .env | tail -n 1 | tr -d "\"' " || true; }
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
# One at a time: Docker refuses a second container of this name.
exec docker run --rm --name taihoro-past --network none --user "$(id -u):$(id -g)" --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges:true \
  -e HISTORY_STAGE1_APPROVED="${HISTORY_STAGE1_APPROVED:-}" -e TRADER_REAL_SIZE_START_USD="$(amount TRADER_REAL_SIZE_START_USD)" -e HISTORY_STAGE1_RISK_PCT="$(amount HISTORY_STAGE1_RISK_PCT)" \
  -v "$dir:/prices:ro" -v "$dir/wanted:/wanted" -v "$volume:/bot:ro" \
  --entrypoint java taihoro-past -XX:MaxRAMPercentage=60 -cp "/app/app/*:/app/lib/main/*:/app/lib/boot/*" nz.co.ksktech.trader.past.Main "$what"
