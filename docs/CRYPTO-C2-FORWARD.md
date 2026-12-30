# C2 forward simulator: rules fixed before the start

**Written on 29 December 2026, before the program and before any new price.** It follows the owner's engineering brief of the same day. The strategy is C2 as [registered](CRYPTO-C1-TEST.md); its
[past result](CRYPTO-C2-C3-RESULT.md) is "passed the screen, not proven".

**Simulation only.** Public prices, no account, no key, no order. The program has no code that could send one. It shares nothing with the IBKR and Tiger bots. The owner approved the start on 29 December 2026.
It never leads to real orders by itself.

## The rule, unchanged

| Point | Fixed choice |
|---|---|
| Decision | Once a day for 00:00 UTC, per coin, from completed days only |
| Buy, when the coin isn't held | The last close is above all 20 closes before it. The last close itself is in neither window |
| Sell, when it is held | The last close is below all 10 closes before it |
| Tie | Changes nothing |
| Missing prices | Last close missing: no decision. Any of the 20 missing: no purchase. For a sale the closes there are count |
| Size | Half of the share per coin, of the account at the last closes, costs included, never more than the cash. Nothing is trimmed |
| Same day | Sales before purchases |
| An order that isn't filled that day | Is dropped and logged. The next day decides again |

The program uses the tested code of `crypto-research` for the rule and the past costs, not a copy.

## The accounts

Every combination has its own USD 1,000 (Binance: 1,000 USDT, never mixed with dollars), its own cash and its own coins.

| | |
|---|---|
| Shares | **C2-15 is the primary test.** C2-25, C2-50 and C2-100 are comparisons only and are never promoted because of their results |
| Markets | Kraken BTC/USD and ETH/USD (primary). Binance BTC/USDT and ETH/USDT (comparison) |
| Models | Four, below. That makes 32 accounts |

| Model | Price | Costs per side |
|---|---|---|
| Past costs | Opening price of the first hourly candle with trades, 01:00 to 23:00 UTC | 0.10% fee and 0.05% assumed gap, as registered |
| Past costs, doubled | The same | 0.20% and 0.10% |
| Quotes | First valid ask to buy, first valid bid to sell, from 01:00 UTC to the end of the day | The market's fee for immediate orders. No assumed gap |
| Quotes, stress | The same quote, with its distance from the middle price doubled | The doubled fee |

**Fees used for the quote models**

| Market | Fee | Source |
|---|---:|---|
| Kraken | 0.80% | kraken.com/pro/fees, lowest level, read 29 December 2026 |
| Binance | 0.10% | An example on Binance's help page and reviews; its fee page wasn't read. **Second-hand** |

Kraken's price interface stopped reporting fees on 8 September 2026, so a change of the fee must be entered by hand, as a new version of these settings.

**Tiger is left out.** Its support told the owner that programs can't place crypto orders and can't read buying and selling prices. A last trade is never used in place of a missing quote.

## Prices: when are they good enough?

| Point | Fixed choice |
|---|---|
| Completed candle | Its end has passed by the market's own clock, not only by ours. Read from 2 minutes after the end |
| Candle without trades | Kraken sends one with 0 trades. It counts as missing, for days and for hours |
| Yesterday's close isn't there yet | Asked again until 00:55 UTC, then it counts as missing, also when the market doesn't answer at all. It stays missing, even if it appears later |
| Quote sampling | Every 30 seconds while an order waits |
| Timeout | 10 seconds for a request. An answer that took more than 5 seconds isn't used as a quote |
| Clocks | The market's clock and ours at most 10 seconds apart |
| Stored answers | An answer from a cache (header `Age` above 0) isn't used as a quote |
| Kraken's order book | At least one of the levels read changed within the last 60 seconds. Binance gives no such time |
| Rejected | Stale, crossed or equal prices, only one side, trading halted, or fewer coins offered at the best price than the order needs |
| Smallest order and steps | The market's own, read on the day of the order. Below it: no trade. The past models keep the registered USD 10 and 6 decimals |

A quote asked for before 01:00 UTC is never used. A price is never invented, and a later price is never booked as an earlier fill.

**If the program was off:** decisions are caught up, marked late. The past models can still be filled, because their price is defined by the candle. A quote order of a day that is over is **missed**, with the reason. If
the day still runs, the first valid quote from then on counts, and its delay is logged.

**A sale that waits for a quote** holds back a purchase in the same account only if the cash isn't enough without it.

A purchase that needs a sale's money uses a quote asked for **after that sale**. (Added on 29 December 2026 after the external review, see the end.)

## The journal

