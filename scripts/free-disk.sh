#!/usr/bin/env bash
# Frees Docker disk space WITHOUT touching data: removes build cache and images no container uses.
# Volumes (journal, trades, saved history and option chains) are never removed.
#
#   scripts/free-disk.sh        show usage, clean, show usage again
set -euo pipefail

cd "$(dirname "$0")/.."

echo "== Before =="
docker system df
echo
docker builder prune -af
docker image prune -af
echo
echo "== After =="
docker system df
echo
echo "Volumes were not touched. Start everything again with:"
echo "  docker compose --profile tiger --profile tiger-trader --profile backup up -d   (leave out what you don't use)"
