# Premium study: was the premium worth it? (log only)

**Written on 26 December 2026, before the study had any result.** The rules below don't change afterwards.

## The question

An option's price contains a guess: how far the fund will swing until expiry. Whoever sells options is paid for that guess. It can only pay
over time if the **expected swing** is usually bigger than the **real swing**. This study writes both down for each spread, and asks two things:

1. Was the expected swing bigger than the real one?
2. Did spreads sold in calm markets do worse than those sold in livelier ones?

**It places no orders and changes no trade.** Its code can only ask for prices.

## Which spreads

The same ones as the [exit study](EXIT-STUDY.md):

- **Practice spreads, which are judged:** at most one a week for each of SPY, QQQ and IWM, picked by the bot's own rules.
- **The bot's own spreads, shown but not judged.** About 15 a year is too few.

Only spreads opened after this study is running count. The two spreads of 22 December and the practice spread of 24 December are not in it: their
expected swing was not saved when they were opened.

## How it is measured

- **Expected swing:** worked out from live option prices on the day the spread is opened, for a strike at today's price, from that moment
  until expiry. Tiger's own figure isn't used, because it doesn't move during the day. If the option prices can't be trusted, the next look on the same
  day is used. If none can, the spread is left out.
- **The same for the put we sell** is saved too, for information only. It is normally higher, because buyers pay extra for protection against a
  fall. Judging on it would make the premium look better than it is.
- **Real swing:** all the daily moves added up in the same way (squared, summed, square root), from the price at that look to the
  close on the expiry day. It always runs to expiry, even if the spread was closed early, because that is what the option's guess covered.
- Both are percentages of the price. **"Expected 5.0%, real 4.0%"** means the premium paid for more swing than came.
- **The result** of a spread is what the exit study wrote down for the bot's present exits, at the worse side of the quotes, after fees.
- **Calm or lively:** each symbol's judged spreads are sorted by expected swing, at a yearly rate. The lower half is calm, the upper half lively. With an
  odd number the middle one is calm.
- **Exactly one close for every trading day,** half days included and holidays left out. If one is missing or given twice, the spread waits for complete
  prices and isn't counted. (Checked this strictly since 27 December 2026, before any spread had finished. The pass marks are unchanged.)
- The daily closes are fetched after expiry. The computer may be off in between: nothing is lost if it is on again within 30 days of the expiry.

## How it is judged

**Once**, on the first whole entry weeks with at least 60 finished practice spreads from at least 30 different weeks, all under the
same rules version. Before that the report says TOO EARLY.

| Question | The answer is yes only if |
|---|---|
| Was the premium worth it? | The expected swing is bigger on average, and still is at the cautious end |
| Are calm markets worse? | The average result is lower in the calm half, and still is at the cautious end. At least 10 spreads with a result in each half |

The cautious end is 2.5% of 10,000 resamples (runs of 6 entry weeks, fixed seed), as in the exit study. Anything else means **not shown**, which
is not the same as "no".

## What it can't tell

- **A yes doesn't mean the spreads make money.** Fees, the insurance put and the bid/ask gap come off first. The scorecard judges the money.
- It only sees days on which our rules would sell: above the 20-day average, with enough credit. In very calm markets the credit is often
  too small, so the calmest days are missing.
- The three funds move together and the spreads overlap, so 60 spreads hold much less information than 60 separate ones. That is why whole runs of weeks
  are resampled.
- Without a real crash in the sample, the answer is about quiet times only.
- The stock price at the start is Tiger's free one, about 15 minutes old. Interest and dividends are ignored. Both errors are small next
  to a month's swing.

**No rule changes because of this study.** A yes or no goes to the owner, and any change would restart the options count from zero.

## Where to see it

`premium/spreads.csv` in the bot's data, a Friday message, and `scripts/check.sh premium` at any time. `TIGER_EXIT_STUDY=false` switches off both studies.
The first results come after the first expiry, about five weeks after the start. The verdict takes about nine months or more.
