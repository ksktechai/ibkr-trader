#!/usr/bin/env bash
# Tests of watchdog.sh against a stand-in gateway (needs bash, python3; Linux). Run: scripts/gateway/watchdog-test.sh
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
T="$(mktemp -d)"
bad=0
MON=1798466400                  # Monday 28 Dec 2026 09:00 New York
PORT=41999
trap 'kill -9 $GW $MAINP 2>/dev/null; rm -rf "$T"' EXIT
GW="" MAINP=""

gateway() {  # answers like IB Gateway, or accepts and stays silent ("hung")
  python3 -c '
import socket,sys
s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(("127.0.0.1",int(sys.argv[1]))); s.listen(20)
keep=[]
while True:
    c,_=s.accept(); keep.append(c)
    if sys.argv[2]=="ok":
        c.recv(64); c.sendall(b"\0\0\0\x1b176\x0020261228 09:00:00 EST\0")
' "$PORT" "$1" & GW=$!
  sleep 0.5
}
stop_gateway() { kill "$GW" 2>/dev/null; wait "$GW" 2>/dev/null; GW=""; }
main() { sleep 1000 & MAINP=$!; sleep 0.1; }   # the pause: a helper stopped before it has started runs our EXIT trap
fresh() { rm -rf "$T/w"; kill "$MAINP" 2>/dev/null; wait "$MAINP" 2>/dev/null; mkdir -p "$T/w"; : >"$T/w/answered"; main; }
run() { WATCHDOG_PID=$MAINP WATCHDOG_DIR="$T/w" WATCHDOG_PORT=$PORT WATCHDOG_GRACE="${GRACE:-0}" WATCHDOG_NOW="$1" \
  TRADING_MODE="${MODE:-paper}" bash "$HERE/watchdog.sh" >"$T/out" 2>&1; }
alive() { sleep 0.1; kill -0 "$MAINP" 2>/dev/null; }
ok() { if eval "$2"; then echo "ok    $1"; else echo "FAIL  $1 ($(tail -1 "$T/out"))"; bad=1; fi; }
minutes() { local k; for k in $(seq 0 $(($2 - 1))); do run $(($1 + k * 60)); done; }

main
gateway ok
run $MON; rc=$?
ok "healthy when the gateway answers" "[ $rc -eq 0 ]"
stop_gateway

fresh; rm "$T/w/answered"; minutes $MON 12
ok "never answered before: no restart" "alive"

fresh; minutes $MON 4
ok "4 failures: nothing happens" "alive"
run $((MON + 240))
ok "5th failure in a row: restart" "! alive"
ok "restart is written down" "[ \$(wc -l <$T/w/restarts) -eq 1 ]"

fresh; minutes $MON 4; gateway ok; run $((MON + 240)); stop_gateway; minutes $((MON + 300)) 4
ok "one good answer starts the count again" "alive"

fresh; gateway hung
WATCHDOG_ANYTIME=x; run $MON; rc=$?
ok "a hung gateway (connects, says nothing) counts as a failure" "[ $rc -eq 1 ] && grep -q '1 in a row' $T/out"
stop_gateway

fresh; GRACE=300 minutes $MON 8
ok "left alone while starting" "alive"

fresh; minutes $((MON - 2 * 86400)) 12
ok "weekend: no restart" "alive"
fresh; minutes $((MON + 15 * 3600)) 12
ok "midnight New York (nightly reset): no restart" "alive"
fresh; minutes $((MON + 8 * 3600)) 12
ok "17:00: no restart" "alive"
fresh; minutes $((MON - 2 * 3600 - 600)) 10; alive && was=yes || was=no; minutes $((MON - 2 * 3600)) 1
ok "silent all night: restarts at 07:00, not before" "[ $was = yes ] && ! alive"
fresh; minutes 1814184000 5     # Monday 28 Jun 2027 08:00 New York summer time
ok "summer time is New York time too" "! alive"

fresh; MODE=live minutes $MON 12
ok "a live login is never restarted" "alive"

fresh
for k in 0 1 2; do kill "$MAINP" 2>/dev/null; wait "$MAINP" 2>/dev/null; main; minutes $((MON + k * 3600)) 5; alive && echo "FAIL  restart $k"; done
kill "$MAINP" 2>/dev/null; wait "$MAINP" 2>/dev/null; main; minutes $((MON + 4 * 3600)) 12
ok "never a 4th restart on one day" "alive && [ \$(wc -l <$T/w/restarts) -eq 3 ]"
minutes $((MON + 86400)) 5
ok "the next day it may again" "! alive"

fresh; minutes $MON 5; kill "$MAINP" 2>/dev/null; wait "$MAINP" 2>/dev/null; main; minutes $((MON + 300)) 10
ok "20 minutes between restarts" "alive"

fresh; kill -9 "$MAINP"; bash -c 'trap "" TERM; while :; do sleep 0.2; done' & MAINP=$!; sleep 0.3
minutes $MON 5; alive && was=yes || was=no; run $((MON + 300))
ok "a main process that ignores the stop is ended a minute later" "[ $was = yes ] && ! alive"

kill -9 "$MAINP" 2>/dev/null
exit $bad
