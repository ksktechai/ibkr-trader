#!/usr/bin/env bash
# How the watcher is doing: one look now, and what it wrote down since the start. It only reads.
set -uo pipefail
cd "$(dirname "$0")/.."
c() { docker compose -f watcher/docker-compose.yml "$@"; }
[ -n "$(c ps -q watcher 2>/dev/null)" ] || { echo "NOT RUNNING"; exit 1; }
mkdir -p reports/watcher
{
  echo "Watcher, $(date -u +'%Y-%m-%d %H:%M') UTC"; c ps --format '{{.Status}}' watcher
  echo; echo "One look now:"; c exec -T watcher java -Xmx64m -cp /app/watcher.jar nz.co.ksktech.watcher.Main check
  echo; echo "Written down:"; c exec -T watcher sh -c 'cat /own/log/20*.txt 2>/dev/null || echo nothing yet; if [ -s /own/refused.txt ]; then echo; echo "Refused by Telegram:"; cat /own/refused.txt; fi; if [ -s /own/log/dropped.txt ]; then echo; echo "Not kept, too many were waiting (the last 50):"; tail -n 50 /own/log/dropped.txt; fi'
} | tee reports/watcher/status.txt
