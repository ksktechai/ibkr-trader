# Amendment 2 to the small-cap history test: the runner, the open points, and an account for information

**30 December 2026, before stage 1 has run and before anyone has seen one of its prices.** The runner was written and tried with made-up prices only. **No rule, period limit, pass mark or number of trades changes.** This page settles what the
[registration](SMALLCAP-HISTORY-TEST.md) and [amendment 1](STUDY-AMENDMENT-1.md) left open. It holds for stage 1; stage 2 gets the same code.

**Corrected twice the same day after independent reviews, still before any result.** What changed is listed at the end.

## Settled now

| Point | How it is |
|---|---|
| **First month** | January 2025, the first whole month in the download. So 21 months, 437 trading days, to 30 September 2026 |
| **Seed** | 20261229, as in amendment 1. 10,000 draws of whole weeks (Monday to Friday) |
| **R** | The result after fees, divided by what the shares would lose from the order's limit down to its stop |
| **2 and 5 cents** | Taken off shares sold by a stop, after the walk. Orders, cash and limits stay as they were ("the same trades again") |
| **Above zero** | More than half a cent for sums in USD; more than a millionth for the average R, which is rounded to millionths first: 0.000001 isn't enough, 0.000002 is |
| **Scans moved by an order** | Prepared for every minute from 09:31 to 09:59, second 15 |
| **A hole in the prices** | A minute in which no downloaded stock traded at all. It leaves an order **without an answer** if it lies between the first minute in which the order could fill and its end: the end of the waiting time if it wasn't filled, the sale if it was. A purchase, the stop or the target could have been in it. A hole after the sale changes nothing, and neither does a minute in which only this stock was quiet. A row with 0 shares isn't a trade |
| **The day before the first month** | Its table must be there (31 December 2024). An older one doesn't replace it |
| **"Yesterday's close"** | The close of the trading day right before, by the calendar, converted for a split on the day itself. If a stock isn't in that day's table, it has no yesterday's close and isn't picked, whether it is new or only paused. An older close is never used: nobody knows what happened in between. How many busy stock-days are left out for this is shown |
| **The minutes such a stock would need** | None: it can't be picked. All other stocks need the same minutes as before, so the download is complete as it is |
| **A day without any minutes** | If no stock has a minute from 09:30 to 10:30 on a trading day, prices are missing and nothing runs. Days with single empty minutes in that hour are listed, with the number of minutes |
| **A missing result and the weekly limit** | See "The weekly limit" below |

## Orders without an answer

- Each stands for the rest of its day, so there is at most one a day. Later orders of that day aren't played.
- Taken for: 5 R, or the largest single order or whole day seen on the side against the verdict, if that is more. For a pass these are losses, for a fail gains.
- **An open case** is one whose prices end early or are missing after the order: it may have been held through a halt. One open case is enough to turn a pass into **no verdict**, because no number covers it. A fail isn't changed by that rule alone, because it only says "not shown". It does **not** say that the missing
  outcome was a loss: it may have been a gain. The stress with gains covers that as far as a number can.
- A hole in the prices of all stocks is counted and stressed, but isn't an open case.
- **Days and weeks.** Each missing order stays on its own day for the three best days. Only for the weeks drawn at random are they also tried all together in one week, in every week with a finished trade or a missing order.
- The report names each one, from what time its day wasn't played, and that it may hide a loss or a gain.

## The weekly limit

The bot stops for the week after a loss of 160. After an order without an answer nobody knows the week's result:

- **A loss there could have stopped later days that were played.** So a finished trade on a later day of the same week makes the week unsure.
- **A gain there could have allowed days that were stopped.** So a week that had reached its limit, with a trading day left after the missing order, is unsure too.

**One unsure week means no verdict,** for a pass and for a fail. No order is invented, and none is taken out of the count: the known walk is shown as it is. An order missing on the last trading day of its week touches no other day, and every Monday starts fresh.

