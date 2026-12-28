#!/usr/bin/env bash
# "I'm here": tells Healthchecks.io every 5 minutes that the IBKR bot is alive and connected (docs/IM-HERE.md).
# If that stops, because the Mac sleeps, has no power or no internet, or the bot is down, Healthchecks.io warns the owner.
#
# Sends an empty message to one private address, and nothing else: no price, position, balance, name or key.
# Asks the bot only for its health page. Gives no commands and has no broker keys.
#
#   im-here.sh          for ever, every 5 minutes
#   im-here.sh once     one time, says what happened; exit 0 = sent
set -u

BOT="http://ibkr-trader:8080/q/health"
ADDRESS_FILE="${IMHERE_ADDRESS_FILE:-/run/keys/healthchecks_url.txt}"
EVERY=300
TRIES=3
RETRY_AFTER=20

say() { echo "[im-here] $*"; }

# The address is a secret: whoever has it can fake "I'm here". It is never printed and never on a command line.
address="$(tr -d '[:space:]' <"$ADDRESS_FILE" 2>/dev/null)"
if ! [[ "$address" =~ ^https://hc-ping\.com/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]; then
  say "STOP: secrets/healthchecks_url.txt must hold the check's address and nothing else (docs/IM-HERE.md)"
  exit 2
fi

# Prints why the bot isn't well, or nothing.
bot_trouble() {
  case "$(curl -s -m 10 -o /dev/null -w '%{http_code}' "$BOT" 2>/dev/null)" in
    200) ;;
    503) echo "the bot runs but isn't connected to IBKR" ;;
    *) echo "the bot doesn't answer" ;;
  esac
}

# Healthchecks.io answers "200 OK" for an address it doesn't know, too. Only the word itself counts.
send() {
  local n answer
  for ((n = 1; n <= TRIES; n++)); do
    answer="$(printf 'url = "%s"\n' "$address" | curl -s -m 10 -X POST --data '' --config - 2>/dev/null)"
    [ "$answer" = OK ] && return 0
    case "$answer" in
      *"not found"*) trouble="Healthchecks.io doesn't know this address. Was the check removed or copied?"; return 1 ;;
    esac
    [ "$n" -lt "$TRIES" ] && sleep "$RETRY_AFTER"
  done
  trouble="Healthchecks.io can't be reached"
  return 1
}

last=""
round() {
  trouble="$(bot_trouble)"
  local now
  if [ -n "$trouble" ]; then now="not saying it: $trouble"
  elif send; then now="the bot is well, and Healthchecks.io knows"
  else now="not said: $trouble"; fi
  [ "$now" = "$last" ] || say "$now"      # only when it changes, so the log stays short
  last="$now"
  [ "$now" = "the bot is well, and Healthchecks.io knows" ]
}

if [ "${1:-}" = once ]; then round; exit; fi
trap 'exit 0' TERM INT
while :; do
  round || true
  sleep "$EVERY" &
  wait $!
done
