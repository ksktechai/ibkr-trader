# Ideas to review later

A parking list, so good ideas aren't lost and nothing is built in a hurry. **Only ideas 2, 9, 10, 13, 16 and 17 are done. Nothing here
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

## 2026-12-25: does selling put spreads on SPY pay? (Reddit test, 2005 to 2026)

**Source:** a [post](https://www.reddit.com/r/optionstrading/comments/1xzon7n/spy_put_credit_spreads_8395_win_rates_but_none_of/)
by someone who tested six versions of nearly our own strategy. The numbers are theirs; we have not repeated them.

- **Won 83% to 95% of the time, and still showed no reliable profit.** The average result was between -0.8% and +0.9% of the money at
  risk per trade.
- **A few bad weeks did the damage:** the worst 5% of trades made up 61% to 100% of everything paid out.
- **Old option prices were worked out from the VIX**, not real. The author checked them against 306 real spreads from 2026 and says the
  error is big enough to turn four of the six results around. So it proves neither a profit nor a loss.

| | Their test | Our monthly spreads |
|---|---|---|
| Time to expiry | 1 or 2 weeks | 30 to 45 days |
| New spread | Every day | One open at a time, only above the 20-day average |
| Way out | None: held to expiry | Half the credit, a stop, or 21 days before expiry |

**Verdict: no change, but a serious warning.** A high win rate proves nothing. Whether early exits help is what our
[exit study](EXIT-STUDY.md) measures, on real prices. Idea 7 below comes from this.

## 2026-12-25: are our fees bigger than the profit? (Reddit test on SPY option prices, 2018 to 2026)

**Source:** a [post](https://www.reddit.com/r/options/comments/1ssfskz/i_priced_every_spy_put_credit_spread_20182026_18m/) that priced 18 million
SPY put spreads and checked each against SPY's real closing price at expiry. The author sells option data. The numbers are theirs; we have not
repeated them.

**The line closest to our rules** (22 to 45 days, 30 delta, 5 wide): won 82% of the time, lost the full amount 14% of the time, and made
**about USD 13 per spread on average, before fees**.

| Average per spread | 5 wide (theirs) | 3 wide (ours; our own estimate, 3/5 of theirs) |
|---|---|---|
| Before fees | about +13 | about +8 |
| Tiger fees, in and out | about -12 | about -12 |
| **Left over** | **about +1** | **about -4** |

**If their numbers are right, our spreads only break even at best.** It is a rough guide, not a verdict:

- They held every spread to expiry and entered every day. We leave early and only enter above the 20-day average.
- Their prices are middle prices from a model of the option market. Real fills are worse.
- 18 million spreads sounds like a lot, but they all sit on the same eight years of SPY. A bad month hits thousands of them at once.

**Calm markets were the worst time to sell.** On the same kind of spread, the average was positive when options expected big swings (+USD 54) and
negative in normal (-10) and calm (-66) markets. Our 20-day filter may lean towards calm markets. That is a question for idea 2, not a reason
to change the filter in the middle of the test.

**A second post** ([strategies on SPY](https://www.reddit.com/r/options/comments/1xocxre/backtested_strategies_spy/)) reported 16% a year from weekly option selling
with a longer hedge, tested on 2023 and 2024 only, two good years, with estimated option prices. In the comments the author concludes that holding SPY
did best, and that the wheel did not beat it. Nothing to adopt.

## 2026-12-25: buying dips on SPY (hourly RSI)

RSI is a 0 to 100 score of how hard a price has been falling or rising. **The rule:** on hourly bars, buy SPY when RSI(14) drops below 30 and
sell when it is back above 50. No stop, held overnight.

**Source:** a [post](https://www.reddit.com/r/Daytrading/comments/1yq51kj/finally_found_a_simple_setup_that_held_up_hourly/) and its comments.
The numbers are the readers' own.

- **Better tested than most:** 188 trades since 2014, 75% won, +0.34% per trade after costs against about 0.03% for random entries. It stayed
  positive on the last three years, which had been kept aside.
- **A second reader** got similar results, also with nearby settings.
- **The weak spots:** it made far less than holding SPY (about +19% against +135% up to 2023). With no stop, readers saw single trades fall
  11% to 15% in March 2020. The author tried many other ideas first, so one good result can be luck.

**We tested a close relative:** buying daily dips on SPY, 2001 to 2021 ([research B](STRATEGY-RESEARCH.md)). It made +0.16% per trade and failed, because
the cautious estimate was below zero.

**Verdict: not adopted, but worth one fair test** (idea 8). It could not trade as it is: every stock purchase of ours has a stop, and
shares are sold before the close. It is also small: about 15 trades a year at +0.34% is roughly USD 50 a year on USD 1,000.

## 2026-12-25: lessons from people who run bots on IBKR

**Source:** four Reddit threads ([how painful is it](https://www.reddit.com/r/interactivebrokers/comments/1vfj06i/for_people_using_ibkr_api_for_automated_trading/),
[using their data](https://www.reddit.com/r/algotrading/comments/1wf7at8/for_those_who_use_ibkr_as_their_broker_how_do_you/),
[running it on a server](https://www.reddit.com/r/algotrading/comments/1q9fquy/ibkr_api_hosted_current_best_practice/),
[undocumented quirks](https://www.reddit.com/r/interactivebrokers/comments/1uaz57j/i_opensourced_our_ibkr_api_wrapper_after_6_months/)).
Each complaint was checked against our own code.

| What others ran into | Our bot |
|---|---|
| The gateway logs out and has to be started again | Covered: automatic login and nightly restart, reconnect, and the [watchdog](WATCHDOG.md) |
| After a reconnect the bot doesn't know what was bought or sold | Covered: it asks IBKR before any new buy ([recovery](RECOVERY.md)) |
| Prices built from the live stream don't match the real history | Covered: the bot only uses IBKR's own finished price bars |
| Prices are delayed or old, and nothing says so | Covered: it refuses to buy and sends a message |
| **The gateway is up, but its line to IBKR is down** | **Gap.** The bot only notices when the gateway itself is gone. IBKR's warnings are only written to the log, some of them not even that |
| **A price of zero** | **Gap, small.** Seen by others on live quotes, which we don't trade on. But price bars aren't checked for it |
| Real accounts need a login approved on the phone about once a week | Open, already on the [checklist](LIVE-READINESS-CHECKLIST.md) |
| Using the same login elsewhere can cut off the bot's prices | Open: a separate user for the bot, already on the checklist |

**A second batch** ([live trouble](https://www.reddit.com/r/algotrading/comments/1t7ashk/ibkr_api_is_a_fucking_joke/),
[paper account](https://www.reddit.com/r/algotrading/comments/1vi7087/ibkr_paper_api_unreliable_and_inconsistent/),
[late price bars](https://www.reddit.com/r/algotrading/comments/1sd3kl2/ibkr_client_gateway_api_vs_ibkr_tws_api/)):

| What others ran into | Our bot |
|---|---|
| A finished 1-minute bar is only ready about 5 seconds later; ask sooner and you get the old one | Covered: it asks 15 seconds after the minute, 10 seconds for 5-minute bars |
| IBKR's newer web connection logs people out | Covered: the bot uses the older, steadier IB Gateway |
| **Paper fills are not like real ones** | Open: idea 12 |
| **Ready-made gateway images could steal logins**; one reader's claim, no proof given | Open: idea 11. Ours is a well-known image, fixed to a version name, but a name can be pointed at new contents |
| The gateway crashes when it runs out of memory | Open: idea 11. We use the default amount |
| IBKR's live order list was wrong; only its own statements could be trusted | Open, already on the checklist: compare with IBKR's statements |

In the first gap (idea 10) the shares stay protected: the stop-loss is held at IBKR, not on our side. The risk is not being told.

## 2026-12-25: paper fills against real fills

**Source:** five Reddit threads; the useful ones are [is paper slippage like live?](https://www.reddit.com/r/algotrading/comments/jt2uf9/is_slippage_when_paper_trading_comparable_to/)
and [live slippage hits different](https://www.reddit.com/r/Trading/comments/1y5wnv9/live_slippage_hits_different_than_clean_backtests/).
Slippage is getting a slightly worse price than you expected. Readers agree that paper hides it, but nobody gives a reliable number.

**Our one real-time trade shows it.** On 24 December the stop for 461 RGP was at 2.71, and paper sold all 461 at exactly 2.71. A real stop
on a small, fast stock often sells a few cents lower. What that would do to this trade:

| Stop sells lower by | Loss | Wins needed to break even |
|---|---|---|
| 0 cents (paper) | USD 60 | 36% |
| 2 cents | USD 69 | 40% |
| 5 cents | USD 83 | 44% |

This is arithmetic on one trade, with its fees and its target, not a measurement. Buying is safer: the bot never pays more than its limit price.

The options bot already counts extra costs in its scorecard. **The small-cap test doesn't**: idea 13.

## 2026-12-25: stop-loss or no stop on put spreads?

**Source:** nine Reddit threads. Most are opinions, and they disagree. Two readers brought numbers. The numbers are theirs; we have not repeated them.

| Who tested what | Result |
|---|---|
| [QQQ put spreads since 2017](https://www.reddit.com/r/optionstrading/comments/1yqn830/qqq_credit_put_spreads_strategy/): 42 days, trend filter, profit target, stop. **Very close to our rules** | 149 trades, 70% won, about -3% in total over nine years. Profits +14,500, stops -17,400 |
| [QQQ and a leveraged fund since 2022](https://www.reddit.com/r/options/comments/1xt1rlo/defining_exits_for_losing_credit_spreads/), on real prices at the end of each day | Holding to expiry beat every early exit. The big losses were overnight jumps, which a stop can't catch |

**What it suggests:**

- Our stop may cost more than it saves. That is exactly what the [exit study](EXIT-STUDY.md) measures, and its rules stay as written.
- The trend filter did its job in the first test: it stayed out of the 2020 crash and most of 2022.
- An early exit raises the win rate, even when it lowers the profit. Another reason not to judge by wins.
- Size matters more than the stop. The second reader found that risking 10% of the account per spread never led to a 20% drop within a year; at 30% it did in about four years of ten. Ours
  is close to the first of the two.

**Verdict: no new idea and no change.** This is the third outside test in which spreads like ours end up around zero, which makes ideas 7 and 9 more
urgent.

**Also checked:** one reader's stop never sold because it had a price limit attached. Ours for shares has none, so it sells at the next price. For
options the bot watches the price itself; if the computer is off, there is no stop, and the insurance put is what limits the loss.

## 2026-12-25: do small stocks that jump keep going?

**Source:** five Reddit threads. The one that matters: [3,000 small-stock jumps since 2022](https://www.reddit.com/r/Trading/comments/1ti52ak/systematically_trading_and_backtesting_small_cap/),
all up more than 45% before the open. The author trades the other side (he bets on falls) and runs a data website. The numbers are his; we have not repeated them.

| What happened that day | Share |
|---|---|
| Closed below the opening price | 64% |
| Went above the premarket high at some point (our buy signal) | 43% |
| Made the day's high before 10:30 New York | 79% |
| Made the day's high in the first 15 minutes | about half |

**What it means for us:** most of these stocks fade, and we buy them. We buy only the ones that break the premarket high, after a jump of 20% or
more, and we take profit at twice the risk, so his numbers don't settle it. But they are a warning, above all about holding for hours. No
rule changes: the [exit test](SMALLCAP-EXIT-TEST.md) and the [random-entry test](RANDOM-ENTRY-TEST.md) already ask the right questions.

**Betting on falls instead: not adopted.** It needs borrowed shares and a different kind of account, and the loss has no limit when a stock jumps.

**A good lesson from another thread** ([weekly system since 1995](https://www.reddit.com/r/swingtrading/comments/1yh7c9o/i_backtested_a_slow_weekly_swing_system_on_large/)):
it claimed 15.9% a year against 10.8% for SPY. A reader pointed out that it only used companies that are big today. Tested again with the companies
that were really in the index at the time, 2017 to 2026, it made 8.1% against 14.1%. Old tests must include the companies that failed.

**The practical idea** came from a thread about tools: pay for one month of price history, download what you need, then cancel (idea 14).

## 2026-12-25: does a breakout mean anything?

**Source:** fifteen Reddit threads; four brought numbers. The numbers are the readers' own; we have not repeated them.

| Tested | Result |
|---|---|
| [Opening-range breakouts on 30 US stocks](https://www.reddit.com/r/Daytrading/comments/1wyj2tn/), 2024 to June 2026, 5,830 signals | +0.05% each before costs, gone after costs. Similar stocks that had not broken out did almost as well |
| [Breaking yesterday's high, 30 futures since 2010](https://www.reddit.com/r/Trading/comments/1wz5qhv/) | "70% of days close higher" sounds great. Measured from the breakout itself, it adds almost nothing over a random entry |
| [About 70 popular chart ideas and 10 full systems, up to 20 years](https://www.reddit.com/r/Daytrading/comments/1ys3ld7/) | About zero after costs. All 10 systems did worse than random entries |
| [Bitcoin breakouts bought with a waiting limit order](https://www.reddit.com/r/algotrading/comments/1ypk0qm/) | The order filled mostly on the breakouts that failed. The ones that ran away never came back to it |

**What it means for us:**

- It agrees with our own opening-range result: no reliable edge.
- None of them tested small stocks jumping before the open, so they don't settle that one. They do make our
  [random-entry test](RANDOM-ENTRY-TEST.md) the most important check: if random buying does as well, the signal adds nothing.
- Our small-cap order pays up to 0.5% above the signal price, so it doesn't wait for the price to come back. But a stock that runs away faster is still
  missed. Idea 13 now counts those too.
- A [small-stock trader](https://www.reddit.com/r/Daytrading/comments/txaeua/) reports his stop selling more than 15 cents too low on a stock of about 6 dollars. So
  the 2 and 5 cents in idea 13 are not exaggerated.

**Verdict: no new idea, no rule change.**

## 2026-12-25: how do you know a strategy has stopped working?

**Source:** twelve Reddit threads, mostly opinions. The best advice came from
[this one](https://www.reddit.com/r/Trading/comments/1v8ao3w/when_a_strategy_stops_working_how_do_you_tell_its/) and
[this one](https://www.reddit.com/r/Trading/comments/1y6vpy9/how_do_you_tell_a_strategy_has_stopped_working/): **write down what will make you stop before
you start**, because in a losing run every rule looks negotiable. Common marks: a loss of 1.5 times the worst one in testing, a change in how often
it trades, and costs higher than planned.

**Checked against our own plans, three things don't fit:**

| What we have | The problem |
|---|---|
| The options scorecard needs 30 closed spreads, and the roadmap expects its verdict in March 2027 | Since 23 December only one spread is open at a time, and each lasts up to about 3 weeks. That makes roughly 15 to 20 a year, so **30 take well over a year** |
| Small caps stop for good at a fixed loss | Written when a larger account was planned. The account is now much smaller, so **the stop is the whole account** |
| Small caps are judged after 4 to 6 weeks | Good for finding out that something is broken, too short to prove a profit. A small real edge needs several hundred trades to show (our own estimate) |

Paper trading already has pass marks. What is missing is the same for real money: idea 16.

## 2026-12-27: PnL Enforcer, a tool that stops a trader at his own limits

**Source:** [DBCodez/pnl-enforcer-beta](https://github.com/DBCodez/pnl-enforcer-beta), read and not run. A Windows app for Schwab and Webull that watches a person's day trading
and closes everything at limits set beforehand. It doesn't work with our brokers, and we copy no code: it is a beta in one file of about 110,000 lines. **Four of its ideas fit us: 17 to 20.**

**Why 17 comes first:** on 26 December the Mac mini went to sleep, up to 25 minutes at a time, and nobody was told. We found it by counting downloaded files. A sleeping bot can't
report that it sleeps. The Mac no longer sleeps by itself since that evening, but a power cut or a lost connection looks just as quiet.

**We already have:** limits for the day and the week, a maximum number of trades, fixed hours, selling only the bot's own shares, and checking that everything is really sold.

## 2026-12-27: a gold bot with only green days

**Source:** [a Reddit thread](https://www.reddit.com/r/Daytrading/comments/1yrzdhs/thats_it_for_this_month_and_this_year/), 43 of its 55 comments. The numbers are the
author's own; we have not repeated them.

The bot buys more each time gold moves against it, 1.6 times as much, up to 10 times. The results he showed were made without a hard stop.

| What it looks like | What is behind it |
|---|---|
| Every day of December green, +2,201 | Those are cents: about USD 22 on a USD 300 account |
| Worst fall 2.8%, counted on closed trades | **53% with the open trades included** |
| "Consistent" | On a normal account instead of a cent account, 20 of his 22 simulated runs ended with the account closed out |

**What it means for us:** a fall counted on closed trades only can hide the real danger. Our options scorecard counts it that way too. The danger is much
smaller here: every spread has a fixed largest loss, one is open at a time, and the weekly limit counts open losses. But a spread that was deep
in the red and came back leaves no trace in the scorecard: idea 21.

## 2026-12-28: how much of a profit is left after costs?

**Source:** [12 textbook strategies on 3 markets](https://www.reddit.com/r/Daytrading/comments/1xwckrx/i_tested_12_popular_strategies_with_real_trading/), 2021 to November 2026,
53,040 trades, 20 of its 27 comments. The numbers are the author's own; we have not repeated them.

| Tested | Result |
|---|---|
| 36 tests, before costs | 16 made money |
| The same tests after spread, fees and slippage | 9 made money |
| Costs per trade on bitcoin, as a share of the risk | 29% on 15-minute charts, 10% on 1 hour, 4% on 4 hours |
| The golden cross on bitcoin against random entries | Better than only 77% of the random runs |

**What it means for us:** we already count fees, compare with random entries and show worse fills. One thing is missing. **Paper trades are much bigger than real
ones would be**, and IBKR charges at least USD 1 per order. On a small trade that minimum takes a much larger share of the risk. So 100 paper trades could
show a small profit that isn't there at the real size: idea 22.

**Also on 28 December:** [a bot's first nine months with real money](https://www.reddit.com/r/Daytrading/comments/1nkzczm/9_month_real_algo_trading_results_ama/). Its results were only in a picture we don't have.
The way of working is the useful part: start small, compare every month with the backtest **of the same month**, and add money in planned steps only while the two agree.
We compare every day already, but our [stop rules](STOP-RULES.md) only say when to stop, not when more money may go in: idea 23.

**From two more posts on 28 December,** two questions for our own trades, both from experience and without any figures:

- [A stop based on the stock's normal swing](https://www.reddit.com/r/Daytrading/comments/1tzkx4f/the_rule_that_changed_my_trading/): if the sensible stop is too far away, the author waits
  for a better entry. Our bot buys anyway and moves the stop up to 6% below the entry. On a wild stock that may be ordinary back-and-forth.
- [A small-stock trader's rules](https://www.reddit.com/r/Daytrading/comments/k7fasn/my_trading_rules/): be extra careful when more shares have changed hands in a day than are free to trade.

Our saved trades and prices can answer both later, without a change to the bot: idea 24.

**What if the stop itself disappears?** [One IBKR user](https://www.reddit.com/r/interactivebrokers/comments/1wy34kz/ibkrs_extendedhours_price_collar_can_silently/) lost his: his bot kept
moving a stop-limit order outside normal hours, IBKR refused one change because of the price (code 202), and the whole order was cancelled. A reader doubts that IBKR was at fault. That
exact case can't happen to us: our stop is a plain one, works in normal hours only, and is never moved. But a stop can also go for reasons we don't know. Checked against our code: a
refused stop gives a message at once, and a check every 5 minutes sends `ALERT NO STOP` when one is missing. But then the bot only waits, and the shares have no stop until it sells
before the close. We haven't seen this happen. On paper that is acceptable; with real money it isn't: idea 25.

## 2026-12-29: selling same-day options, and trading inside the price gap

**Source:** five Reddit threads, read in part (22 to 151 comments each). The numbers are the readers' own; we have not repeated them.

**Selling same-day options** ([thread](https://www.reddit.com/r/options/comments/1yh8ney/)). The author sells an at-the-money option on QQQ, follows a moving average and
switches sides when the price crosses it. A few weeks went very well. Then readers tested it:

| Tested by a reader | Result |
|---|---|
| His rule on QQQ since 2022, with real buying and selling prices | A profit before costs, about zero after them |
| His rule on the S&P 500 index, 6 years, nearly 20,000 trades | About zero before costs, a loss after them |
| Same-day spreads on the S&P 500 index, 600 days, held to the close. **The closest to ours** | 85% to 94% won, but only 0.1% to 0.4% of the money set aside per trade. Two of five years flat or negative |

So our same-day strategy stays off, as decided on 24 December.

**Trading inside the price gap** ([thread](https://www.reddit.com/r/Daytrading/comments/1yjzhjh/)). Buy an option just above the bid, sell just below the ask, many times a day. The
author reports USD 141 a day per account of 2,000 dollars. That is 62 "account-days" on 8 accounts, many of them on the same days, and he sells the app. **Not adopted:**

- Tiger's minimum fee is about USD 6 to buy and sell one contract, so a trade must gain about 6 cents a share before it earns anything.
- Paper can't show whether such orders would fill, or fill mostly when the price is about to turn against us.
- He warns that many small orders can get an account flagged, and that his own profit is shrinking.

Worth another look only with much lower fees and real fill data.

**Also on 29 December: [the same author again](https://www.reddit.com/r/ai_trading/comments/1yw54i5/)**, with 19 of its 27 comments. His bot made USD 312 per account in one day, against 170 before. That is one
day, with bigger trades and several changes at once, so he can't tell what helped. His 147 account-days are 28 trading days, and only closed trades count. He earns about USD 2 per round trip after his fees; with Tiger's
minimum fee of about USD 6 per round trip the same trades would lose money. Still not adopted. His
[ten prompts for turning rules into a bot](https://claude.ai/artifact/Sj8vo75pfuM6jVHMq2numS) are a good checklist. We do nearly all of it already; one thing is missing: idea 26.

**The other three:** one seller of weekly puts and calls on SPY made 17.5% in a year in which the S&P 500 made 21.2%
([thread](https://www.reddit.com/r/Optionswheel/comments/1uhanuk/)). [Another reader](https://www.reddit.com/r/options/comments/1xs0cmo/) counts weeks instead of trades, because
trades that expire in the same week are really one bet: his 158 trades were 9 weeks. Our options tests already need a number of weeks too. The
[last one](https://www.reddit.com/r/optionstrading/comments/1ygungt/) had opinions only.

**Verdict: no rule change. One idea parked, a document only: 26.**

## Feature list

Idea 17 is at the top because it came first; it is built.

| # | Idea | Why | Changes trades? | Work | Suggested time |
|---|---|---|---|---|---|
| 17 | **Someone outside the Mac who notices silence.** The bot says "I'm here" to an outside service every few minutes. If that stops, the service warns the owner by Telegram and e-mail. The owner chose [Healthchecks.io](https://healthchecks.io) (free) | A bot that sleeps, or has no power or internet, can't warn anybody | No. It sends "I'm here" and nothing else: no price, position, balance or key | Small | **Built** on 27 December 2026: [IM-HERE.md](IM-HERE.md) |
| 1 | **Premium against result** in the Friday message: premium collected, fees, what was really kept | Premium looks like income even while the account is losing | No, message only | Small | January |
| 2 | **Was the premium worth it?** Save the price swing the option expected at entry, then the swing that really happened | Selling options only pays if the expected swing is usually bigger than the real one. This measures it on our own trades, and shows whether calm markets are worse for us too | No, log only | Medium | ✅ **Built 26 Dec 2026** ([PREMIUM-STUDY.md](PREMIUM-STUDY.md)): log only, verdict after about nine months |
| 3 | **Clear message on early assignment**: "you were given shares", with what to do | See the note below | No, message only | Small | Before real money |
| 4 | **Compare with the put-selling index**, beside "just holding SPY" | A fairer yardstick than SPY alone | No, message only | Small, if we find a free source for the index | After 10 counted trades |
| 5 | **One limit across everything**: SPY, QQQ and IWM usually fall together, so three spreads are close to one big bet | Not needed while one monthly spread is open at a time | Yes, it can only block a trade | Medium | Before that limit is ever raised |
| 6 | **Two more honesty checks in every backtest**: does the opposite trade do just as well, and does the result survive a small change to one rule? | Both exposed the weak spots in the gold trade. We already have results by year, luck checks and a random-entry test | No, report only | Medium | With the next backtest |
| 7 | **Our exact spread rules through the bad years** (2008, 2020, 2022), with option prices worked out from the VIX | We have no old option prices, and our paper test may not meet a crash. Shows how bad a bad year could get | No, report only | Large | After the exit study has some data |
| 8 | **One test of the hourly dip rule on 2005 to 2013**, years the post did not use, 2008 included | The best-tested idea found on Reddit so far, on years that can still prove it wrong | No, report only | Medium, if IBKR has hourly prices that far back | When there is time |
| 9 | **Lower the options fees**: compare what the same spread costs at other brokers, and what width the fees need | At about USD 12 a round trip, fees may be bigger than the whole expected profit | No, a comparison on paper first | Small | ✅ **Done 25 Dec 2026** ([OPTIONS-FEES.md](OPTIONS-FEES.md)): cheaper brokers exist, but fees alone don't make it pay |
| 10 | **Say so when the gateway has lost IBKR**, show it in `/status`, and ignore price bars with a zero in them | Today `/status` can say "connected" while IBKR is out of reach | It can only block a buy | Small to medium | ✅ **Built 25 Dec 2026** ([RECOVERY.md](RECOVERY.md#when-the-gateway-loses-ibkr)) |
| 11 | **Lock the gateway image** to its exact contents, and give it more memory | The gateway holds the IBKR login, so its contents must never change unnoticed | No | Small | Before real money |
| 12 | **A tiny real-money step**: one share per trade, to measure real fills against paper | Paper can't show real fills. Several readers did exactly this | Yes, real orders: the owner's decision, after the go-live checklist | Medium | After a strategy has passed on paper |
| 13 | **Show small-cap results with worse fills**: the same trades with stops selling 2 and 5 cents lower, the average profit beside the average cost, and what the stocks did that we tried to buy but missed | Paper fills look too good on small, fast stocks | No, report only | Small | ✅ **Built 26 Dec 2026** ([WORSE-FILLS.md](WORSE-FILLS.md)): report only, says nothing before 100 closed trades |
| 14 | **Test the small-cap rules on past years**, including companies that no longer exist. Free prices first, one paid month only after a pass | We have no old small-cap prices, so our verdict rests on a few weeks of paper. This could show within days whether the rules ever worked | No, report only | Medium to large. Free for stage 1, USD 29 for stage 2 | 🔨 **Under way** ([SMALLCAP-HISTORY-TEST.md](SMALLCAP-HISTORY-TEST.md)): pass marks fixed, free prices downloading since 26 Dec 2026, code check built. Nothing bought, no result yet |
| 15 | **How do our own scanned stocks behave?** A weekly line: how many closed below the open, and when the day's high came | Checks the table above on our own data | No, message only | Small | After 4 weeks of saved history |
| 16 | **Written stop rules for real money**, one page per strategy: when to halve the size, when to go back to paper, when to end it. Fix the three points above at the same time | Decided calmly, before any money is at risk | No new trades. Later the bot can enforce it, which only blocks trades | Small to write, medium to enforce | ✅ **Agreed 26 Dec 2026** ([STOP-RULES.md](STOP-RULES.md)); not enforced by the bots yet |
| 18 | **A stop that `/resume` can't undo at once.** With real money, a pause after a loss lasts until a fixed time | Limits are set with a clear head and tempt us to change them during a loss. Today `/resume` works after any pause | It can only block trades | Small | Before real money |
| 19 | **Money moved in or out is not profit or loss** | The [stop rules](STOP-RULES.md) count from the start of the account. A deposit would hide a loss, a withdrawal would look like one | No. It keeps idea 16 correct once the bot enforces it | Small to medium | Together with enforcing idea 16 |
| 20 | **Say so when a stock we hold seems halted**: "ABC has stopped trading, your stop is waiting", and again when it trades | Small caps halt often, and a stop can fill far below its price afterwards. Today the bot only writes likely halts in a log | No, message only | Small to medium | Before real money |
| 21 | **Show the worst open loss in the Friday scorecard**, beside the fall counted on closed trades | A spread can be deep in the red and recover, and today the scorecard doesn't show it | No, message only. The scorecard's pass marks stay as they are | Small: the exit study already saves the worst price of each spread | When the options scorecard is next worked on |
| 22 | **Small-cap results at the real size** (built December 2026: a weekly report of its own, off until you set your amounts). It works out the same trades at the risk per trade planned for real money, with IBKR's minimum fee. A profit at that size becomes one more condition in the [stop rules](STOP-RULES.md) before real money | The minimum fee weighs much more on a small trade, so a profit on paper may be gone at the real size | No, report only. The extra condition can only make passing harder | Small | Soon: the method must be fixed before there are many trades |
| 23 | **Written rules for adding money**, beside the stop rules: the earliest date, how many real trades, how close real fills must be to paper, how big one step may be, and never after a loss. Results far **better** than the test are no reason to add either: the test then no longer describes what is happening | Without them, the first good weeks decide how much goes in, and that is when people add too much | No. Only a page, with the owner's numbers | Small to write | Before real money |
| 24 | **Two questions for the finished small-cap trades.** (1) Did trades whose stop was cut to 6% do worse than the rest? (2) Did stocks that had already traded more shares than the company has, before we bought, do worse? | Both may be weak spots, and the saved data can show it | No, report only. An answer is a clue to test on new data, never a rule straight away | Small to medium | After 100 closed trades, and after the two registered tests are judged |
| 25 | **Protect the shares when their stop is gone.** After `ALERT NO STOP` the bot places a new stop or sells, instead of only saying so | At night in India, or while the owner travels, nobody may read the message in time | Yes, it sends a real order, only to protect or sell shares the bot already holds. It never buys | Medium | Before real money |
| 26 | **A numbered list of all trading rules**, each with the code that follows it and the test that proves it | The rules are spread over several guides, so nobody can check on one page that every rule is built and tested, or that the code does nothing extra | No, a document only | Medium | Before real money |

**Note on 17.** The private address is a secret: whoever has it can fake "I'm here". It goes into `secrets/`, never into a log or a repository. Alerts only around trading hours, so an
evening without internet wakes nobody. If the service itself is down, a silence can be missed: the stop-loss at IBKR stays the real protection.

**Note on 6.** The small changes are fixed before the run and only show whether a result is fragile. The best one is never picked.

**Note on 7.** The prices would be estimates, so the result is a range for the losses, never proof of a profit. Real old option prices
would be better: first look at what they cost, or whether a testing website can run our exact rules without any account of ours.

**Note on 8.** One rule, exactly as posted, with the pass mark written down first. If it fails, it is dropped.

**Note on 14.** The rules exactly as they are, with the pass marks written down first. The seller's terms don't allow keeping the paid years after
the paid month, only our results. The paper test and the two registered tests carry on unchanged.

**Note on 24.** Only these two questions: the more we ask, the likelier one looks good by luck. What counts as "worse", and how many trades each group needs, is written
down before anyone looks. With too few trades the answer is "can't tell". The share counts come from company filings: all shares issued, not only those free
to trade, and sometimes months old, so the second question gets a rough answer.

**Note on 25.** The danger is selling twice, which would leave the account short. So the bot must first be sure that the old stop is really gone and that no sale is on its way,
the same care as with the [sale before the close](RECOVERY.md). A new stop or a sale, and how long to wait first, is the owner's choice, written down before any code.
The message about a cancelled stop should then come at once, with IBKR's reason. Today the reason is only in the log.

**Note on 15.** It describes the stocks, never how the bot's trades would have ended. That would spoil the two registered tests.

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
| Raising the day's stop as profit grows, or pausing after some losses in a row (PnL Enforcer) | Both change how the strategy trades. They would need a test of their own, and the registered tests must not change |
| Buying more as the price falls (grid, martingale) | Many small wins, then one loss that can take the account. Our bots never add to a losing trade |
| Buying and selling options inside the price gap, many times a day | Fees per order are too high for it, paper can't show the real fills, and brokers may flag it |
| Selling at-the-money options that expire the same day | About zero after costs in two readers' tests, and with no insurance put the loss has no limit |
| Screen locks, sirens and spoken warnings (PnL Enforcer) | Made for people who click the orders themselves |

## How an idea moves on

1. The owner says yes to one item.
2. If it can change a trade, its test and pass marks are written down **before** any code.
3. It is built on a branch, with tests, and merged only after a second yes.
