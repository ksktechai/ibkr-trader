# Opening range on small caps: a test of its own (registered, not built, not run)

**Written on 30 December 2026, after the [signal count](SIGNAL-COUNT.md) and before any profit of this idea was worked out, on any day.** Revised the same day after the second independent review (listed at the end). Research only. It can't send an order, and the bot isn't changed.

## The question

The count found twice as many signals as today's rule. **Is the earlier signal worth anything after costs?** More signals alone prove nothing.

## The rules

Everything is as in the [small-cap rules](SMALLCAP.md) of 26 December 2026, except the signal. **The signal differs in two ways at once:** another price to break, and no condition on the volume of that minute. So a different result can't be put down to one of the two.

| | Today's rule | Opening range |
|---|---|---|
| Stocks | The scanner's top 5 gainers | the same |
| Filters | Up 20%, 500,000 shares from 04:00 to 09:30, price 2 to 20 | the same |
| **Signal** | First 1-minute close above the **premarket high**, on at least average volume | First 1-minute close above the **opening range**: the highest price of the minutes that begin at 09:30, 09:31, 09:32, 09:33 and 09:34. No volume condition |
| No chasing | Not if an earlier minute has closed above that high | the same, with the opening range's high |
| First check | 09:31:15 | 09:36:15, for the minute that began at 09:35 |
| Last check | 10:29:15, for the minute that began at 10:28 | the same |
| Order | Limit 0.5% above the close, 5 minutes to fill | the same |
| Stop | Below the last three 1-minute lows, at most 6% away | the same |
| Target | Twice the risk | the same |
| End of day | Sold 10 minutes before the close | the same |
| Limits | One position, one order per stock a day, day and week limits | the same |

### Settled in detail

| Point | How it is |
|---|---|
| **A quiet minute in the opening range** | Nothing traded in this stock, but others did: no price, so it can't be the highest. At least one of the five minutes must have a trade; else there is no signal that day |
| **A hole in the opening range** | A minute in which no downloaded stock traded: the range isn't known. No order is made up. Every stock-day that passed the filters is listed, and the day counts like an order without an answer, for the stress and for its week |
| **The stock comes onto the watch list late** | It is judged from the next check on, with all its minutes since 09:30. If one of them has already closed above the range, it is too late for that day |
| **Which minute is judged** | The newest finished one with a trade, at most 3 minutes old, as in today's rule |

The signal is the one that was counted. The exits were not part of the count; they are today's exits, chosen because they are today's, not because of a result.

## How it differs from our earlier opening-range strategy

That one ([STRATEGY.md](STRATEGY.md)) made +714 USD in three years, but its settings had been chosen on 2026, and 2024 and 2025 alone lost about 390.

| | Earlier | This one |
|---|---|---|
| Stocks | About a dozen fixed large ones | Small ones that jumped this morning |
| Prices | 5-minute bars | 1-minute bars |
| Conditions | 1% gap, above yesterday's high, busy first minutes | 20% gap, busy before the open |
| Stop | The range's low | Below the last three lows, at most 6% |
| Target | None, held to the close | Twice the risk |

So it isn't a repeat. But the name is the same for a reason: **the basic idea has already failed once, on other stocks.** That lowers what to expect.

## Why it might work, and why not

