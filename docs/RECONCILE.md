# Paper vs backtest, every day

At 16:20 New York time (2:50 am IST), after the day summary, the bot replays the
day with the backtest's rules on that day's real bars and compares the result with what the paper account did.
If they agree for a few weeks, the backtest numbers can be trusted. If they don't, we find out why before any
real money is involved.

It only reads market data and the trade journal. It never places, changes or cancels an order.

## What you get

A Telegram message like this:

```
Paper vs backtest 2026-12-22 (smallcap)
Backtest: BUY 170 GAPR limit 6.64 at 09:32, filled 6.62 -> target 7.32 at 09:33, +112.40
Paper:    BUY 170 GAPR limit 6.64 at 09:32, filled 6.66 -> target 7.32 at 09:35
Result: OK, same trade | P&L paper +104.10 vs backtest +112.40 (gap -8.30)
- entry 6.66 vs backtest 6.62 (paid 0.04 a share)
So far (5 days): 4 agree, 1 differ | paper +180.50 vs backtest +210.00 (gap -29.50)
```

And one row per day in `data/reconcile/reconcile.csv`. Copy it out with:

```bash
docker compose cp ibkr-trader:/app/data/reconcile ./reconcile-log
```

Send `/compare` in Telegram to run it any time (during the day it compares the morning so far). Running it again
on the same day replaces that day's row.

## The verdicts

| Verdict | Meaning | Usually because |
|---|---|---|
| same trade | same stock, both filled (or both unfilled) | the bot and the backtest agree |
| no trade, as expected | neither traded | quiet day |
| backtest traded, paper didn't | | the bot was paused, disconnected, or a risk check (cash, weekly limit) said no |
| paper traded, backtest didn't | | live data differed from the bars downloaded after the close |
| different trade | different stocks | another symbol signalled first in one of them |
| only one of them filled | same signal | the limit was touched for a moment; real fills are stricter than the backtest's rule |

For "same trade" days, the gap in P&L is the cost of reality: slippage, real commissions and exits at slightly
different prices. A small, steady gap is normal; a growing one means the backtest is too kind.

## How each strategy is replayed

- **Opening range**: the same code as `BACKTEST=true`, on today's 5-minute bars for the `live: true` symbols,
  with the levels the bot loaded that morning.
- **Small cap**: the stocks the scanner actually showed the bot, read from `data/smallcap/DATE.csv`. Each stock is
  replayed only from the minute the bot first checked it, as live. The scanner itself can't be replayed
  (IBKR keeps no history of scanner results), so the comparison tests the rules, fills and exits, not the scan.
  Fills and exits use the backtester's cautious rules on 1-minute bars; entries expire after 5 minutes.

## What the paper side uses

The trade journal (`data/journal.jsonl`): orders sent, fills, exits, flattening, risk refusals. The P&L is IBKR's
realised figure for the day (after commissions) from the 16:10 summary; if that is missing, the bot's own estimate.
Every order of the day is compared, in order. Small caps replay the whole morning the way the live bot trades:
one position at a time, one order per stock, the same daily trade, order and loss limits. Same stocks with the same
fill outcomes is a match; the CSV joins several symbols with `|`.

## Known limits

- Sizing uses the cash in the account at 16:20, which can differ slightly from the morning.
- The backtest ignores the weekly loss limit on the day itself; if the bot was paused, expect "backtest traded,
  paper didn't".
- Bars downloaded after the close can differ a little from what the bot saw live (late prints, corrections).

IBKR reports the day's result in the account's own currency; the bot converts it to USD at the day's rate.
