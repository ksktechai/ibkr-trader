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

## 2026-12-25: the gold trade (Reddit, "Up $7.8k in December")

The rule: after 6 pm New York, wait for the first 15-minute price gap on gold futures to be reversed, and trade in the direction of the
reversal. Stop and target are the same distance away. One trade a day.

**Source:** the [post](https://www.reddit.com/r/Daytrading/comments/1yq3deh/up_78k_in_december_as_a_full_time_trader_heres_my/)
and the 83 of its 235 comments we could read. The poster reports three good months in a row and wins two trades in three.
Other readers tested the rule. Their results are their own claims; we have not repeated them.

| Tested by a reader on | Trades | Result |
|---|---|---|
| Gold, the last 12 months | 271 | 56.5% wins, made money. About 50% wins with random entries |
| Gold, Sep 2024 to Dec 2026 | 577 | 54.8% wins, small profit, nearly all of it from 2026. Moving the stop a little turned it into a small loss |
| Gold, 2010 to 2026 | not given | Made money only in 2025 and 2026 |
| Gold, 15 years | not given | "Not good" |
| Nasdaq futures, Jun 2024 to Dec 2026 | 573 | 49.4% wins, a small loss. The opposite trade did just as well |

**Verdict: not adopted.** The poster's months look real, but the longer the test, the weaker the result. The profit seems to come from an unusual
two years for gold. It also doesn't fit us: one reader measured an average stop of about USD 1,500 on a full gold contract, so about
USD 150 on the small one, and we risk USD 60 per trade. The bot can't trade futures either.

**What we take from it** is how the readers tested it: idea 6 below.

## Feature list

| # | Idea | Why | Changes trades? | Work | Suggested time |
|---|---|---|---|---|---|
| 1 | **Premium against result** in the Friday message: premium collected, fees, what was really kept | Premium looks like income even while the account is losing | No, message only | Small | January |
| 2 | **Was the premium worth it?** Save the price swing the option expected at entry, then the swing that really happened | Selling options only pays if the expected swing is usually bigger than the real one. This measures it on our own trades | No, log only | Medium | January; the sooner it starts, the more data |
| 3 | **Clear message on early assignment**: "you were given shares", with what to do | See the note below | No, message only | Small | Before real money |
| 4 | **Compare with the put-selling index**, beside "just holding SPY" | A fairer yardstick than SPY alone | No, message only | Small, if we find a free source for the index | After 10 counted trades |
| 5 | **One limit across everything**: SPY, QQQ and IWM usually fall together, so three spreads are close to one big bet | Not needed while one monthly spread is open at a time | Yes, it can only block a trade | Medium | Before that limit is ever raised |
| 6 | **Two more honesty checks in every backtest**: does the opposite trade do just as well, and does the result survive a small change to one rule? | Both exposed the weak spots in the gold trade. We already have results by year, luck checks and a random-entry test | No, report only | Medium | With the next backtest |

**Note on 6.** The small changes are fixed before the run and only show whether a result is fragile. The best one is never picked.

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
