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

## Corrections

Nothing recorded is ever changed. A correction is a line added to `data/corrections.csv`, and the reports read both.

| Kind | What it does |
|---|---|
| `RESULT` | The right result of a day. It counts only if it names exactly the figure it replaces |
| `UNVERIFIED` | A trade we can't explain. It stays in every total, and the reports name it beside them, with the total without it |

- **Corrected:** the weekly summary, the comparison's running total, and the paper result in it. A past week is written again once, as `weekly/MONDAY-corrected.txt`, beside the old text.
- **The loss limits never get looser through a correction.** For the weekly limit the worse of the two figures counts. The daily stop uses the trades themselves and was right on 24 December.

## Prices from before the order

**Found by an independent review on 29 December 2026.** The live bot sends a small-cap order about 15 seconds into a minute, for example at 09:32:15. The replay let that order fill in the minute that began at 09:32:00,
even at that minute's opening price, which was gone by then. EHGO on 28 December is such a case: the replay "bought" at 4.802, a price from before the order. **The replay's results so far are no proof of a profit or a loss.**

- The old series stays as it is, in the daily comparison and in the virtual trades, so that nothing changes silently.
- A second series stands beside it, once a week and with `/week`: `data/weekly/MONDAY-after-order.txt`. There an order fills only in whole minutes after it was sent, up to the last whole minute before it expires.
- **Corrected on 29 December 2026 after a second review, in the second series only:** a stock that opens below the stop is bought and sold at that opening price at most (before, the stop price was used, which wasn't there: a loss looked
  like a profit); the sale before the close goes by the clock and no longer by the last minute in the file; a minute with volume 0 can't fill anything; orders whose saved prices begin too late or end too early are listed as
  "incomplete prices" and are in neither line. IBKR sends every minute, also those without a trade, so a minute that isn't there at all is missing data and makes the prices incomplete too, never a missed order. 5 minutes or more without a trade are counted: perhaps a halt, perhaps missing prices.
- Minute prices don't say when within a minute a price was there. Where a left-out piece of a minute touched the limit, the order may have been filled, and nobody can tell. The report counts these cases.
- The opening-range backtest has the same weakness on a smaller scale (its orders go out 10 seconds after the bar). It has shown no reliable edge anyway and isn't running.
- **The three registered tests** (exits, random entries, past years) use the corrected rule too, amended on 29 December 2026 before their first result: [amendment 1](STUDY-AMENDMENT-1.md).
