#!/usr/bin/env bash
# Tests scripts/prices.sh with a stand-in for docker. Downloads nothing, touches no container.
set -euo pipefail
tmp="$(cd "$(mktemp -d)" && pwd -P)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/bin" "$tmp/repo/scripts" "$tmp/repo/secrets" "$tmp/repo/.git" "$tmp/home"
cp "$(dirname "$0")/prices.sh" "$tmp/repo/scripts/"
cat >"$tmp/bin/docker" <<'D'
#!/bin/sh
echo "$*" >>"$CALLS"
[ "$1" = ps ] && [ -e "$CALLS.running" ] && echo abc
exit 0
D
chmod +x "$tmp/bin/docker"
export PATH="$tmp/bin:$PATH" CALLS="$tmp/calls" HOME="$tmp/home"
unset PRICES_DIR
run() { : >"$CALLS"; "$tmp/repo/scripts/prices.sh" "$@" >"$tmp/out" 2>&1; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; cat "$tmp/out" "$CALLS"; exit 1; fi; }
started() { grep -q '^run -d ' "$CALLS"; }

check "without a word it explains itself" '! run && grep -q "prices.sh count" "$tmp/out" && ! started'
check "no key, no start" '! run count && grep -q massive_api_key "$tmp/out" && ! started'
echo SECRETKEY >"$tmp/repo/secrets/massive_api_key.txt"
check "count starts in the default folder" 'run count && started && grep -q -- "-v $HOME/google-ai/taihoro-prices:/prices" "$CALLS" && [ -d "$HOME/google-ai/taihoro-prices" ]'
check "the key is a read-only file and never shown" 'grep -q "massive_api_key.txt:/run/keys/massive_api_key.txt:ro" "$CALLS" && ! grep -q SECRETKEY "$CALLS" "$tmp/out"'
check "no bot data and no other secret" '! grep -qE "trader-data|tiger|ib_password|telegram|docker.sock" "$CALLS"'
check "a folder in a Git repository is refused" '! PRICES_DIR="$tmp/repo/a/b" run count && grep -q "Git repository" "$tmp/out" && ! started && [ ! -e "$tmp/repo/a" ]'
ln -s "$tmp/repo" "$tmp/link"
check "also behind a link" '! PRICES_DIR="$tmp/link/x" run go && ! started'
check "a short path is refused" '! PRICES_DIR=prices run count && ! started'
check "details wants a contact for the SEC" '! run details && grep -q sec_contact "$tmp/out" && ! started'
echo "A B a@b.co" >"$tmp/repo/secrets/sec_contact.txt"
check "and passes it on as a file" 'run details && started && grep -q "sec_contact.txt:/run/keys/sec_contact.txt:ro" "$CALLS" && ! grep -q "a@b.co" "$CALLS"'
check "count doesn't get it" 'run count && started && ! grep -q sec_contact "$CALLS"'
check "dividends wants the key and nothing more" 'run dividends && started && grep -q "taihoro-prices dividends$" "$CALLS" && grep -q "massive_api_key.txt:/run/keys/massive_api_key.txt:ro" "$CALLS" && ! grep -q sec_contact "$CALLS"'
check "status has no network and no key" 'run status && grep -q -- "--network none" "$CALLS" && ! grep -q "massive_api_key" "$CALLS"'
touch "$CALLS.running"
check "never two at once" '! run go && grep -q "already running" "$tmp/out" && ! started'
check "no delete while it runs" '! run delete && ! grep -q "^run" "$CALLS"'
check "stop stops only this one" 'run stop && [ "$(grep -v "^ps" "$CALLS")" = "stop taihoro-prices" ]'
