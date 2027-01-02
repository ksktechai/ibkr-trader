#!/usr/bin/env bash
# Tests scripts/weekly-page.sh with a stand-in for docker and files of its own. Touches no container.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/bin" "$tmp/repo/scripts" "$tmp/d/ibkr-trader/weekly" "$tmp/d/tiger-trader/tiger-trader" "$tmp/d/tiger-collector/snapshots" "$tmp/d/fill-check" "$tmp/d/crypto-forward"
cp scripts/weekly-page.sh "$tmp/repo/scripts/"
# Only "exec SERVICE sh -c" and "logs" are known; anything else would be a mistake and fails the test.
cat >"$tmp/bin/docker" <<'S'
#!/usr/bin/env bash
while [ $# -gt 0 ]; do case "$1" in
  logs) echo "2026-12-29T00:00:01 [settings] rules: monthly v092aed90 (x)"; exit 0;;
  exec) shift; [ "$1" = -T ] && shift; s="$1"; shift; [ -d "$DATA/$s" ] || exit 1; [ "$1 $2" = "sh -c" ] || { echo "$*" >>"$DATA/forbidden"; exit 1; }
    d="$DATA/$s"; exec sh -c "$(printf '%s' "$3" | sed "s#/app/data#$d#g; s#/own#$d#g; s#/data/journal#$d/journal#g")";;
  up|down|restart|stop|start|rm|build|run|cp) echo "$1" >>"$DATA/forbidden"; exit 1;;
  *) shift;; esac; done
S
chmod +x "$tmp/bin/docker"; export PATH="$tmp/bin:$PATH" DATA="$tmp/d"
i="$tmp/d/ibkr-trader"; g="$tmp/d/tiger-trader/tiger-trader"
echo "old" >"$i/weekly/2026-12-21.txt"
printf '%s\n' "Week 2026-12-28 to 2027-01-01 (smallcap)" "P&L: +42.99 USD from IBKR after fees (bot's estimate +43.00)" "SPY forward record (spy-chart-exit-v1): 4 day(s), 3 trade(s), avg +0.009R (-0.006R at 3 cents a share), total -0.0R." >"$i/weekly/2026-12-28.txt"
printf '%s\n' "Paper trades: 2 closed, 1 with a stop" "  as written down: total -16.94, a trade" "  2 cents worse: total -26.16, a" "  5 cents worse: total -39.99, a" "Virtual trades (x): 3 closed" "  as written down: total +10.70, a trade" "  Not verified: 1 paper trade, +43.00. The paper lines contain it; without: -59.94 as written down." >"$i/weekly/2026-12-28-worse-fills.txt"
printf '%s\n' "Small caps at the real size (report only; 2000 USD on 2026-12-31, 30 risk a trade, settled cash only):" "Account now: 8008.78 USD, +8.78 after trading costs. 2 closed" "  Stops 2 cents lower: +6.62 | 5 cents lower: +3.38" "  Without the trades not verified: -24.99" "  Largest fall: 24.99 with closed trades; with the worst price while holding: 24.99" \
  "  Stop-rule levels, information only: back to paper at -90 from the start or -120 from the best point, the end at -180: not reached" "  Known before the method was fixed: 2 (+8.78). After it: 0 (0.00)" "  Price data, not a trading cost and not in the figures above: 10.00 for the months begun (your own entry, not an invoice). After it: -1.22" >"$i/weekly/2026-12-28-real-size.txt"
