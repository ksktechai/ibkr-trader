# Ideas to review later

A parking list, so good ideas aren't lost and nothing is built in a hurry. **Nothing here is built, and nothing here
changes a trade.** Each idea needs the owner's yes first. A rule being tested on paper is not changed in the middle of its
test: that would restart the count from zero.

## 2026-12-25: selling puts and calls ("the wheel")

The wheel: sell a put; if the stock falls you must buy 100 shares; then sell calls on those shares until they are bought from you.

**Source:** two AI summaries on Reddit (r/options, r/stocks, r/CoveredCalls, r/dividends and others). The threads themselves
were not read. Comments are opinions, so the main claims were checked against published figures.

### What the figures say

| Claim on Reddit | Checked against | Verdict |
|---|---|---|
| Buy and hold wins over the long run | Cboe's put-selling index on the S&P 500, from January 2007: **6.7% a year**, against **10.7%** for the S&P 500 itself ([Cboe factsheet](https://cdn.cboe.com/resources/indices/factsheet/CboeGlobalIndices_PUT-Index.pdf)) | True since 2007 |
| | The same index from 1986 to 2019: 9.6% against 10.2% ([Neuberger Berman](https://www.nb.com/-/media/NB/Article-Assets/u0346_1119_simply_putwriting.ashx)) | Much closer over that period |
| Selling options gives a smoother ride | Worst fall since 2007: 32.7% against 50.9% (same factsheet) | True, but still a big fall |
| The premium won't save you in a crash | The same 32.7% fall, on the whole index and with no borrowing | True |
| Covered calls make extra money | Most of the return comes from owning the shares. The option part added a little, at low risk ([Israelov and Nielsen, 2015](https://rpc.cfainstitute.org/research/financial-analysts-journal/2015/covered-calls-uncovered)) | Partly true |

The index is not our strategy. It sells puts at today's price with the full cash set aside. We sell further away and buy a
second put as insurance, which costs part of the premium. So these figures say nothing about whether our spreads will pay.

### What we already do

| Advice | In the bot |
|---|---|
| Use broad funds, not single stocks | Options on SPY, QQQ and IWM only |
| Keep positions small | One monthly spread open at a time, with a maximum loss per spread and per week |
| The premium is not a cushion | Every spread includes the insurance put |
| Practise first | Paper only, with a scorecard to pass |
| Compare with buy and hold | The Friday scorecard compares with holding SPY, once there are counted trades |

## Feature list

| # | Idea | Why | Changes trades? | Work | Suggested time |
|---|---|---|---|---|---|
| 1 | **Premium against result** in the Friday message: premium collected, fees, what was really kept | Premium looks like income even while the account is losing | No, message only | Small | January |
| 2 | **Was the premium worth it?** Save the price swing the option expected at entry, then the swing that really happened | Selling options only pays if the expected swing is usually bigger than the real one. This measures it on our own trades | No, log only | Medium | January; the sooner it starts, the more data |
| 3 | **Clear message on early assignment**: "you were given shares", with what to do | See the note below | No, message only | Small | Before real money |
| 4 | **Compare with the put-selling index**, beside "just holding SPY" | A fairer yardstick than SPY alone | No, message only | Small, if we find a free source for the index | After 10 counted trades |
| 5 | **One limit across everything**: SPY, QQQ and IWM usually fall together, so three spreads are close to one big bet | Not needed while one monthly spread is open at a time | Yes, it can only block a trade | Medium | Before that limit is ever raised |

**Note on 3.** The buyer of a put can use it early, and then we receive 100 shares per contract. The daily comparison looks at option
positions. Shares are looked at only for same-day spreads. The missing put stops the bot (HALT), but the message does not say why.

**Note on 2.** Tiger's own figure for the expected swing doesn't move during the day, so it must be worked out from live prices, as the bot
already does for delta.

## Looked at and not adopted

| Idea | Why not |
|---|---|
| The wheel on SPY or QQQ | One put needs the cash for 100 shares, tens of thousands of dollars |
| The wheel on a cheap single stock | One stock can fall a long way and stay there, and the premium is small beside that. Earnings days add jumps, and the bot has no earnings filter |
| Picking whatever pays the highest premium | The premium is high because the risk is high |
| Dropping the insurance put to keep more premium | It removes the limit on the loss |
| Covered calls on shares we own | The bot doesn't hold shares for the long term |

## How an idea moves on

1. The owner says yes to one item.
2. If it can change a trade, its test and pass marks are written down **before** any code.
3. It is built on a branch, with tests, and merged only after a second yes.