This is stricter than needed: some verdicts would survive every possible course of such a week. Working all of them out would be a second program with faults of its own. What it costs is small. The registration treats "fail" and "no verdict" alike (stop, buy nothing), and an open case blocked a pass
before too. New is only this: a hole in all prices from Monday to Thursday now also blocks a pass if the week had later trades.

## Added, for information only

**A second account with its own size.** The registered test sizes its trades for the paper bot's limits. The same mornings are played once more with the money of the bot's weekly report "at the real size" and a risk of its own
(`TRADER_REAL_SIZE_START_USD` and `HISTORY_STAGE1_RISK_PCT` in `.env`; the percentage is separate from the weekly paper report's, which may use another one): that much settled cash each morning, that percentage as risk, twice the risk as the day's limit, four times as the week's. The bot's highest position of 3,000 stays.

- **These sizes are modelled,** worked out from each signal. They don't depend on what the paper account ever bought, and they aren't paper fills.
- **No unlimited market:** the trades that would take more than 5% of all shares traded in the minute of the purchase are counted, and the result is shown again with those cut to 5%, in whole shares. 5% is an assumption, not a measurement. The trades stay the same ones: money that would have been free, or other limits, aren't played.
- **What it includes:** commissions and the registered extra on stops and on the sale before the close. **Not included:** price data and taxes. Every morning starts with the same cash; gains aren't added up.
- It has no pass mark, doesn't change the verdict, and isn't a reason to run anything again.

The result measured in R hardly depends on the size. This account shows two other things: how much the minimum commissions and the cash of a small account matter.

## What the result shows and doesn't show

It shows each pass mark, the orders by outcome, every year (also one without trades; a part of a year is marked), winners for all three costs, orders in stocks of an unknown kind of share, wins and losses, the largest fall, commissions, and the old faulty fills beside it. It shows no price.

**It can't show:** signals the bot refused for want of cash or because of a limit (they aren't orders), how many shares were really for sale, or the order of prices inside a minute.

## How it is started

`scripts/past.sh stage1`, **once.** It refuses unless all of these hold: no result exists yet, the owner has given `HISTORY_STAGE1_APPROVED=yes`, the code check passes in the same run, and no price or fact is missing. Only one run at a time is possible, a finished result is never replaced, and a run that stops for missing data or breaks off can be started again. Nothing about money is
printed before everything has been worked out.

The scan is the very same code as in the code check (`Mornings`), so what the check finds right is what stage 1 uses.

## What the review changed

An independent review on 30 December 2026 read the runner at `6bd23e7`. Each point was reproduced with made-up data: by a test that failed on that version, or by putting the fault back.

| Found | Now |
|---|---|
| A missing Monday left the rest of its week standing, and the sample passed | No verdict ("The weekly limit") |
| Without 31 December 2024, 2 January 2025 looked like a day without signals | Its table is required |
| A hole before the purchase or while holding was ignored if the order filled | Without an answer |
| An average of exactly 0.000001 R passed | It doesn't |
| Missing results were put on one day together, which could make them one "best day" | They stay on their own days |
| Two starts at once could both run, and the later one replaced the result | One run, one result |
| 5% was worked out from a rounded number: 98 shares instead of 99 | Whole shares from the volume itself |
| The way back to an old high wasn't counted as time below it | Counted |

Added on our own: a hole matters for every kind of sale, not only for a target, because a missing minute can also hide the target before a stop. And a whole day without minutes stops the run.

**The second review** read `563a1a5` and found one more fault that mattered:

| Found | Now |
|---|---|
| A stock that wasn't in yesterday's table kept an older close, so an extra old file could change the picks | Only the close of the trading day right before counts |
| A row with 0 shares hid a hole in all prices | Only trades count |
| The report gave only the number of days with empty minutes | The days are listed |

**A known difference from the bot:** if a stock didn't trade at all yesterday, for example because it was halted all day, the live bot uses its last close of the 7 daily prices it asks for. The study leaves such a day out. It follows the registration ("yesterday's close"), and it can miss a trade the bot would have made.

**No strategy rule, setting, date, number or pass mark changed.**
