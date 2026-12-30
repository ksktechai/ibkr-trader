# Small-cap exit test: 2R, 3R or no target? (registered, not run)

**Amended on 29 December 2026, before the first result: how orders are filled ([amendment 1](STUDY-AMENDMENT-1.md)). The text below is the original registration, unchanged. Its pass marks stand.**

**Written on 24 December 2026, before any version but the current one was tried.** From the "Better Backtesting" email course by Dave
Mabe (lesson 2): targets of 3 to 4 times the risk can beat closer ones. Nothing in the bot changes for this test.

What was known when this was written: three sessions of the current rules, with two trades, both of which won about 2R (21 and 23
December). **Those three sessions are therefore left out.** The test starts with 24 December 2026.

**Note of 26 December 2026, before any result: "premarket" means 04:00 to 09:30 New York, from this test's first day (24 December 2026).** US shares also trade from 21:00 to 04:00
since 6 December 2026, and IBKR sends those minutes too. They stay in the saved files, but neither the premarket high nor the premarket volume uses them. The pass marks, versions and
dates of this test are unchanged.

## The three versions

Same signal, entry, stop and size. Only the target differs:

| Name | Target |
|---|---|
| `2R` (what the bot does) | 2 x the risk |
| `3R` | 3 x the risk |
| `none` | no target: stop, or sold before the close |

No fourth version, no other stop, no filters. Each extra try makes a lucky winner more likely.

## Data and rules

- Every stock on the scanner, one virtual trade each at most, from the 1-minute bars the bot already saves every night (`data/scans`,
  `data/history`), with the rules of the virtual trades ([HISTORY.md](HISTORY.md)).
- The backtester's cautious fills: if one bar touches both the stop and the target, the stop counts. Its normal slippage and fees apply.
- "Sold before the close" is 15:50 New York, or 12:50 on half days, like the bot.
- Results in R (the result divided by the risk taken), so big and small positions count the same.

## Pass marks

**Judged once**, on the first whole weeks that contain at least **60 filled trades on at least 25 different days**. If that isn't reached by 30
June 2027 the test ends without a verdict and the 2R target stays.

`3R` or `none` **passes** only if all of these hold:

1. its average R is above that of `2R`, and still is at the cautious end: 2.5% of 10,000 resamples of whole weeks, fixed seed (2.5% and not 5%,
   because two alternatives are tried)
2. its own average R is above zero after fees and slippage
3. it is still above zero without its three best trades: a far target lives on a few big winners, and three must not carry it all

Anything else means: keep 2R. If both pass, the one with the higher cautious advantage counts. A pass changes nothing by itself: the owner
decides, and the paper test then starts counting from zero under the new rule.

**This doesn't answer whether the strategy makes money.** That is the paper test's question ([SMALLCAP.md](SMALLCAP.md)). If all three
versions lose, the answer is to drop the strategy, not to pick the least bad exit.

## When to run it

The bars are saved anyway, so nothing is lost by waiting. The replay is built and run when the sample is complete, and not before: looking
at the numbers early would tempt us to stop at a lucky moment.

## Known limits

- One-minute bars can't show how a fast small stock really trades; real fills are likely worse, above all on stops and through halts.
- Trades on one day move together (same market mood), which is why weeks are resampled.
