# How many signals would other settings give?

**Written on 30 December 2026, before the first count. It counts signals and shows no profit, no loss and no price after a signal.** The running bot isn't changed.

## The question

In three sessions with real-time prices the small-cap rules gave one signal a day. Is one setting mainly responsible, and could other ideas give enough trades to learn from faster?

## What is counted

Each stock of the day's scans on its own, once, at its first signal, from the minute the scanner first showed it. The bot's own limits (one position at a time, five watched stocks) don't apply. Everything else is as in the bot of 26 December 2026.

| | Changed | Everything else |
|---|---|---|
| **Baseline** | nothing | |
| **Gap 15%** | at least 15% up instead of 20% | as the baseline |
| **Volume 250,000** | shares before the open, instead of 500,000 | as the baseline |
| **Until 11:30** | last entry 11:30 instead of 10:30 New York | as the baseline |

Two other ideas, only to see how often they would come up. They use the baseline's filters for gap, volume and price, and the same hours (09:31 to 10:30):

| | Signal |
|---|---|
| **Opening range** | the first minute that closes above the highest price of 09:30 to 09:35, from 09:36 on. The premarket high doesn't matter |
| **Pullback** | after a minute has closed above the premarket high, the first later minute that touches it again (low at or below) and closes above it |

## How it is read

- **First screen for the three settings:** at least one more signal than the baseline every two sessions. Below that the change waits. Five sessions are too few to reject anything for good.
- **More signals isn't better.** A setting or idea that comes up often enough needs a registered test of its own, on days nobody has looked at, before any profit is worked out.
- **Not independent:** the same stock on the same day in several columns is one observation. The number of different stock-days is shown too.

## Days

| Day | Live prices |
|---|---|
| 22 and 23 December | 15 minutes late: the bot couldn't trade. The saved prices are complete, so they are counted apart |
| 24 December (half day), 28 and 29 December | Real time |

## What the saved days can't show

- **Only stocks the scanner showed are there.** Nobody knows what the others would have given. That isn't zero.
- **Volume 250,000 is counted too low.** The scanner was asked for stocks with 500,000 shares or more, so many smaller ones were never listed.
- **Until 11:30 is counted too low.** The last scan is at about 10:00. Stocks that began to move later are missing.
- **Scans missed while an order waited or shares were held** (24 and 28 December) leave stocks out or show them late.
- **Gap 15%:** the scan lists the 20 largest risers, so stocks between 15% and 20% are mostly there, but not all on a busy day.
- A stock without a saved previous close can't be judged. It is listed as "unknown", never as "no signal".

## Known before the count

The baseline's signals of these days: none on the 22nd, RETO on the 23rd, RGP on the 24th, EHGO on the 28th and SGLY on the 29th. If the counter doesn't find exactly these, it is wrong.

---

# Result, 30 December 2026

**None of the three settings reached the first screen. The opening range came up twice as often as today's signal.** Counted once, with the method above. Today's rules gave exactly the five known signals, so the counter agrees with the bot.

| Signals | 22 Dec (late prices) | 23 Dec (late prices) | 24 Dec | 28 Dec | 29 Dec | **Real time, 3 days** | All 5 days |
|---|---:|---:|---:|---:|---:|---:|---:|
| Stocks looked at | 22 | 27 | 24 | 16 | 35 | 75 | 124 |
| **Baseline** | 0 | 1 | 1 | 1 | 1 | **3** | 4 |
| Gap 15% | 1 | 2 | 1 | 1 | 1 | **3** | 6 |
| Volume 250,000 | 1 | 1 | 1 | 1 | 1 | **3** | 5 |
| Until 11:30 | 0 | 1 | 1 | 1 | 1 | **3** | 4 |
| Opening range | 0 | 2 | 1 | 2 | 3 | **6** | 8 |
| Pullback | 1 | 0 | 1 | 1 | 1 | **3** | 4 |
| *Different stock-days* | 3 | 2 | 2 | 2 | 3 | ***7*** | *12* |

| Setting | More than the baseline | First screen (one more every two sessions) |
|---|---|---|
| Gap 15% | +2 in 5 days, none in real time | not reached, close |
| Volume 250,000 | +1 in 5 days, none in real time | not reached, but counted too low |
| Until 11:30 | none | not reached, but counted too low |

## What it says

- **The rise of 20% is the filter that removes most stocks:** 89 of the 124 never got past it. That is what the rule is for: the scan also lists the day's smaller risers.
- **Loosening one setting hardly helps,** as far as these days can show.
- **Another kind of signal helps more.** The opening range gave 8 signals, partly on the same stocks.
- **All six together: 12 different stock-days in 5 days, about 2.4 a day.** Added up over the columns it is 31, but most of that is the same stock again. And a signal isn't a trade: of the bot's three real orders one was filled in full.

## What it doesn't say

Nothing about profit. Five days are few, and four entries (MARA twice, MBLY, LZM) couldn't be judged, because IBKR gave no earlier close. Nothing is rejected for good; nothing is ready for the bot.
