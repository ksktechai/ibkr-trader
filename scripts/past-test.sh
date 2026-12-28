#!/usr/bin/env bash
# Tests scripts/past.sh with a stand-in for docker. Reads no price, touches no container.
set -euo pipefail
tmp="$(cd "$(mktemp -d)" && pwd -P)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/bin" "$tmp/repo/scripts" "$tmp/home"
cp "$(dirname "$0")/past.sh" "$tmp/repo/scripts/"
printf '#!/bin/sh\necho "$*" >>"$CALLS"\n[ "$1" = volume ] && [ -e "$CALLS.novolume" ] && exit 1\nexit 0\n' >"$tmp/bin/docker"
chmod +x "$tmp/bin/docker"
export PATH="$tmp/bin:$PATH" CALLS="$tmp/calls" HOME="$tmp/home"
unset PRICES_DIR BOT_VOLUME
run() { : >"$CALLS"; "$tmp/repo/scripts/past.sh" "$@" >"$tmp/out" 2>&1; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; cat "$tmp/out" "$CALLS"; exit 1; fi; }
started() { grep -q '^run ' "$CALLS"; }

check "without a word it explains itself" '! run && grep -q "past.sh check" "$tmp/out"'
check "no prices, no start" '! run check && ! started'
mkdir -p "$HOME/google-ai/taihoro-prices/grouped"
check "the check runs without a network" 'run check && started && grep -q -- "--network none" "$CALLS"'
check "prices and bot files are read-only" 'grep -q -- "taihoro-prices:/prices:ro" "$CALLS" && grep -q -- "taihoro-trader_trader-data:/bot:ro" "$CALLS"'
check "no key and no secret" '! grep -qE "secrets|keys|telegram|docker.sock" "$CALLS"'
check "it doesn'\''t touch the bot" '! grep -qE "^(compose|stop|restart|rm)" "$CALLS"'
touch "$CALLS.novolume"
check "a missing volume is never made" '! run check && ! started'