One line per event, written and forced to disk before anything is reported. Every event has a fixed number made from market, account, coin and day, so it can exist only once. After a restart the accounts are rebuilt from the journal alone.
Two different events with the same number, or other settings than those at the start, stop the program. A torn last line is set aside.

## What it can and can't show

About 15 round trips a year are likely, so **three months bring only 3 or 4.** March 2027 is a review of how it works: missed fills, real price gaps, delays, restarts. It isn't a verdict on the
strategy. The registered proof mark can't be reached in that time, and a good or bad quarter changes nothing. No live trading follows from it.

## Notes added while building it, before any start

- **Off for 29 days or more:** Kraken keeps 720 hourly candles, so an older day can't be read completely. Its past-model orders are then missed too, instead of taking a wrong hour.
- **Sales in the quote models** also need the market's smallest order. Below it the sale is missed and decided again the next day.
- **First look at real answers (29 December 2026, 08:26 IST, nothing started):** Kraken and Binance both answered in the expected form, and all four quotes passed the checks. The best Bitcoin price on Kraken offered only 0.012 coins, about USD 586.
  Some lower levels held 0.001 coins, less than the primary account's order of about USD 75. When such a level is the best one, the quote is skipped and asked again 30 seconds later. The rule stays; the log shows how often it happens.

## Corrected after the external review, before any start

An independent review of 29 December 2026 found two faults in how quotes were used and two in what was reported. All four were first shown by failing tests. The rule, the shares, the costs, the times and the
limits above are unchanged. The version became `c2-forward-2`; no journal was ever started on real prices.

| Fault | Now |
|---|---|
| A purchase could use the money of a sale that came a few seconds after its price | It waits for a quote asked for after the sale, also after a restart. An account with enough cash of its own waits for nothing |
| A good quote was lost when the next request failed | Each quote is used at once, before the next question. One failed request never costs another its answer. Trouble with the journal or the disk stops the program |
| An outage of the candles could go on without the 15-minute alert | Every kind of request has its own count, kept in the journal, so a restart doesn't reset it. It ends with an answer, or when nothing waits for it any more. One alert per outage |
| A table made during the day mixed today's trades with yesterday's balance | Every account's figures stop at its last finished day, and that day is shown. The tables of single events stay complete |

- **The accounts with past costs keep the study's order**, sales before purchases whatever their hours. In theory such a purchase can use the money of a sale at a later hour. In the replay from 2018 to September 2026 that happened in none of 2,112 purchases.
- **Offers that are too small:** the rule stays. Every rejected quote is now logged for every account. The command `small` shows afterwards how many orders were affected, how long they waited, how many were missed, and what waiting cost against taking
  several levels of the first order book at once. Below 0 means that waiting made the simulation look better than an order sent at once.
- **An answer that comes but isn't usable** (crossed, stale) doesn't count as an outage. If it stays so all day, the order is missed, with the reason and an alert.

**A second review, the same day,** found one more fault. The version became `c2-forward-3`.

| Fault | Now |
|---|---|
| A request for daily candles that failed was never held to the 00:55 deadline. Trouble with one coin could hold back the other for as long as it lasted | At 00:55 UTC it is asked once more. Without an answer yesterday's close counts as missing: no decision for that coin, and the other one goes on. What is held keeps its last known price, marked as old |
| Found while correcting it: an order at past prices whose hourly candles never came held back the next day in the same way | It has until 00:55 UTC of the next day, then it is missed, with the reason |

- **Started after 00:55:** a market that doesn't answer gets 15 minutes from the first question. One failed request after a restart can't turn a good close into a missing one.
- **Older closes** that are needed at the very start have no deadline. They are asked for again the next night.
- **The price of a missing close:** by the rule above there is no purchase of that coin for the next 20 days, because one of its 20 closes is missing. So an outage that lasts through 00:55 UTC (6:25 am in India) costs purchases until 21 days later. A
  computer that is off at that time and comes back later doesn't have this problem: it reads the close when it returns.

**A third review, the same day,** found two edge cases of the same deadline. The version is now `c2-forward-4`.

| Fault | Now |
|---|---|
| The deadline counted only when hourly candles didn't come at all. An answer that never became usable, because the market's clock stood still or the hour never ended, could still hold back the next day | No answer and no usable answer are the same: until 00:55 UTC of the next day, then the order is missed |
| Each restart gave the 15 minutes again, so frequent restarts could wait for ever | The end of the 15 minutes is written into the journal, once for each coin, day and kind of price (daily or hourly). A later restart goes on with it |
| Found while correcting it: an old or incomplete daily answer could turn good earlier closes into missing ones, above all in the first night | An answer older than the end of the day, or without yesterday's close before 00:55 UTC, settles nothing |
