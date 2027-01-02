#!/usr/bin/env bash
# The weekly management report: one page from what the bots have already written down (docs/WEEKLY-PAGE.md). It only reads. It starts, stops, changes and sends nothing.
#   scripts/weekly-page.sh        after the Friday summary, or after /week in Telegram
# Result: reports/weekly/MONDAY.md. A figure that isn't there is called "not available", never 0.
set -uo pipefail
cd "$(dirname "$0")/.."
t="$(mktemp -d)"; trap 'rm -rf "$t"' EXIT
bot() { docker compose exec -T ibkr-trader sh -c "$1" 2>/dev/null; }
tiger() { docker compose --profile tiger-trader exec -T tiger-trader sh -c "$1" 2>/dev/null; }
collector() { docker compose --profile tiger exec -T tiger-collector sh -c "$1" 2>/dev/null; }
fills() { docker compose -f fill-check/docker-compose.yml exec -T fill-check sh -c "$1" 2>/dev/null; }
c2() { docker compose -f crypto-forward/docker-compose.yml exec -T crypto-forward sh -c "$1" 2>/dev/null; }
or() { local v; v="$(cat)"; if [ -n "$v" ]; then printf '%s' "$v"; else printf 'not available'; fi; }
pick() { sed -nE "s/.*$1.*/\\1/p" "$2" | head -n 1 | or; }

W="$(bot 'ls /app/data/weekly | grep -E "^20[0-9-]{8}\.txt$" | sort | tail -n 1')"; W="${W%.txt}"
[ -n "$W" ] || { echo "No weekly summary found. Is the bot running? Send /week in Telegram first." >&2; exit 1; }
bot "cat /app/data/weekly/$W.txt" >"$t/week"
bot "cat /app/data/weekly/$W-worse-fills.txt" >"$t/worse"
bot "cat /app/data/weekly/$W-real-size.txt" >"$t/real"
bot 'grep "\"type\":\"EXITED\"" /app/data/journal.jsonl' >"$t/exits"
bot '[ -e /app/data/PAUSED ] && echo yes || echo no' >"$t/paused"
fills 'cat /own/report.txt' >"$t/fills"
tiger 'cat /app/data/tiger-trader/trades.csv' >"$t/trades"
tiger 'ls /app/data/tiger-trader/HALT 2>/dev/null; echo end' >"$t/halt"
tiger 'for f in /app/data/tiger-trader/state-*.properties; do echo "file=$f"; cat "$f"; done' >"$t/state"
docker compose --profile tiger-trader logs --no-log-prefix tiger-trader 2>/dev/null | sed -nE 's/.*rules: monthly (v[0-9a-f]+).*/\1/p' | tail -n 1 >"$t/rules"
collector 'cat /app/data/snapshots/20*.csv | grep -E ",(missed|failed)" | cut -d, -f1,3 | cut -c1-40 | sort -u | tail -n 6; echo end' >"$t/missed"
c2 'cat /data/journal.jsonl' >"$t/c2"

# Largest fall of finished trades, from the best point, the start included. Input: one result a line.
fall() { awk '{s+=$1; if(s>b)b=s; if(b-s>f)f=b-s; n++} END{if(n)printf "%.2f",f}' | or; }
paper_fall="$(sed -nE 's/.*"pnl":(-?[0-9.]+).*/\1/p' "$t/exits" | fall)"
rules="$(cat "$t/rules")"
awk -F, -v r="$rules" 'NR>1 && NF>=15 {n++; s+=$13; c=(r!="" && index($15,r)==1); if(c){k++; ks+=$13}} END{printf "%d %.2f %.2f %d %.2f\n",n,s,s-12*n,k,ks}' "$t/trades" >"$t/tiger"
[ -s "$t/trades" ] || echo "- - - - -" >"$t/tiger"
read -r tn ts tstress tk tks <"$t/tiger"
tiger_fall="$(awk -F, 'NR>1 && NF>=15 {print $13}' "$t/trades" | fall)"; [ "$tn" = 0 ] && tiger_fall="0.00"
open="$(awk -F= '/^file=/{show(); u=$2; sub(/.*state-/,"",u); sub(/\.properties/,"",u)} {v[$1]=$2} END{show()} function show(){if(v["status"]!=""&&v["status"]!="SETTLING"){printf "%s%s %s/%s for %s, at most about %.0f USD at risk before fees",(k++?"; ":""),u,v["short_strike"]+0,v["long_strike"]+0,v["expiry"],(v["short_strike"]-v["long_strike"]-(v["short_open"]-v["long_open"]))*100}; delete v}' "$t/state")"
b='"book":"KRAKEN\.QUOTE\.C2-15"'
grep '"type":"DAY"' "$t/c2" | grep -E "$b" | sed -nE 's/.*"equity":"?(-?[0-9.]+).*/\1/p' >"$t/equity"
c2_now="$(tail -n 1 "$t/equity" | awk '{printf "%+.2f",$1-1000}' | or)"
c2_fall="$( (echo 1000; cat "$t/equity") | awk '{if($1>b)b=$1; if(b-$1>f)f=b-$1; n++} END{if(n>1)printf "%.2f",f}' | or)"
c2_fills="$(grep '"type":"FILL"' "$t/c2" | grep -cE "$b")"