- **For:** after big news, orders pile up at the open and take time to be worked off. A break of the first minutes shows which side is winning. It is reached earlier than the premarket high, so there is more room to the target. A
  [published study](https://ssrn.com/abstract=4729284) reports profits for breakouts of the first five minutes in stocks with unusual volume; it used all US stocks, long and short, no fixed target, and its own cost assumptions.
- **Against:** many small caps that jump fall back the same day, and companies often sell new shares into the jump. A break below the premarket high still has sellers above it. False breaks are common in the first hour, and small stocks have wide gaps
  between buying and selling price. It is a well-known pattern.
- **My expectation:** more trades, a lower share of winners than today's rule, and most likely no profit after costs. 60:40 against, a guess.

## Overlap with today's signals

**What the count showed:** 8 signals in five days. On **3** of them today's rule gave a signal for the same stock on the same day (RETO, EHGO, SGLY), once in the same minute. **5** were new (CRML twice, JUNS, SPPL, BDAI). These are signals, not purchases: SGLY's order, for one, was never filled. The count says how often there is
a chance, nothing about what it is worth.

**How overlap is counted in the test,** by trades. Every finished trade of the opening range falls into one group:

| Group | When |
|---|---|
| **Shared** | Today's rule has a finished trade in the same stock on the same New York day, in stage 1's registered walk |
| **Unknown** | Not shared, and today's rule has an order without an answer that day, or the day lies in one of its unsure weeks after such an order |
| **Of its own** | All others, also when today's rule gave a signal that wasn't filled |

The overlap of signals is shown beside it. Shared trades are partly the same bet, so the results of the two rules are never added together.

## Prices and period

- **The prices of stage 1** ([history test](SMALLCAP-HISTORY-TEST.md)): January 2025 to September 2026, fills by [amendment 1](STUDY-AMENDMENT-1.md), the counting of [amendment 2](STUDY-AMENDMENT-2.md). Nobody has seen a result on them. The idea comes
  from December 2026, which isn't in that period.
- **It is the second question put to the same prices.** That makes a lucky pass more likely, so its proof has to be stronger (below). That only covers this test: stage 1 keeps its own mark and its own chance of being wrong.
- **When:** once, after stage 1's verdict has been written down, **whatever that verdict is.** Not before, and stage 1's verdict isn't changed by it.

## Pass marks

The table of stage 1, with one line stricter and one added. All must hold.

| | |
|---|---|
| Closed trades | at least 150, on 100 different days |
| Total after fees; with stops 2 and 5 cents lower | above zero, all three |
| Average R with stops 2 cents lower, at the cautious end | above zero at **2.5%** (stage 1: 5%), 10,000 draws of whole weeks, seed 20261230 |
| Total without its 3 best days | above zero |
| **Trades of its own** (see "Overlap") | at least 50 on 40 different days, **counting only the group "of its own"**, never an unknown one. Total after fees above zero, **both** without the unknown ones **and** with them |

**Orders without an answer** are treated as in the two amendments, weekly limit included. For the last line, each one counts against the trades of its own unless today's rule has a finished trade in that stock that day. If the stress turns the line, or if there are fewer than 50 such trades, there is no verdict. The number of trades and days in each
group is always shown.
 Every year is shown. For information: the overlap with today's rule, and both rules side by side.

## What follows

| Result | What happens |
|---|---|
| Too few trades, or a mark missed | Written down and closed. **No other range, exit, filter or hour is tried on these prices** |
| All marks met | "Worth following". Then only simulated trades on **new** days from the registration of that step on, without orders. A paper order needs the steps of the project's promotion rule and the owner's separate yes |

## What has to be built

`PastDay` takes the bot's own signal class today. It would accept any rule with the same question ("a signal now, or not"), and the runner of stage 1 would be started with this one. Small, on its own branch, only after stage 1. Until then nothing is built.

## Tried so far on small caps

Today's rule (paper, virtual, stage 1 to come), exits 2R / 3R / none (registered), random entry (registered), and counts without profit: gap 15%, volume 250,000, until 11:30, pullback, this one.

## What the second review changed

| Asked | Decided |
|---|---|
| "Signalled", not "bought" | Corrected |
| Exact minutes, missing minutes, late stocks, last check | Settled in detail above |
| Overlap fixed before a result, unknown isn't unique | Three groups, by finished trades |
| Uncertainty and number of its own trades | Both ways, and at least 50 on 40 days (our own number, chosen before any result) |
| Third review: count only certain ones toward the 50 | Said so |
| Two things differ from today's rule | Said so. No third version without the volume condition is added: it would be one more try on the same prices |
