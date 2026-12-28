#!/usr/bin/env bash
# Read-only health checks for taihoro-trader. Places, changes and cancels no orders.
#
#   scripts/check.sh            everything below, in order
#   scripts/check.sh status     containers, health endpoint, Docker disk use
#   scripts/check.sh ibkr       IBKR connection check (paper account, positions, bars)
#   scripts/check.sh tiger      Tiger trader check (paper account, prices, candidate spreads, scorecard)
#   scripts/check.sh quotes     Tiger quote study: how old the option prices are (reads saved records only)
#   scripts/check.sh exits      exit study: what other exits would have made (reads saved records only)
#   scripts/check.sh premium    premium study: expected against real swing (reads saved records only)
#   scripts/check.sh collector  Tiger collector check (permissions, expiries, one chain)
#   scripts/check.sh data       is IBKR data real-time or delayed? (live-quote access any time, bars from 04:00 NY)
#   scripts/check.sh logs       recent errors and warnings of every container
#
# Run it from anywhere; it works in the repository folder. Each check exits on its own.
set -euo pipefail

cd "$(dirname "$0")/.."

# The running trader uses IBKR client ID 17; the check needs a different one or IBKR refuses the connection.
CHECK_CLIENT_ID="${CHECK_CLIENT_ID:-18}"
PROFILES=(--profile tiger --profile tiger-trader --profile backup --profile im-here)

bold() { printf '\n\033[1m== %s ==\033[0m\n' "$*"; }
ok() { printf '\033[32mOK\033[0m   %s\n' "$*"; }
warn() { printf '\033[33mWARN\033[0m %s\n' "$*"; }
fail() { printf '\033[31mFAIL\033[0m %s\n' "$*"; }

# Runs a check container, shows its output, and reports the verdict line it ends with.
run_check() {
  local name="$1" pass="$2"
  shift 2
  local out
  out="$("$@" 2>&1)" || true
  # [check] lines (the Tiger tools put a timestamp first), and real errors. Tiger's refusal of a real-time STOCK
  # quote is expected without Nasdaq Basic: the tools fall back to the free delayed price, so it is left out.
  printf '%s\n' "$out" | grep -E '\[check\]|ERROR|FAILED' \
    | grep -v 'realTimeQuote.*permission denied\|FAILED Tiger 4: 4000:permission denied' || true
  if grep -q "$pass" <<<"$out"; then
    ok "$name"
  else
    fail "$name (full output: run the command below)"
    printf '     %s\n' "$*"
    if grep -q 'error code=162' <<<"$out"; then
      warn "IBKR error 162: the live account is logged in somewhere else (website, phone app, TWS)."
      warn "Log out everywhere, wait a minute and run this again."
    fi
    return 1
  fi
}

check_status() {
  bold "Containers"
  docker compose "${PROFILES[@]}" ps --format 'table {{.Service}}\t{{.Status}}'
  local states
  states="$(docker compose "${PROFILES[@]}" ps --format '{{.Status}}')"
  # The IBKR bot's container was called "trader" until 25 Dec 2026. An old one must not stay next to the new one.
  if [ -n "$(docker ps -aq --filter label=com.docker.compose.service=trader --filter label=com.docker.compose.oneoff=False \
      --filter "label=com.docker.compose.project.working_dir=$PWD")" ]; then
    fail "the old container \"trader\" is still there. Two bots must not run on one account."
    warn "Remove it (the data stays), see docs/GETTING_STARTED.md, \"The IBKR bot's new name\""
  fi
  if grep -qi 'restarting' <<<"$states"; then
    fail "a container keeps restarting: scripts/check.sh logs"
  fi

  bold "IBKR trader health (localhost:8080/q/health)"
  local health
  if health="$(curl -s --max-time 5 localhost:8080/q/health)"; then
    if grep -q '"status": *"UP"' <<<"$health"; then
      ok "health UP"
    else
      fail "health: $(tr -d ' \n' <<<"$health")"
      warn "broker DOWN = the trader isn't connected to IB Gateway (e.g. after a gateway restart)."
      warn "Send /status to the bot on Telegram to reconnect now; it also retries every 5 minutes from 08:00 New York."
    fi
  else
    fail "no answer on localhost:8080 (is the trader running?)"
  fi

  bold "Docker disk use"
  docker system df
  warn "If space runs low: docker builder prune -af && docker image prune -af (never add --volumes)"
}