printf '%s\n' '{"time":"a","type":"EXITED","symbol":"RGP","quantity":461,"price":2.71,"pnl":-59.94,"detail":"x"}' '{"time":"b","type":"EXITED","symbol":"EHGO","quantity":75,"price":5.45,"pnl":43.00,"detail":"x"}' >"$i/journal.jsonl"
printf '%s\n' "closed_on,underlying,expiry,short_strike,long_strike,qty,long_open,short_open,short_close,long_close,credit,fees,pnl,reason,rules,settlement_id" "2026-12-24,SPY,2027-01-29,715.0,710.0,1,7.65,9.00,4.66,4.04,1.35,12.09,60.91,take profit,opened-before-2026-12-23,a" "2027-01-05,IWM,2027-02-05,200,197,1,1,2,3,3,0.7,12,-150.00,stop,v092aed90 (x),b" >"$g/trades.csv"
printf '%s\n' "status=OPEN" "expiry=2027-01-29" "short_strike=657.0" "long_strike=652.0" "short_open=13.63" "long_open=12.16" >"$g/state-QQQ.properties"
printf '%s\n' "10:30,SPY,2026-12-29T10:30:05,saved" "11:00,SPY,2026-12-29T13:00:01,missed" >"$tmp/d/tiger-collector/snapshots/2026-12-29.csv"
printf '%s\n' "NOT DONE: the trading halts of 2026-12-28: Nasdaq answers 503" "  all finished trades            2, -16.94" "  of these: consistent           1, -59.94" "  halt overlap / unverified      1, +43.00" "  unverified                     0, 0.00" "  not checked                    0, 0.00" >"$tmp/d/fill-check/report.txt"
printf '%s\n' '{"id":"1","type":"START"}' '{"id":"2","type":"DAY","data":{"book":"KRAKEN.QUOTE.C2-15","day":"2026-12-30","equity":"990.50","cash":"1"}}' '{"id":"3","type":"DAY","data":{"book":"KRAKEN.QUOTE.C2-15","day":"2026-12-31","equity":"1004.25","cash":"1"}}' '{"id":"4","type":"DAY","data":{"book":"KRAKEN.PAST.C2-15","day":"2026-12-31","equity":"1100","cash":"1"}}' '{"id":"5","type":"FILL","data":{"book":"KRAKEN.QUOTE.C2-15"}}' >"$tmp/d/crypto-forward/journal.jsonl"
P="$tmp/repo/reports/weekly/2026-12-28.md"
run() { bash "$tmp/repo/scripts/weekly-page.sh" >"$tmp/out" 2>&1 || true; }
has() { if grep -qF -- "$2" "$P"; then echo "ok   $1"; else echo "FAIL $1: $2"; cat "$P"; exit 1; fi; }
run
has "profit after trading costs" "| After trading costs | -16.94 | +8.78 | -89.09 | +4.25 |"
has "the size of the account is the report's own" "| Small caps at USD 2000, simulated |"
has "after price data" "**-1.22**"
has "without trades that can't be relied on" "| -59.94 | -24.99 |"
has "worse prices" "| -26.16 / -39.99 | +6.62 / +3.38 | -113.09 |"
has "the largest falls" "| 59.94 | 24.99 | 150.00 | 9.50 (every day) |"
has "the open spread" "QQQ 657/652 for 2027-01-29, at most about 353 USD"
has "execution quality" "| In a trading halt | 1 (+43.00) |"
has "only spreads under the current rules count" "| Monthly options, current rules | 1 | 30 spreads"
has "the other gates" "| Small caps | 2 | 100 finished"
has "SPY" "| SPY record (no orders) | 3 | 125 |"
has "a missed snapshot" "11:00,2026-12-29T13:00:01"
has "what failed is named for the owner" "- Fill check: the trading halts of 2026-12-28: Nasdaq answers 503"
touch "$i/PAUSED" "$g/HALT"; sed -i.bak 's/: not reached/: REACHED on 2027-02-01/' "$i/weekly/2026-12-28-real-size.txt"; echo '{"id":"9","type":"ALERT"}' >>"$tmp/d/crypto-forward/journal.jsonl"; run
has "paused" "The IBKR bot is paused"
has "halted" "The Tiger trader has halted itself"
has "a stop-rule level" "A stop-rule level of the real-size account was reached"
has "a C2 alert" "C2 has 1 alert(s)"
rm "$i/PAUSED" "$g/HALT"; mv "$i/weekly/2026-12-28-real-size.txt.bak" "$i/weekly/2026-12-28-real-size.txt"; sed -i.bak '/ALERT/d' "$tmp/d/crypto-forward/journal.jsonl"; sed -i.bak '/NOT DONE/d' "$tmp/d/fill-check/report.txt"; run
if sed -n '/^## Needed/,/^## Profit/p' "$P" | grep -qx "Nothing."; then echo "ok   nothing needed"; else echo "FAIL nothing needed"; cat "$P"; exit 1; fi
rm -r "$tmp/d/fill-check" "$tmp/d/crypto-forward" "$tmp/d/tiger-trader"; run
has "a program that can't be read is no zero" "| After trading costs | -16.94 | +8.78 | - | not available |"
has "and the owner is told" "The Tiger trader can't be read"
rm "$i"/weekly/2026*; rm "$P"; run
if [ ! -e "$P" ] && grep -q "No weekly summary" "$tmp/out"; then echo "ok   without a summary there is no page"; else echo "FAIL no summary"; exit 1; fi
[ ! -e "$tmp/d/forbidden" ] || { echo "FAIL a command that changes something: $(cat "$tmp/d/forbidden")"; exit 1; }
echo "all passed"
