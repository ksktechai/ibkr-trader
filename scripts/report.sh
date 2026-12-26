#!/usr/bin/env bash
# shellcheck disable=SC2016  # single-quoted commands run inside the containers, where their $variables expand
# Collects one trading day into a single text file for review: health, logs of every container (without the
# repetitive noise), and the day's records from all three data volumes. Read-only: it only reads logs and files.
#
#   scripts/report.sh               the latest New York trading day (run it any time the next morning in IST)
#   scripts/report.sh 2026-12-22    a given New York date
#
# Writes reports/<date>.txt (reports/ is gitignored) and prints its path. Contains no keys or passwords; account
# numbers are already masked in the logs.
set -euo pipefail

cd "$(dirname "$0")/.."

DAY="${1:-$(TZ=America/New_York date +%F)}"
if ! [[ "$DAY" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then
  echo "date must look like 2026-12-22" >&2
  exit 2
fi
COMPACT="${DAY//-/}"
OUT="reports/$DAY.txt"
mkdir -p reports
PROFILES=(--profile tiger --profile tiger-trader)

section() { printf '\n\n======== %s ========\n' "$*"; }

# Prints a file from inside a running container, or says why it can't.
show() {
  local service="$1" path="$2"
  printf '\n--- %s:%s\n' "$service" "$path"
  docker compose "${PROFILES[@]}" exec -T "$service" sh -c "cat '$path' 2>/dev/null || echo '(none)'" 2>/dev/null \
    || echo "(container $service not running)"
}

# Runs a shell command inside a running container.
inside() {
  local service="$1"
  shift
  docker compose "${PROFILES[@]}" exec -T "$service" sh -c "$*" 2>/dev/null || echo "(container $service not running)"
}

# Container logs since the start of that New York day, without lines that repeat every few minutes and say nothing:
# Tiger's expected refusal of real-time stock quotes, and Telegram's own HTTP replies (the messages themselves are
# logged under taihoro.bot, and the trader's lines show what was sent).
logs() {
  local service="$1"
  docker compose "${PROFILES[@]}" logs --no-color --since "${DAY}T00:00:00-05:00" "$service" 2>&1 \
    | grep -v 'realTimeQuote\|current device does not have permission\|Current user and device do not have permissions' \
    | grep -v '<<< \[telegram#\|getUpdates' || true
}

{
  echo "taihoro-trader report for New York trading day $DAY"
  echo "made $(date '+%Y-%m-%d %H:%M %Z') on $(hostname -s)"
  echo "git $(git rev-parse --short HEAD 2>/dev/null || echo unknown)"

  section "Health"
  scripts/check.sh status 2>&1 | sed 's/\x1b\[[0-9;]*m//g' || true

  section "Tiger trader: records"
  show tiger-trader /app/data/tiger-trader/trades.csv
  inside tiger-trader 'for f in /app/data/tiger-trader/state-*.properties; do [ -f "$f" ] && { echo "--- $f"; cat "$f"; }; done; true'
  show tiger-trader /app/data/tiger-trader/entries.csv
  show tiger-trader "/app/data/tiger-trader/quotes/$DAY.csv"
  show tiger-trader /app/data/tiger-trader/exits/spreads.csv
  show tiger-trader /app/data/tiger-trader/premium/spreads.csv
  show tiger-trader /app/data/tiger-trader/sameday/trades.csv
  show tiger-trader /app/data/tiger-trader/sameday/entries.csv
  inside tiger-trader 'for f in /app/data/tiger-trader/sameday/state-*.properties; do [ -f "$f" ] && { echo "--- $f"; cat "$f"; }; done; true'
  inside tiger-trader 'ls /app/data/tiger-trader/HALT* 2>/dev/null && cat /app/data/tiger-trader/HALT* || echo "no HALT file"'

  section "Tiger trader: log"
  logs tiger-trader

  section "Tiger collector: files saved for $DAY"
  inside tiger-collector "ls -la /app/data/options/$DAY /app/data/options/$DAY/intraday 2>/dev/null || echo '(nothing saved for $DAY yet)'"

  section "Tiger collector: log"
  logs tiger-collector

  section "IBKR small caps: records for $DAY"
  inside ibkr-trader "for d in smallcap virtual review weekly; do for f in /app/data/\$d/*$DAY* /app/data/\$d/*$COMPACT*; do [ -f \"\$f\" ] && { echo \"--- \$f\"; cat \"\$f\"; }; done; done; true"
  inside ibkr-trader "echo '--- reconcile rows'; grep -e '$DAY' /app/data/reconcile/reconcile.csv 2>/dev/null || echo '(none)'"
  inside ibkr-trader "echo '--- scans'; ls -la /app/data/scans 2>/dev/null | grep -e '$DAY' -e '$COMPACT' || echo '(no scans)'"
  inside ibkr-trader "echo '--- history: stocks with 1-minute bars for $DAY'; ls /app/data/history/$DAY 2>/dev/null | grep -c '[.]csv\$' || true"
  show ibkr-trader /app/data/forward/spy-chart-exit.csv
  inside ibkr-trader "echo '--- journal entries'; grep -e '$DAY' /app/data/journal.jsonl 2>/dev/null || echo '(none)'"

  section "IBKR trader: log"
  logs ibkr-trader

  section "IB Gateway: warnings and errors"
  logs ib-gateway | grep -iE 'error|warn|fail|login|2fa|disconnect|restart' | tail -60 || true
} >"$OUT" 2>&1

echo "Wrote $OUT ($(wc -l <"$OUT" | tr -d ' ') lines)."
echo "Attach it in the chat, or just say 'report done' if Claude can read this folder."
