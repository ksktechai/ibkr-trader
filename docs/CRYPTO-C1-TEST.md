# Test: following the trend in bitcoin and ether (C1)

**Registered 28 December 2026, before any price was downloaded or looked at.** The order of the commits on branch `research/crypto-c1` shows it. The rules, periods
and pass marks below are never changed after a result.

Research on past prices only. No order code, no account, no connection to the bots.

## The idea

Moves that last make up for many small false starts. If that is true, a simple rule that holds a coin only while it is above its own average should do better than
holding the same average amount all the time.

## The rule

| Point | Fixed choice |
|---|---|
| Coins | BTC/USD and ETH/USD, bought and sold outright. No borrowing |
| Prices | Kraken's own candles, days and hours in UTC. A day's close is the last trade of that UTC day |
| Decision | At 00:00 UTC each day, per coin, from completed days only |
| Hold | The last close is **above** the average of the closes of the last 100 calendar days. Equal counts as not above |
| Otherwise | That coin is sold, the money waits as cash and earns nothing |
| Order filled | At the opening price of the first hourly candle from 01:00 to 23:00 UTC that day that has trades. None: nothing happens, and the next day decides again. Counted |
| Missing prices | Last day's close missing: no decision. More than 2 of the 100 closes missing: no new purchase. The average uses the closes there are |
| Start and end | First decision 1 January 2018, 00:00 UTC. Everything is sold at the close of 30 September 2026, with costs |

## The money

**The share in coins is an initial size, not a cap that is enforced all the time.** On a purchase, each coin gets half of the share, taken from the value of the whole
account at that moment (last closes), costs included, and never more than the cash there. While a coin is held nothing is added or trimmed. So after a rise the real share
can be **larger** than the name says. The largest and the average real share are reported.

| Point | Fixed choice |
|---|---|
| Account | A simulated USD 1,000, one continuous run. Gains and losses stay in it |
| Shares | **15% is the one judged.** 25%, 50% and 100% are always reported, apart |
| Same day | Sales come before purchases |
| Smallest order | USD 10, Tiger's stated minimum. Coins are rounded down to 6 decimals (assumption) |

## Costs

**Main case:** Tiger's published 0.10% of each order, plus an assumed 0.05% per side for half of the gap between buying and selling price.

Kraken's prices with Tiger's costs are a mix that nobody could have traded. Every such result is labelled **synthetic execution**.

| Sensitivity, 15% share and the others | Fee per side | Gap per side |
|---|---:|---:|
| Doubled (used by the pass marks) | 0.20% | 0.10% |
| Narrow gap | 0.10% | 0.02% |
| Wider gaps | 0.10% | 0.10%, 0.25%, 0.50% |
| Least USD 1 or USD 2 per order, in case Tiger has a minimum | 0.10% | 0.05% |
| Kraken, waiting orders | 0.40% | 0.05% |
| Kraken, immediate orders | 0.80% | 0.05% |

If Tiger's real gap turns out to be known later, the nearest line is read. The main case doesn't move.

## What it is compared with

- **Main comparison, the matched holding:** for each coin, C1's average real share over the whole run, held steadily every day, at no cost. It is known only afterwards, so nobody
  could have traded it. It measures timing alone, and leaving out its costs makes the comparison harder for C1.
- Cash.
- Buying on the first day and holding, with the main costs: bitcoin alone, ether alone, and half and half, at each of the four shares.

## Periods

2018 to 2022 (development), 2023 to 2024 (validation), 2025 to September 2026 (check). Nothing is tuned in any of them. The last one is **not** untouched evidence: we know
roughly what happened.

## Pass marks

**Screen, at the 15% share. All five must hold:**

1. The account ends above USD 1,000, with the main and with the doubled costs.
2. It ends ahead of the matched holding, with the main and with the doubled costs.
3. The worst fall, on daily closes, is at most 15%.
4. It is ahead of the matched holding in 2018 to 2022, **and** in 2023 to September 2026.
5. It is ahead of the matched holding in at least 5 of the 9 calendar years.

**Shown:** the cautious end of the yearly advantage over the matched holding is above zero. Whole blocks of 60 days are drawn 10,000 times with seed 20261228.
Three ideas (C1, C2, C3) are planned, so the cautious end is the lowest **0.83%**, not 2.5%. The 2.5% figure is shown for information.

| Outcome | Meaning |
|---|---|
| Fails the screen | C1 is closed. That says nothing about C2 and C3, and doesn't close the crypto research |
| Passes the screen, not shown | "Interesting, not proven". The owner decides about a forward record without orders |
| Passes both | Reason for a forward record without orders. Still no reason for real money |

## Second question: do weekends add anything?

The same rule, but it may only change after the closes of Monday to Friday (UTC). Coins are held over the weekend in both. The difference between the two runs at the 15% share is
what weekend decisions add. If its cautious end (2.5%) isn't above zero, the claim that round-the-clock decisions help is dropped. This never rescues C1.

## Checks on the result

- Orders one day late.
- Without C1's best calendar week, and without its best year.
- Three days without any decision, from the start of C1's worst week.
- The same rule on Binance's BTC/USDT and ETH/USDT candles. That is a different market and a dollar-like coin instead of dollars. For information.

None of these can turn a fail into a pass.

## Order of work

1. **Price check.** The run stops if either coin has more than 10 missing days from 23 September 2017 to 30 September 2026, or if the daily close and the last hourly close differ by
   more than 0.1% on more than 5 days. Jumps of more than 40% in a day are listed, not removed.
2. **Step 0.** Count the round trips a year and work out the expected cost. No price, profit or loss is shown. Above 3% of the account a year is a warning.
3. **C1, once**, with everything on this page. Failures are kept and reported in the same way.

A mistake in the program may be repaired. Then both results are kept, and the page says what was wrong.

## C2 and C3, fixed now, not run

They use the same prices, money, costs, comparisons, periods, pass marks and the 0.83% level. Each is run only after the owner's yes to it.

| | C2, breakout | C3, return to the average |
|---|---|---|
| Idea | A new high draws in more buyers | Sharp falls go too far |
| Buy | The close is above the highest close of the 20 days before it | The close is more than 2 standard deviations below the average of the last 20 closes (that day included) |
| Sell | The close is below the lowest close of the 10 days before it | The close is at or above that 20-day average, or 20 days have passed since the decision to buy |
| After a sale | May buy again at once | After the 20-day limit: only once a close has been at or above the average |
| Missing prices | Any of the days missing: no new purchase | The same |
| Main doubt | Close to C1, so it adds little evidence of its own | Buys into crashes |

If a fourth idea is ever added, the level gets stricter for the new one, never looser for these three.

## Notes added on 29 December 2026, before C2 and C3 saw a price

No rule, size or pass mark was changed.

- **C3, a missing detail:** "standard deviations" means those of all 20 closes, divided by 20, as is usual for Bollinger bands. The page hadn't said which kind.
- **C3 after a 20-day sale:** closes from the day of that sale on can lift the wait.
- **Bookkeeping:** on the last day the daily files listed the sold coins and the money for them. An outside review found it. The end values were right; the files now balance.
- **More description, no new pass marks:** months, 12-month stretches, trades, later hours for the order (02:00, 06:00, 12:00 UTC) and three-day outages on the days of real orders. They can't change a verdict.
- C1's result was known when C2 and C3 were programmed. Their settings are those of 28 December.
