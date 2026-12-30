# Random-entry test: does the breakout signal add anything? (registered, not run)

**Amended on 29 December 2026, before the first result: how orders are filled ([amendment 1](STUDY-AMENDMENT-1.md)). The text below is the original registration, unchanged. Its pass marks stand.**

**Written on 24 December 2026, before any random entry was tried.** The idea is from a Reddit reply: someone kept a strategy's exits, replaced its
entries with random minutes, and the random ones did better. Its signals were adding nothing. Nothing in the bot changes for this test.

**The question:** the small-cap bot buys when a stock closes above its premarket high. Does that beat buying one of the day's scanned stocks at
a random minute, with the same stop, target and costs?

Left out: 21 to 23 December, whose results were already known. The test starts with 24 December 2026.

**Note of 26 December 2026, before any result: "premarket" means 04:00 to 09:30 New York, from this test's first day (24 December 2026).** US shares also trade from 21:00 to 04:00
since 6 December 2026, and IBKR sends those minutes too. They stay in the saved files, but neither the premarket high nor the premarket volume uses them. The pass marks, versions and
dates of this test are unchanged.

## The two sides

| | Real signal | Random entry |
|---|---|---|
| Stock | The one that broke out | Any stock the scanner had shown that day, each with the same chance |
| Minute | The first close above the premarket high | Any minute from its first scan on, between 09:31 and 10:30 New York |
| Must hold at that minute | All the bot's rules | The same price, gap and premarket volume rules; **not** the breakout, "no chasing" and breakout volume rules |
| Order, stop, 2R target, 5-minute expiry, 15:50 close (12:50 on half days), costs | The bot's | The same |

- Both come from the saved scans and 1-minute bars, one trade at a time per stock, with the rules of the virtual trades ([HISTORY.md](HISTORY.md)).
- Each real trade is paired with one random entry **on the same day**, so a good or bad market day counts for both. A stock isn't drawn twice for one
  day while others are left.
- A draw with no stop below the entry, or that doesn't fill, is drawn again. Only filled trades count on the real side too.
- **Why not a random minute in the same stock?** Those stocks were picked because they broke out later. Buying them earlier would use knowledge of
  the future, and the random side would look too good.

## Pass mark

**Judged once**, on the same trades as the [exit test](SMALLCAP-EXIT-TEST.md): the first whole weeks with at least 60 filled trades on at least 25
different days, or no verdict if that isn't reached by 30 June 2027. The 2R target is used here whatever the exit test says.

The random side is drawn 10,000 times (fixed seed), each time one full set of trades. The signal **passes** if its average R after costs is higher
than in **95%** of those sets.

| Result | Meaning |
|---|---|
| Pass | The breakout picks better moments than chance. Whether it makes money after costs is still the paper test's question |
| Fail | We have no evidence that the breakout helps. A profit would then come from the stocks, the market or luck |

A result decides nothing by itself: the owner does. The advice after a fail is not to go live on this signal.

No second kind of random entry, no other window, no filters, and the pass mark doesn't move.

## Known limits

- With 60 trades only a clear advantage shows: roughly 0.3R a trade. A fail means "not shown", not "proven useless".
- If only one or two stocks qualify on a day, the random side often buys the same stock, which makes the two sides more alike.
- One-minute bars flatter both sides in fast stocks; the comparison suffers less from that than the results themselves.

## When to run it

Together with the exit test, once the sample is complete, and not before.
