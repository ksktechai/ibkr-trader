#!/usr/bin/env bash
# Runs every minute INSIDE the ib-gateway container, as its Docker health check (docker-compose.yml, docs/WATCHDOG.md).
# Asks IB Gateway for its version, the first step of every API connection. No login, no account, no orders.
# After 5 failures in a row it stops the container's main process, and Docker starts the container again.
#
# Deliberately cautious, because every restart is a new login at IBKR:
#   - acts only Monday to Friday 07:00 to 17:00 New York (outside that it only reports)
#   - leaves a starting gateway alone for 5 minutes
#   - at most 3 restarts a day, at least 20 minutes apart
#   - only a gateway that has answered this check before: if it never does, the check is wrong or the login fails,
#     and restarting wouldn't help
#   - only for the paper login: on a live one a restart can mean a 2FA prompt nobody answers
#
# Exit 0 = healthy, 1 = not answering. The WATCHDOG_ settings are for the tests and scripts/test-watchdog.sh.
set -u

MAIN="${WATCHDOG_PID:-1}"
DIR="${WATCHDOG_DIR:-$HOME/.watchdog}"
FAILURES_NEEDED=5
GRACE_SECONDS="${WATCHDOG_GRACE:-300}"
MAX_RESTARTS=3
GAP_SECONDS="${WATCHDOG_GAP:-1200}"
ZONE="EST5EDT,M3.2.0,M11.1.0"          # New York, spelled out: the image may have no time zone files
NOW="${WATCHDOG_NOW:-$(date +%s)}"
if [ "${TRADING_MODE:-paper}" = live ]; then PORT="${WATCHDOG_PORT:-4001}"; else PORT="${WATCHDOG_PORT:-4002}"; fi

mkdir -p "$DIR" 2>/dev/null
ny() { TZ="$ZONE" date -d "@$NOW" "+$1"; }
# Also to the container's own log, so "docker compose logs ib-gateway" and the daily report show it.
say() { echo "[watchdog] $*"; { echo "$(ny '%F %T') WARN [watchdog] $*" >>"/proc/$MAIN/fd/1"; } 2>/dev/null; true; }
number() { local n; n="$(cat "$1" 2>/dev/null)"; case "$n" in '' | *[!0-9]*) echo 0 ;; *) echo "$n" ;; esac; }

# How long the main process has been running, and when it started (tells one run of the container from the next).
stat_line="$(cat "/proc/$MAIN/stat" 2>/dev/null)"
set -- ${stat_line##*) }
ticks="${20:-0}"
up="$(cut -d. -f1 /proc/uptime)"
age=$((up - ticks / 100))

answers() {
  timeout 10 bash -c '
    exec 3<>"/dev/tcp/127.0.0.1/$1" || exit 1
    printf "API\0\0\0\0\011v100..222" >&3
    [ "$(head -c 5 <&3 | wc -c)" -eq 5 ]' _ "$PORT" 2>/dev/null
}

if answers; then
  [ "$(number "$DIR/failures")" -ge "$FAILURES_NEEDED" ] && say "IB Gateway answers again"
  echo 0 >"$DIR/failures"
  : >"$DIR/answered"
  rm -f "$DIR/stopping"
  echo "IB Gateway answers"
  exit 0
fi

# The main process was told to stop but is still here, more than a minute later: end everything around it.
if [ "$(cat "$DIR/stopping" 2>/dev/null)" = "$ticks" ]; then
  say "still not stopped: ending the remaining processes"
  if [ "$MAIN" = 1 ]; then kill -KILL -1; else kill -KILL "$MAIN"; fi
  exit 1
fi

if [ "$age" -lt "$GRACE_SECONDS" ]; then
  echo 0 >"$DIR/failures"
  echo "starting (${age}s)"
  exit 1
fi

failures=$(($(number "$DIR/failures") + 1))
echo "$failures" >"$DIR/failures"
echo "no answer, $failures in a row"
[ "$failures" -lt "$FAILURES_NEEDED" ] && exit 1

# Says the reason for not acting once, not every minute.
hold() { [ "$failures" -eq "$FAILURES_NEEDED" ] && say "IB Gateway has not answered $failures times in a row. Not restarting: $*"; exit 1; }

[ "${TRADING_MODE:-paper}" = paper ] || hold "only the paper login is restarted automatically"
[ -e "$DIR/answered" ] || hold "it has never answered since this container was made. Look at it: docker compose logs ib-gateway"
if [ "${WATCHDOG_ANYTIME:-false}" != true ]; then
  day="$(ny %u)"
  hour="$((10#$(ny %H)))"
  if [ "$day" -gt 5 ] || [ "$hour" -lt 7 ] || [ "$hour" -ge 17 ]; then
    # Counts again from the start, so it acts a few minutes after 07:00 if the gateway is still silent then.
    hold_failures=$((FAILURES_NEEDED - 1))
    [ -e "$DIR/quiet" ] || say "IB Gateway does not answer. Not restarting outside 07:00 to 17:00 New York, Monday to Friday"
    : >"$DIR/quiet"
    echo "$hold_failures" >"$DIR/failures"
    exit 1
  fi
fi
rm -f "$DIR/quiet"
today="$(ny %F)"
count="$(grep -c "^$today " "$DIR/restarts" 2>/dev/null)"
[ "${count:-0}" -lt "$MAX_RESTARTS" ] || hold "already $MAX_RESTARTS restarts today. Look at it: docker compose logs ib-gateway"
last="$(tail -1 "$DIR/restarts" 2>/dev/null | cut -d' ' -f2)"
[ $((NOW - ${last:-0})) -ge "$GAP_SECONDS" ] || { echo "waiting after the last restart"; exit 1; }

# Written down first: if this can't be saved, the daily limit wouldn't hold, so no restart.
echo "$today $NOW" >>"$DIR/restarts" || hold "can't write $DIR"
echo "$ticks" >"$DIR/stopping"
echo 0 >"$DIR/failures"
say "IB Gateway has not answered $failures times in a row: restarting it (number $((${count:-0} + 1)) of at most $MAX_RESTARTS today)"
kill -TERM "$MAIN"
exit 1
