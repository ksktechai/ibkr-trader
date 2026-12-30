#!/usr/bin/env bash
# Builds the watcher's image and tries it on invented records, in storages of its own that are taken away at the end. No message is sent, no bot is touched.
#   watcher/check-image.sh          the image with invented records
#   watcher/check-image.sh real     also ONE look at the real bots' records, read-only: can it read them all, and does the health page answer?
set -uo pipefail
cd "$(dirname "$0")/.."
p="watcher-check-$$"; bad=0
export WATCHER_BOTS="$p" WATCHER_C2="$p"
c() { docker compose -p "$p" -f watcher/docker-compose.yml "$@"; }
one() { c run --rm --no-deps -T "$@" 2>/dev/null; }
say() { if [ "$1" = 0 ]; then echo "OK    $2"; else echo "WRONG $2"; bad=1; fi; }
stores=("${p}_trader-data" "${p}_tiger-data" "${p}_tiger-trader-data" "${p}_crypto-forward-data")
clean() { c down -v >/dev/null 2>&1; docker volume rm "${stores[@]}" >/dev/null 2>&1; }
trap clean EXIT
for s in "${stores[@]}"; do docker volume create "$s" >/dev/null || exit 1; done
c build -q >/dev/null; r=$?; say $r "the image builds, with all tests"; [ $r = 0 ] || exit 1
image=taihoro-watcher
fill() { docker run --rm -i --network none --user 0 --entrypoint sh -v "$1:/s" "$image" -c "$2"; }
now="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
fill "${stores[0]}" "echo '{\"time\":\"$now\",\"type\":\"RESUMED\",\"detail\":\"x\"}' >/s/journal.jsonl; chown -R 10001 /s"
fill "${stores[1]}" "mkdir -p /s/snapshots; echo 'daily,15:30,SPY' >/s/snapshots/plan.csv; chown -R 1001 /s"
fill "${stores[2]}" "mkdir -p /s/tiger-trader; printf 'round_started=$now\nround_finished=$now\ncheck_ok=$now\nopen=0\nhalted=no\n' >/s/tiger-trader/heartbeat.txt; echo x >/s/tiger-trader/HALT; chown -R 1001 /s"
fill "${stores[3]}" "echo $now >/s/alive; : >/s/journal.jsonl; chown -R 1001 /s"
[ "$(one --entrypoint id watcher -u)" = 10003 ]; say $? "it doesn't run as root"
look="$(one watcher check)"
[ "$(grep -c '^OK read-' <<<"$look")" = 5 ]; say $? "it can read all four storages"
grep -q '^BAD tiger-halt' <<<"$look"; say $? "it sees an invented fault"
if one --entrypoint sh watcher -c 'for d in /source/*; do echo x >"$d/try" && exit 0; done; exit 1' >/dev/null; then say 1 "it can't write to any bot's storage"; else say 0 "it can't write to any bot's storage"; fi
if one --entrypoint sh watcher -c 'echo x >/app/try' >/dev/null; then say 1 "nor to its own program"; else say 0 "nor to its own program"; fi
[ -z "$(one --entrypoint sh watcher -c 'ls /run/keys /var/run/docker.sock 2>/dev/null')" ]; say $? "it has no key and no access to Docker"
c up -d >/dev/null 2>&1; sleep "${CHECK_SECONDS:-70}"
c logs --no-log-prefix 2>/dev/null | grep -q 'WOULD SEND: URGENT, Tiger trader: the trader has HALTED itself'; say $? "running, it writes down what it would send"
[ "$(docker inspect -f '{{.State.Running}} {{.RestartCount}}' "$(c ps -q watcher)")" = "true 0" ]; say $? "it runs without a restart"
c exec -T watcher java -Xmx32m -cp /app/watcher.jar nz.co.ksktech.watcher.Main healthy; say $? "its health check says well"
c restart >/dev/null 2>&1; sleep 5
[ "$(c exec -T watcher sh -c 'cat /own/log/20*.txt' | grep -c 'URGENT, Tiger trader: the trader has HALTED')" = 1 ]; say $? "a restart says nothing twice"
if [ "${1:-}" = real ]; then
  echo; echo "One look at the real records:"
  real="$(env -u WATCHER_BOTS -u WATCHER_C2 docker compose -p "$p-real" -f watcher/docker-compose.yml run --rm --no-deps -T watcher check 2>&1)"; echo "$real"
  docker compose -p "$p-real" -f watcher/docker-compose.yml down >/dev/null 2>&1; docker volume rm "${p}-real_watcher-data" >/dev/null 2>&1
  [ "$(grep -c '^OK read-' <<<"$real")" = 5 ]; say $? "it can read all real storages"
fi
[ $bad = 0 ] && echo "IMAGE OK. No message was sent." || echo "IMAGE: something is wrong, see above. No message was sent."
exit $bad