paper="$(pick 'as written down: total ([-+0-9.]+),' "$t/worse")"
closed="$(pick 'Paper trades: ([0-9]+) closed' "$t/worse")"
real="$(pick 'Account now: [0-9.]+ USD, ([-+0-9.]+) after' "$t/real")"
spy="$(pick 'SPY forward record[^:]*: [0-9]+ day\(s\), ([0-9]+) trade' "$t/week")"
label() { sed -nE "s/^ +$1 +([0-9]+), ([-+0-9.]+)\$/\\1 (\\2)/p" "$t/fills" | head -n 1 | or; }

: >"$t/todo"
todo() { echo "- $1" >>"$t/todo"; }
[ "$(cat "$t/paused")" = no ] || todo "**The IBKR bot is paused, or its state can't be read.** Look at its last message; \`/resume\` only when you know why."
if grep -q HALT "$t/halt"; then todo "**The Tiger trader has halted itself.** Its own message says why."; fi
grep -q '^end' "$t/halt" || todo "The Tiger trader can't be read. Is it running?"
grep -q '^end' "$t/missed" || todo "The collector can't be read. Is it running?"
[ -s "$t/c2" ] || todo "The C2 simulator can't be read. After the Mac was off: \`docker compose -f crypto-forward/docker-compose.yml start\`"
[ -s "$t/fills" ] || todo "The fill check has left no report. Is it running?"
grep '^NOT DONE' "$t/fills" | sort -u | while read -r l; do todo "Fill check: ${l#NOT DONE: } (tried again on the next evening)"; done
n="$(grep -c '"type":"ALERT"' "$t/c2")"; [ "$n" = 0 ] || todo "C2 has $n alert(s): \`crypto-forward/status.sh\`"
grep -q 'the end at .*not reached' "$t/real" || { [ -s "$t/real" ] && todo "**A stop-rule level of the real-size account was reached.** No real money is at stake, but it counts for the decision."; }
grep -v '^end' "$t/missed" | grep . | while read -r l; do echo "$l"; done >"$t/missing"
[ -s "$t/missing" ] || echo "none" >"$t/missing"
[ -s "$t/todo" ] || echo "Nothing." >"$t/todo"

mkdir -p reports/weekly; out="reports/weekly/$W.md"
cat >"$out" <<P
# Weekly management report, week of $W

Made $(date -u +'%Y-%m-%d %H:%M') UTC. **All paper or simulated. No real money.** USD, since the start of each test. **Don't add the columns up:** they risk different amounts.

## Needed from you

$(cat "$t/todo")

## Profit after costs

| | Small caps, paper | Small caps at USD $(pick 'report only; ([0-9]+) USD' "$t/real"), simulated | Monthly options, paper | C2 crypto, simulated |
|---|---:|---:|---:|---:|
| After trading costs | $paper | $real | $ts | $c2_now |
| **After price data too** | see next column | **$(pick 'an invoice\). After it: ([-+0-9.]+)' "$t/real")** | data cost not entered | none needed |
| Without trades that can't be relied on | $(pick 'without: ([-+0-9.]+) as' "$t/worse") | $(pick 'not verified: ([-+0-9.]+)' "$t/real") | – | – |
| With worse prices | $(pick '2 cents worse: total ([-+0-9.]+),' "$t/worse") / $(pick '5 cents worse: total ([-+0-9.]+),' "$t/worse") | $(pick '2 cents lower: ([-+0-9.]+)' "$t/real") / $(pick '5 cents lower: ([-+0-9.]+)' "$t/real") | $tstress | in the simulator's own stress accounts |
| Largest fall, finished trades | $paper_fall | $(pick 'Largest fall: ([0-9.]+) with closed' "$t/real") | $tiger_fall | $c2_fall (every day) |

This week, small caps on paper: $(pick 'P&L: ([-+0-9.]+ USD)' "$t/week"). Open options: ${open:-none}.
Worse prices: small-cap stops 2 / 5 cents lower; options USD 12 more a spread. C2 is its main account: Kraken, with real quotes.

## Were the paper fills possible?

| Finished small-cap trades | Number (result) |
|---|---|
| Consistent with the market (no proof) | $(label 'of these: consistent') |
| In a trading halt | $(label 'halt overlap . unverified') |
| Not supported by the market's records | $(label 'unverified') |
| Not checked | $(label 'not checked') |

$(grep -oE 'NO VERDICT MAY REST ON THIS.*' "$t/fills" | head -n 1)

## Progress to the registered gates

| Test | So far | Needed | Can be judged? |
|---|---:|---|---|
| Small caps | $closed | 100 finished trades, profit after costs also with worse prices, and the random-entry test | $([ "$closed" != "not available" ] && [ "$closed" -ge 100 ] && echo "**look now**" || echo "no, too early") |
| Monthly options, current rules | $tk | 30 spreads in 12 weeks or more | $([ "$tk" != "-" ] && [ "$tk" -ge 30 ] && echo "**look now**" || echo "no, too early") |
| SPY record (no orders) | $spy | 125 | $([ "$spy" != "not available" ] && [ "$spy" -ge 125 ] && echo "**look now**" || echo "no, too early") |
| C2 (simulation) | $c2_fills purchases and sales | no gate for real money exists | no, not in the coming years |

## Data

Option snapshots missed or failed (last 6): $(tr '\n' ';' <"$t/missing" | sed 's/;$//; s/;/; /g')

Not in any figure: what Tiger's option prices cost a year, electricity, tax. The price of IBKR's data is your own entry, not an invoice.
**No live trading follows from this page.** Only the registered gates decide, and then only with your separate yes.
P
cat "$out"; echo; echo "Saved: $out" >&2
