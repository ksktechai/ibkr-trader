#!/usr/bin/env bash
# How the C2 forward simulator is doing. It only reads, and copies the journal to reports/crypto-forward/. Usage: crypto-forward/status.sh [look]
# "look" also asks each public price question once from inside the container.
set -uo pipefail
cd "$(dirname "$0")/.."
c() { docker compose -f crypto-forward/docker-compose.yml "$@"; }
main() { c exec -T crypto-forward java -Xmx96m -cp '/app/crypto-forward.jar:/app/lib/*' nz.co.ksktech.cryptoforward.Main "$@"; }
out=reports/crypto-forward; mkdir -p "$out"
{
  echo "C2 forward simulator, $(date -u +'%Y-%m-%d %H:%M') UTC. Simulation only, no order can be sent."
  id="$(c ps -aq crypto-forward 2>/dev/null)"
  if [ -z "$id" ]; then echo "NOT RUNNING: there is no container."; exit 1; fi
  docker inspect -f 'Container: {{.State.Status}}, health {{if .State.Health}}{{.State.Health.Status}}{{else}}-{{end}}, started {{.State.StartedAt}}, restarts {{.RestartCount}}, exit code {{.State.ExitCode}}' "$id"
  docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}Storage: {{.Type}} {{.Name}}{{end}}{{end}}' "$id"
  echo "Code in this folder: $(git rev-parse --short HEAD), $(sed -n 's/.*VERSION = "\(.*\)".*/\1/p' crypto-forward/src/main/java/nz/co/ksktech/cryptoforward/Settings.java)"
  if ! c cp crypto-forward:/data/journal.jsonl "$out/journal.jsonl" >/dev/null 2>&1; then echo "NO JOURNAL in the storage."; exit 1; fi
  j="$out/journal.jsonl"
  n() { grep -c "\"type\":\"$1\"" "$j"; }
  text() { sed -n "s/.*\"$1\":\"\([^\"]*\)\".*/\1/p"; }
  echo "Journal: version $(head -1 "$j" | text version), first decision for $(head -1 "$j" | text day) 00:00 UTC, $(wc -l <"$j" | tr -d ' ') lines"
  for v in KRAKEN BINANCE; do echo "$v: $(grep '"type":"DECIDED"' "$j" | grep -c "\"venue\":\"$v\"") days decided, last $(grep '"type":"DECIDED"' "$j" | grep "\"venue\":\"$v\"" | tail -1 | text day | grep . || echo none yet)"; done
  echo "Accounts with a finished day: $(grep '"type":"DAY"' "$j" | text book | sort -u | wc -l | tr -d ' ') of 32. Fills $(n FILL), missed orders $(n MISS), rejected small offers $(n SKIP), missing closes $(grep '"type":"CLOSE"' "$j" | grep -c '"missing":true')"
  echo "Alerts: $(n ALERT)"; grep '"type":"ALERT"' "$j" | tail -5 | text text | sed 's/^/  /'
  if [ "$(docker inspect -f '{{.State.Running}}' "$id")" = true ]; then
    echo "Check of the journal: $(main audit /data/journal.jsonl 2>/dev/null)"
    [ "${1:-}" != look ] || main look /tmp/look 2>/dev/null
  else echo "NOT RUNNING. To go on: docker compose -f crypto-forward/docker-compose.yml start"; exit 1; fi
} | tee "$out/status.txt"
exit "${PIPESTATUS[0]}"
