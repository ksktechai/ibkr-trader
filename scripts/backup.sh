#!/usr/bin/env bash
# Copies everything the bots have collected (prices, scans, option chains, trade records) out of Docker into dated,
# compressed files, and checks each file before calling it done. Only reads from the containers. docs/BACKUP.md
# By hand; the backup app does it every trading day by itself.
#
#   scripts/backup.sh          make a backup now
#   scripts/backup.sh list     show the backups there are
#
# Where: BACKUP_DIR, from the environment or a BACKUP_DIR=... line in .env (use a folder that Google Drive or iCloud
# syncs, or a USB drive). Default: ~/taihoro-backups. Keeps the newest 14 of each (BACKUP_KEEP).
set -euo pipefail

cd "$(dirname "$0")/.."

if [ -z "${BACKUP_DIR:-}" ] && [ -f .env ]; then
  BACKUP_DIR="$(sed -n 's/^BACKUP_DIR=//p' .env | tail -1 | tr -d "\"'")"
fi
BACKUP_DIR="${BACKUP_DIR:-$HOME/taihoro-backups}"
# shellcheck disable=SC2088  # a literal ~ from .env, which no shell has expanded
case "$BACKUP_DIR" in
  "~/"*) BACKUP_DIR="$HOME/${BACKUP_DIR#??}" ;;
esac
KEEP="${BACKUP_KEEP:-14}"
if ! [[ "$KEEP" =~ ^[1-9][0-9]*$ ]]; then
  echo "BACKUP_KEEP must be a number of at least 1" >&2
  exit 2
fi
PROFILES=(--profile tiger --profile tiger-trader)

# Our own files only: SERVICE-YYYY-MM-DD-HHMM.tar.gz, newest first. Nothing else in the folder is ever touched.
backups_of() {
  find "$BACKUP_DIR" -maxdepth 1 -type f \
    -name "$1-[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]-[0-9][0-9][0-9][0-9].tar.gz" | sort -r
}

if [ "${1:-}" = "list" ]; then
  for service in trader tiger-collector tiger-trader; do
    backups_of "$service" | while read -r f; do printf '%8s  %s\n' "$(du -h "$f" | cut -f1)" "$f"; done
  done
  exit 0
elif [ $# -gt 0 ]; then
  echo "usage: scripts/backup.sh [list]" >&2
  exit 2
fi

# A drive that isn't plugged in, or a cloud folder that isn't there, must not turn into a local folder unnoticed.
if [ ! -d "$BACKUP_DIR" ] && [ ! -d "$(dirname "$BACKUP_DIR")" ]; then
  echo "FAIL $(dirname "$BACKUP_DIR") doesn't exist: is the drive connected?" >&2
  exit 1
fi
mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR" 2>/dev/null || true
STAMP="$(date +%F-%H%M)"
failed=0

backup() {
  local service="$1" container="$1" final part files
  # The IBKR bot's container is ibkr-trader; its copies keep the name "trader", so old and new ones stay one series.
  if [ "$service" = trader ]; then container=ibkr-trader; fi
  final="$BACKUP_DIR/$service-$STAMP.tar.gz"
  part="$final.part"
  # A ".part" file until it has been read back completely, so a half copy never looks like a backup.
  if ! docker compose "${PROFILES[@]}" cp "$container:/app/data" - | gzip > "$part"; then
    echo "FAIL $service: could not copy (is the container there? scripts/check.sh status)"
    rm -f "$part"
    failed=1
    return
  fi
  files="$(gzip -dc "$part" | tar -tf - | grep -vc '/$' || true)"
  if ! gzip -t "$part" || ! gzip -dc "$part" | tar -tf - > /dev/null || [ "${files:-0}" -eq 0 ]; then
    echo "FAIL $service: the copy is empty or damaged"
    rm -f "$part"
    failed=1
    return
  fi
  mv "$part" "$final"
  echo "OK   $service: $files files, $(du -h "$final" | cut -f1)"
  # Old ones go only after a good new one.
  backups_of "$service" | tail -n "+$((KEEP + 1))" | while read -r old; do rm -f "$old"; done
}

for service in trader tiger-collector tiger-trader; do backup "$service"; done

if [ "$failed" -ne 0 ]; then
  echo "NOT complete. Older backups were kept."
  exit 1
fi
echo "Saved in $BACKUP_DIR"
