#!/usr/bin/env bash
# Tests im-here/im-here.sh with a stand-in for curl. Sends nothing to anybody.
set -euo pipefail
script="$(cd "$(dirname "$0")/.." && pwd)/im-here/im-here.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin"
secret="https://hc-ping.com/01234567-89ab-cdef-0123-456789abcdef"
cat >"$tmp/bin/curl" <<'C'
#!/usr/bin/env bash
if [[ "$*" == *"/q/health"* ]]; then
  echo "bot $*" >>"$T/calls"; cat "$T/bot"
else
  echo "ping $* | $(cat)" >>"$T/calls"; cat "$T/hc"
fi
C
printf '#!/bin/sh\necho "sleep $1" >>"$T/calls"\nn=$(grep -c "^sleep 300" "$T/calls")\n[ "$1" = 300 ] && { [ -e "$T/next$n" ] && . "$T/next$n"; [ "$n" -ge 4 ] && kill -TERM $PPID; }\nexit 0\n' >"$tmp/bin/sleep"
chmod +x "$tmp/bin/"*
export T="$tmp" PATH="$tmp/bin:$PATH" IMHERE_ADDRESS_FILE="$tmp/address"
reset() { rm -f "$tmp"/next*; : >"$tmp/calls"; echo "$secret" >"$tmp/address"; printf 200 >"$tmp/bot"; printf OK >"$tmp/hc"; }
run() { bash "$script" "$@" >"$tmp/out" 2>&1; }
pings() { grep -c '^ping' "$tmp/calls" || true; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; cat "$tmp/out" "$tmp/calls"; exit 1; fi; }

reset
check "a bot that is well: said once" 'run once && [ "$(pings)" = 1 ]'
check "to the right address, with nothing in the message" 'grep -q -- "-X POST --data  --config - | url = \"$secret\"" "$tmp/calls"'
check "the address is never on the command line or in the log" '! grep "^ping" "$tmp/calls" | cut -d"|" -f1 | grep -q 01234567 && ! grep -q 01234567 "$tmp/out"'
reset; printf 503 >"$tmp/bot"
check "not connected to IBKR: silent" '! run once && [ "$(pings)" = 0 ] && grep -q "connected to IBKR" "$tmp/out"'
reset; printf 000 >"$tmp/bot"
check "no answer from the bot: silent" '! run once && [ "$(pings)" = 0 ] && grep -q "answer" "$tmp/out"'
reset; printf 'OK (not found)' >"$tmp/hc"
check "an address nobody knows is not taken for a yes" '! run once && [ "$(pings)" = 1 ] && grep -q "know this address" "$tmp/out"'
reset; : >"$tmp/hc"
check "no internet: three tries, never more than 5 a minute" '! run once && [ "$(pings)" = 3 ] && [ "$(grep -c "^sleep 20" "$tmp/calls")" = 2 ] && grep -q "reached" "$tmp/out"'
for bad in "" "my address" "https://hc-ping.com/abc" "https://example.com/01234567-89ab-cdef-0123-456789abcdef" "http://hc-ping.com/01234567-89ab-cdef-0123-456789abcdef" "$secret/fail"; do
  reset; echo "$bad" >"$tmp/address"
  check "refused: '${bad:0:24}'" '! run once && [ ! -s "$tmp/calls" ] && grep -q "STOP" "$tmp/out" && ! grep -q 01234567 "$tmp/out"'
done
reset; rm "$tmp/address"
check "no address: it says so and stops" '! run && grep -q "healthchecks_url.txt" "$tmp/out"'
reset; echo 'printf 503 >"$T/bot"' >"$tmp/next1"; echo 'printf 200 >"$T/bot"' >"$tmp/next3"
check "it goes on by itself, and says only what changes" 'run; [ "$(pings)" = 2 ] && [ "$(grep -c "im-here" "$tmp/out")" = 3 ]'