check_ibkr() {
  bold "IBKR connection check (read-only, client ID $CHECK_CLIENT_ID)"
  run_check "IBKR" '\[check\] CHECK OK' \
    docker compose run --rm -e CHECK_ONLY=true -e TRADER_GATEWAY_CLIENT_ID="$CHECK_CLIENT_ID" ibkr-trader
}

check_tiger() {
  bold "Tiger trader check (read-only)"
  run_check "Tiger trader" '\[check\] CHECK OK' \
    env CHECK_ONLY=true docker compose --profile tiger-trader run --rm tiger-trader
}

check_quotes() {
  bold "Tiger quote study (saved records only, no connection to Tiger)"
  run_check "quote study" '\[check\] CHECK OK' \
    docker compose --profile tiger-trader run --rm -e QUOTE_REPORT=true tiger-trader
}

check_exits() {
  bold "Exit study (saved records only, no connection to Tiger)"
  run_check "exit study" '\[check\] CHECK OK' \
    docker compose --profile tiger-trader run --rm -e EXIT_REPORT=true tiger-trader
}

check_premium() {
  bold "Premium study (saved records only, no connection to Tiger)"
  run_check "premium study" '\[check\] CHECK OK' \
    docker compose --profile tiger-trader run --rm -e PREMIUM_REPORT=true tiger-trader
}

check_collector() {
  bold "Tiger collector check (read-only)"
  run_check "Tiger collector" '\[check\] CHECK OK' \
    env CHECK_ONLY=true docker compose --profile tiger run --rm tiger-collector
}

check_data() {
  bold "IBKR market data: real-time or delayed?"
  local out bars
  out="$(docker compose run --rm -e CHECK_ONLY=true -e TRADER_GATEWAY_CLIENT_ID=23 ibkr-trader 2>&1 | grep -E '\[check\] (market data|live quote)' || true)"
  if [ -z "$out" ]; then
    warn "no answer from the read-only check (is ib-gateway running? try: scripts/check.sh ibkr)"
    return 1
  fi
  printf '%s\n' "$out"
  # The bars decide: the bot trades on them. Without fresh bars (market closed), the live-quote answers are the hint.
  bars="$(grep 'market data:' <<<"$out" || true)"
  if grep -q 'BLOCKED' <<<"$out"; then
    warn "the live account is logged in elsewhere (website, phone app, TWS): log out there and run this again"
    return 1
  elif grep -q 'DELAYED' <<<"$bars"; then
    warn "still DELAYED: the bot won't trade"
    return 1
  elif grep -qE 'live quote .*: (NO|PARTLY) ' <<<"$out"; then
    warn "IBKR refuses some or all real-time quotes: check the subscriptions and paper sharing (docs/MARKETDATA.md)"
    return 1
  elif grep -q 'REAL-TIME' <<<"$bars"; then
    ok "real-time"
  elif [ "$(grep -cE 'live quote .*: YES ' <<<"$out")" -eq 3 ]; then
    ok "real-time quotes allowed. No fresh bars to test now: run this again after 04:00 New York (2:30 pm IST) to be sure"
  else
    warn "can't tell now: run this again after 04:00 New York (2:30 pm IST) on a trading day"
  fi
}

check_logs() {
  bold "Errors and warnings, last 2 hours"
  docker compose "${PROFILES[@]}" logs --since 2h 2>&1 | grep -E 'ERROR|WARN|FAILED|HALT' | grep -v 'telegram poll failed' | tail -40 || true
}

case "${1:-all}" in
  status) check_status ;;
  ibkr) check_ibkr ;;
  tiger) check_tiger ;;
  quotes) check_quotes ;;
  exits) check_exits ;;
  premium) check_premium ;;
  collector) check_collector ;;
  data) check_data ;;
  logs) check_logs ;;
  all)
    rc=0
    check_status || rc=1
    check_ibkr || rc=1
    check_tiger || rc=1
    check_collector || rc=1
    bold "Summary"
    if [ "$rc" -eq 0 ]; then ok "all checks passed"; else fail "something failed: see above"; fi
    exit "$rc"
    ;;
  -h | --help | help) sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//' ;;
  *)
    echo "unknown check: $1 (try: scripts/check.sh help)" >&2
    exit 2
    ;;
esac
