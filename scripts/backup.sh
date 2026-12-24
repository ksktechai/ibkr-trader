#!/usr/bin/env bash
# Copies everything the bots have collected (prices, scans, option chains, trade records) out of Docker into dated,
# compressed files, and checks each file before calling it done. Only reads from the containers. docs/BACKUP.md
#
#   scripts/backup.sh          make a backup now
#   scripts/backup.sh list     show the backups there are
#   scripts/backup.sh install  Mac: back up by itself after every trading day (and "uninstall" to stop that)
#   scripts/backup.sh auto     what that does every hour: a backup if the last trading day has none yet
#
# Where: BACKUP_DIR, from the environment or a BACKUP_DIR=... line in .env (use a folder that Google Drive or iCloud
# syncs, or a USB drive). Default: ~/taihoro-backups. Keeps the newest 14 of each (BACKUP_KEEP).
set -euo pipefail

cd "$(dirname "$0")/.."

# One value from .env. The file is never executed or printed.
setting() { [ -f .env ] && sed -n "s/^$1=//p" .env | tail -1 | tr -d "\"'\r" || true; }

if [ -z "${BACKUP_DIR:-}" ]; then BACKUP_DIR="$(setting BACKUP_DIR)"; fi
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
  find "$BACKUP_DIR/" -maxdepth 1 -type f \
    -name "$1-[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]-[0-9][0-9][0-9][0-9].tar.gz" | sort -r
}

LABEL="nz.co.ksktech.taihoro-backup"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
LOG="$HOME/Library/Logs/taihoro-backup.log"

# The New York day whose session and downloads are finished: a day counts from 18:00 New York on. New York time, so
# it keeps working when the Mac travels to another time zone.
finished_day() {
  TZ=America/New_York date -v-18H "+$1" 2>/dev/null || TZ=America/New_York date -d '18 hours ago' "+$1"
}

# A line on Telegram through the trader's bot. The token goes in through a pipe, so it shows in no process list.
tell() {
  local token chat
  token="$(cat secrets/telegram_token.txt 2>/dev/null || true)"
  chat="$(setting TELEGRAM_CHAT_ID)"
  if [ -z "$token" ] || [ -z "$chat" ]; then return 0; fi
  printf 'url = "https://api.telegram.org/bot%s/sendMessage"\n' "$token" \
    | curl -sS -m 20 -o /dev/null --config - --data-urlencode "chat_id=$chat" --data-urlencode "text=$1" 2>/dev/null \
    || echo "(could not send the Telegram message)"
}

case "${1:-}" in
  "") ;;
  list)
    for service in trader tiger-collector tiger-trader; do
      backups_of "$service" | while read -r f; do printf '%8s  %s\n' "$(du -h "$f" | cut -f1)" "$f"; done
    done
    exit 0
    ;;
  auto)
    day="$(finished_day %F)"
    if [ "$(finished_day %u)" -gt 5 ]; then exit 0; fi
    if [ "$(cat "$BACKUP_DIR/.last-day" 2>/dev/null || true)" = "$day" ]; then exit 0; fi
    echo "== $(date '+%F %H:%M') backup for New York day $day"
    if out="$("$PWD/scripts/backup.sh" 2>&1)"; then
      echo "$out"
      echo "$day" > "$BACKUP_DIR/.last-day"
      tell "Backup for $day saved: $(echo "$out" | sed -n 's/^OK *//p' | paste -sd ';' - | sed 's/;/; /g')"
    else
      echo "$out"
      # Tries again every hour; says so once per day.
      if [ "$(cat "$LOG.failed" 2>/dev/null || true)" != "$day" ]; then
        tell "BACKUP FAILED for $day (trying again every hour): $(echo "$out" | grep -v '^OK' | tail -3 | paste -sd ' ' -)"
        echo "$day" > "$LOG.failed" 2>/dev/null || true
      fi
      exit 1
    fi
    exit 0
    ;;
  install)
    if [ "$(uname)" != "Darwin" ]; then echo "install is for macOS; elsewhere run 'scripts/backup.sh auto' from cron" >&2; exit 2; fi
    mkdir -p "$(dirname "$PLIST")" "$(dirname "$LOG")"
    cat > "$PLIST" <<XML
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>/bin/bash</string><string>$PWD/scripts/backup.sh</string><string>auto</string></array>
  <key>EnvironmentVariables</key><dict><key>PATH</key>
    <string>/usr/local/bin:/opt/homebrew/bin:$HOME/.docker/bin:/usr/bin:/bin:/usr/sbin:/sbin</string></dict>
  <key>StartInterval</key><integer>3600</integer>
  <key>RunAtLoad</key><true/>
  <key>StandardOutPath</key><string>$LOG</string>
  <key>StandardErrorPath</key><string>$LOG</string>
</dict></plist>
XML
    launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
    launchctl bootstrap "gui/$(id -u)" "$PLIST"
    echo "Installed: checks every hour, one backup per trading day into $BACKUP_DIR"
    echo "Its log: $LOG"
    exit 0
    ;;
  uninstall)
    launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
    rm -f "$PLIST"
    echo "Automatic backups are off. The backups already made are kept."
    exit 0
    ;;
  *)
    echo "usage: scripts/backup.sh [list|auto|install|uninstall]" >&2
    exit 2
    ;;
esac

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
  local service="$1" final part files
  final="$BACKUP_DIR/$service-$STAMP.tar.gz"
  part="$final.part"
  # A ".part" file until it has been read back completely, so a half copy never looks like a backup.
  if ! docker compose "${PROFILES[@]}" cp "$service:/app/data" - | gzip > "$part"; then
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
