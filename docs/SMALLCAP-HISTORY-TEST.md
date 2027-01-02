# Small-cap history test: did the rules ever work? (registered, not run)

**Amended on 29 December 2026, before the first result: how orders are filled ([amendment 1](STUDY-AMENDMENT-1.md)). [Amendment 2](STUDY-AMENDMENT-2.md) of 30 December settles open points of the runner. [Amendment 3](STUDY-AMENDMENT-3.md) of 2 January 2027 names six symbols without minutes that aren't company shares. The text below is the original registration, unchanged. Its pass marks stand.**

**Written on 26 December 2026, before any old price was seen or any code was written.** The free account exists since that day; no price is downloaded before this plan
is merged. Idea 14 from the [ideas list](IDEAS.md). Nothing in the bot changes for this test.

What was already known: one paper trade (a loss of about 60) and three days of virtual trades in December 2026. Those days are not in this result.

## The question

Our small-cap verdict would rest on a few months of paper. **Would the same rules have made money after costs in earlier years?**

## The three periods

| Period | Months | Used for | Cost |
|---|---|---|---|
| **Code check** | October to December 2026 | Finding mistakes in the code. **Never in a result** | Free |
| **Stage 1** | From the first whole month the free plan still gives, up to 30 September 2026: about 20 months | One verdict | Free |
| **Stage 2** | The 36 whole months right before stage 1 | One verdict | One paid month, only after a pass and the owner's yes |

- The free plan reaches back two years from today, so the start moves on every month. **The oldest months are downloaded first.** The exact first month is written
  here before the code runs on it.
- If the paid plan no longer reaches all 36 months, stage 2 uses what is left, but at least 30. Below that there is no stage 2.
- **Stage 1 fails or gives no verdict: stop. Nothing is bought.** Stage 2 never repairs a failed stage 1.
- **The same rules and the same code in both stages.** The code version is written here before stage 1 runs.

## The rules under test

Exactly the bot's small-cap rules and settings of 26 December 2026 ([SMALLCAP.md](SMALLCAP.md)). No other setting is tried, before or after.

- Up 20% or more, 500,000 shares before the open, price 2 to 20, first 1-minute close above the premarket high between 09:31 and 10:30, no chasing.
- Limit 0.5% above, 5 minutes to fill, stop at most 6% away, target twice the risk, sold at 15:50 (12:50 on half days).
- **Judged the way the bot trades:** one position at a time, one order per stock a day, 10 trades and 20 orders a day at most, USD 60 risk, USD 3,000 a position, the daily
  stop of USD 120 and the weekly limit of USD 160 (no more trades that week).
- Each day starts with a small fixed amount of settled cash. Profits aren't added, so late years don't count more than early ones.
- Fills and costs are the backtester's: the stop counts if one minute touches both, a stop that opens lower sells at that lower price, 0.05% extra on stops, IBKR's fees.
- **Worse fills:** the same trades again with every stop 2 and 5 cents lower, as in [WORSE-FILLS.md](WORSE-FILLS.md).

Every scanned stock on its own, without the daily limits, is shown too, for information. It never decides.

### Before the open means 04:00 to 09:30, in every year

Since **6 December 2026** US stocks also trade at night, from 21:00 to 04:00 New York ([Nasdaq](https://www.nasdaq.com/press-release/us-stock-trading-now-runs-23-hours-day-five-days-week-2026-12-07),
[Massive](https://massive.com/blog/us-equities-move-to-23-5-trading)). Earlier years have no such exchange session. So that every year is measured the same way:

- **The premarket high and the premarket volume count only minutes from 04:00 to 09:30.** Night minutes are thrown away, whatever the year.
- "Traded since 04:00" is used for the scan too. Yesterday's close is the regular close of 16:00 (13:00 on half days), which didn't change.
- Massive's daily volume now covers all 23 hours. It is used only to skip stocks for the download, where too high a number does no harm.
- Massive's daily bars now start at 21:00 the evening before, and a date in a question means 21:00 to 20:00. So minutes are always asked for with exact start and end times, never with a date alone.

Both stages end before the change. Only December in the code check is affected.

## Pass marks

R is the result divided by the risk taken. "Cautious end" means: 95% of 10,000 resamples of whole weeks (fixed seed) are better.

| | Stage 1 | Stage 2 |
|---|---|---|
| Closed trades, at least | **150**, on 100 different days | **250**, on 150 different days |
| Total after fees, as recorded | above zero | above zero |
| Total with stops 2 cents lower | above zero | above zero |
| Total with stops 5 cents lower | above zero | above zero |
| Average R with stops 2 cents lower, at the cautious end | above zero | above zero |
| Total as recorded, without its 3 best days | above zero | above zero |
| The three blocks of 12 months, with stops 2 cents lower | | at least 2 of 3 above zero |

**All of them must hold.** Too few trades is "no verdict" and counts as not passed. If stage 2 has only 30 to 35 months, its blocks are three equal parts.

**Every calendar year is shown separately**, in both stages, also after a fail: trades, wins, total and average R, each as recorded and with 2 and 5 cents. A year with only some
months is marked so. In stage 1 the years are shown but don't decide, because there are only two and both are incomplete.

### How often would these marks be wrong?

Simulated with made-up trades (mostly +1.95 or -1 R, 2 cents = 0.10 R on a stop), not a forecast:

| True average per trade, as recorded | Passes stage 1 | Passes stage 2 | Passes both |
|---|---|---|---|
| 0 | 1% | under 1% | almost never |
| 0.1 R | 16% | 21% | 3% |
| 0.2 R | 64% | 81% | 52% |
| 0.3 R | 94% | 99% | 94% |

That is with 300 and 500 trades. With only 160 and 260, a real 0.2 R passes both in about 25% of cases. So **a fail means "not shown", not "proven useless"**, and a small real profit can be missed.
Real trades come in good and bad spells, so real life is rougher.

## What a result means

| Result | What happens |
|---|---|
| Stage 1 fails or gives no verdict | Stop, buy nothing, write down the result. The paper test runs on unchanged, but our expectations drop |
| Stage 1 passes | The owner decides whether to pay for stage 2 |
| Stage 2 fails | The old years don't support the rules. The advice is no real money on this signal |
| Both pass | One more good sign. **The [stop rules](STOP-RULES.md) stay as they are**: 100 paper trades, worse fills and the random-entry test are still needed |

**Judged once each.** If a mistake in the code is found after a verdict, it may be fixed and run again only if the mistake can be shown without looking at profit. Both results are then written down.

## Choosing the stocks without knowing the future

For each day the program goes through the morning like the bot does:

1. At 09:31, 09:36, 09:41, 09:46, 09:51 and 09:56 New York, 15 seconds past the minute, it looks at every US share. No scan while an order waits or shares are held, as live.
2. **Only finished minutes count.** At 09:31:15 that is everything up to the end of the 09:30 bar.
3. Kept: listed on NASDAQ, NYSE or ARCA **that day**, ordinary shares **that day**, last price 2 to 20, more than 500,000 shares traded since 04:00, company worth less than 2 billion.
4. Sorted by the rise from yesterday's close to **the price at that minute**. The first 5 are watched until the next scan. A stock that drops out is no longer watched.

**The day's final gain is never used to pick a stock.** To save downloads, minutes are fetched only for stocks whose highest price that day was at least 10% above yesterday's close and that traded 500,000
shares or more. That uses the end of the day, but only to skip stocks that could never pass: a signal needs a rise of 20% and 500,000 shares. To keep it honest, a stock must also be up 10% at
the moment of a scan to be watched. In the code check, one
whole month (November 2026) is run without the 10% shortcut: the picks must be the same.

**Share splits:** all prices are used as they were on that day. On the morning of a split, yesterday's close is converted with the split ratio, which was public by then. Otherwise a 1-for-10 merger of
shares would look like a rise of 900%.

## Company size and share type, as they were that day

| | Where from | Known problem | How it could bend the result |
|---|---|---|---|
| **Share type and exchange** | Massive's [ticker details](https://massive.com/docs/rest/stocks/tickers/ticker-overview.md) for that date | Fields can be empty for older dates | Unknown types are kept, as the bot does. A few funds could slip in. They are counted and listed |
| **Number of shares** | Company filings at the US regulator (SEC), free: the newest one **already published** before that day. Whether this works for enough companies is seen in the code check; the share with an unknown size is reported | Weeks or months old. Many foreign companies don't file it this way | Size can be too low after new shares were sold, or badly wrong right after a merger of shares, unless converted with the split ratio |
| **Company size** | That number x the price at the scan | Massive also gives a size, but matches it to the **end of the reporting period**, not to the day it was published. That is knowledge from the future, so it isn't used | |

**Unknown size: the stock is kept and marked.** Dropping it would remove mostly small foreign companies, which often do badly, and make the result look better. IBKR may drop them: we don't know. The result is
also shown without the marked stocks, for information. The effect should be small: a stock under 20 dollars needs more than 100 million shares to be worth 2 billion.

## How this differs from IBKR's real scanner

| Difference | Direction |
|---|---|
| IBKR ranks at the second of the scan, we rank on the last finished minute | Either way: some picks differ |
| We don't know exactly which trades IBKR counts in its volume and its gain (odd lots, opening auction, late reports) | Either way |
| IBKR returns 20 rows and drops funds afterwards; foreign and other listings also take rows. We filter first | We may watch a stock the bot wouldn't have seen |
| IBKR's own company size and share type can differ from ours | Either way |
| We need +10% at the scan. IBKR may list a stock below that on a quiet morning, and it may reach 20% later | We miss a few |
| A restart or a slow answer shifts the bot's real scan times | Either way |
| IBKR's price bars and Massive's can differ by a cent or in volume | A signal close to a limit may appear or vanish |
| Since 6 December 2026 IBKR's scanner may count the night session in its volume and gain. The bot's own premarket starts at 04:00 like ours (corrected on 26 December 2026; before that at midnight) | Only our December check |
| Trading halts show only as missing minutes | Real losses can be bigger than shown |
| The bot's order may not fill although the minute's low reached the limit | Our result is a little too good |

**How big are they?** Our own scans have been saved since 21 December 2026, inside the code check. That is what the check is for.

## The code check comes first

On October to December 2026 only. **It prints no profit, no loss and no win rate**, so nobody can tune on it. Stage 1 may run only if all of these hold:

- At least **80%** of the stocks the bot really watched (from the saved scans, first full day 22 December) are found
  by the program, run at the scan's real time, over at least 5 days. Every miss is listed with its reason.
- Both sides cut to 04:00 to 20:00. For stocks where we have both, at least **95%** of the regular-hours minute closes are within 1 cent of IBKR's, and the shares traded before the open differ by less than 10% for 9 stocks of 10.
- Given the same minutes from 04:00 on, the program and the bot's own replay produce the same signal, entry, stop, target and exit, trade by trade.
- November 2026 gives the same picks with and without the 10% shortcut.
- Vanished companies are there: at least 20 stocks that were delisted in the free two years have minute prices up to their last day. This looks at whether prices exist, not at results.

If one fails: stop, find out why, tell the owner. These limits don't move either.

### How the check counts

Written on 26 December 2026, before the check was built and before any minute price was downloaded.

- **Found:** counted per stock and day, from 22 December on. A stock the bot watched is found if the program, run at a scan time at which the bot watched it, has it in its first 5 at least once that day.
  How often it is there at every one of those times is shown for information.
- **Same prices:** all stocks and days from 22 December on for which both sides have minutes. Closes are compared minute by minute where both have one, from 09:30 to the close. Minutes only one side has are
  counted and shown. The difference in shares traded before the open is measured against the bot's number.
- **Same trades:** the program's own walk through the day against the bot's replay, with the same fixed list: each stock the program or the bot watched, alone, and the bot's whole list of a day together. At least 10 orders
  must have been compared, all equal. A difference is shown by the name of what differs, without numbers.
- **Same picks:** all six scans of every day in November 2026. All must be the same.
- **Vanished companies:** ordinary shares on Massive's list of delisted stocks. The last minute must be on the last day the stock is in the daily tables.
- **Splits:** the 10 largest splits from October to December 2026 of stocks that traded on both days. On each morning the open must be nearer to the converted close than to the unconverted one. All 10.
- **Not complete, no verdict:** a missing file, a missing type or an unfinished December gives "not yet", never a pass.
- **Kinds of shares:** Massive's CS and OS count as ordinary shares, like IBKR's COMMON, the only type the bot takes. Depositary receipts (ADRC) don't. IBKR also drops real-estate trusts, which Massive calls CS: a known
  difference. Without an exchange for the exact day, the month's list decides; without any, the stock is dropped, because the bot needs one.
- **Scans:** like the live bot, a scan runs when 290 seconds have passed since the last one, up to 10:00, and not while an order waits or shares are held. On a day without orders that is the six times above.

**A weakness known now:** until its real-time prices worked (first real-time session: 24 December), the bot ran on prices about 15 minutes old. IBKR's scanner may have been late too, so 22 and 23 December may
be missed for that reason. The 80% stays; such misses are listed with their reason like all others.

## Where the prices come from

**Massive (was Polygon), free plan first.** Checked on 26 December 2026:

- [Two years of 1-minute prices](https://massive.com/docs/rest/stocks/aggregates/custom-bars.md), before the open included, and unadjusted prices on request. 5 requests a minute, so the download takes days.
- [Vanished companies stay in](https://massive.com/knowledge-base/article/what-does-polygon-do-with-delisted-tickers). A ticker can be reused by another company, so company and date are always checked together.
- Stage 1 uses the [REST interface](https://massive.com/docs/rest/quickstart). The free plan has no flat files.
- Stage 2 would be one month of Stocks Starter, 5 years back, USD 29 on that day, with [flat files](https://massive.com/docs/flat-files/quickstart): one file per day with every stock, never adjusted for splits.

### The free download, step by step

The program is described in [PRICE-DOWNLOAD.md](PRICE-DOWNLOAD.md). What it does more exactly than the table below, decided on 26 December 2026 before any price was downloaded:

- Funds, notes, warrants, rights, units and preferred shares are skipped by the month's list. An unknown type is kept.
- A stock without a known earlier close is kept. A company that vanished during a month is still in that month's list, which is made on its first trading day.
- The first month must also have the trading day before it, for yesterday's close.
- Splits are asked once a month, about 24 requests instead of 10.
- December 2026 is asked for only when it is over. Step 6 comes with the test program, which knows what is watched.

| Step | What is asked | Requests, estimated |
|---|---|---|
| 1 | One table a day with every stock's open, high, low, close and volume (`grouped daily`, `adjusted=false`) | about 490 |
| 2 | All share splits of the period, up to 5,000 a page | under 10 |
| 3 | A list of all stocks once a month, with type and exchange, **as of a day in that month**, so stocks that vanished later are in it | about 300 |
| 4 | Minutes for each stock that could pass on some day of a month: **one request per stock and month**, `adjusted=false` | 8,000 to 16,000 |
| 5 | November 2026 without the 10% shortcut | 2,000 to 2,500 |
| 6 | Type and exchange on the exact day, only for stocks the test watches | 2,000 to 4,000 |
| | **All together** | **about 13,000 to 23,000** |

**At one request every 13 seconds that is 6,600 a day, so about 2 to 4 days of running.** The weak spot is step 4: how many small stocks move that much is a guess. Steps 1 to 3 take about 3 hours, and then the
program prints the exact number and **waits for the owner's go** before it carries on. If it is more than 40,000, it stops and we talk.

**Staying under 5 a minute:** one request at a time, at least 13 seconds after the last one, so never more than 5 in any 60 seconds. Every next page and every repeat counts as a request. The time of the last request is saved, so
a restart can't cause a burst. Only one copy of the program can run. If Massive still says "too many" (429), it waits as long as told, or 60 seconds.

**Going on after a restart:**

- The list of work is a file. Each answer is written under another name first, checked, then renamed. So a file is either complete or not there.
- After a stop, a crash or a sleeping Mac, the same command goes on with what is missing. Nothing is asked twice.
- "Nothing traded" is saved as an answer of its own. A failure isn't: it is tried 5 times, then listed. **Stage 1 doesn't run while anything is missing.**
- The oldest month is downloaded first, because it is the first one the free plan drops.

**Unadjusted prices:** every price request says `adjusted=false`, since the default is adjusted. A test makes sure none goes out without it. As a check, 10 known splits must show the jump on the right morning.

**Companies that no longer trade:** the daily tables decide which stocks are looked at, and they list what traded *that day*. The monthly lists are asked for as of that month, not as of today. Stocks marked inactive today are counted
in the report. If the code check finds fewer than 20 of them, we stop.

**The key** goes into `secrets/massive_api_key.txt`, only when the code asks for it. That folder is never in Git. The key is sent in the request's header, never in the address, so it can't end up in a log.

**Not IBKR:** it has no prices for companies that stopped trading, and its old prices are changed for later share splits.

**Could Alpaca's free prices replace the paid month? Probably for the prices, not for everything.**

| | Alpaca, free |
|---|---|
| Vanished companies | Not promised in its documentation. Users have checked it: Silicon Valley Bank, First Republic, Bed Bath & Beyond and Twitter [are served under their old names](https://github.com/YashJoshi2109/QuantTrade-AI/pull/236), and [another project](https://github.com/nick-fournier/portfolio-lab/pull/14) found prices for over 4,000 vanished stocks. An [older forum thread](https://forum.alpaca.markets/t/are-alpaca-historical-tick-data-point-in-time/8493) mentions gaps |
| How far back | 2016, all US exchanges, once the prices are 15 minutes old |
| A list of vanished companies | **No.** The names must come from somewhere else, for example Massive's free list |
| Share type on that day | **No** |

So it is tested, not assumed. **After a stage 1 pass**, the same stocks and days are fetched from Alpaca. It replaces the paid month only if all of these hold:

- It has minutes for at least **99%** of the stock-days that stage 1 used, and for at least **98%** of those whose company has since vanished.
- At least 95% of the minute closes are within 1 cent, and at least **95%** of stage 1's trades come out the same.
- A list of vanished companies with their share type for the older 36 months is available for free, from Massive's list or the SEC.

If not, the owner decides about the USD 29. Either way stage 2 has the same months, rules and marks. More years at Alpaca are no reason to test more years.

## Keeping and deleting the prices

They stay on the owner's Mac, in a folder of their own **outside** this repository, `reports/` and everything the backup app copies: `~/google-ai/taihoro-prices`. A few GB. Never in Git, never published, never in a chat or shown to an
AI tool. The program refuses a folder inside a Git repository. Tests use made-up prices. Only our own results are written down.

Massive's [terms](https://massive.com/legal/market-data-terms-of-service), read on 26 December 2026 (section 8; our reading, not legal advice):

| Prices | How long |
|---|---|
| Free two years (stage 1) | While the free account is open. **Deleted within 30 days after it is closed** |
| Older years from a paid month (stage 2) | Back on the free plan, only what that plan covers may stay. The older years are outside its two years, so they are **deleted within 30 days** after the paid month ends |
| An automatic backup nobody uses, such as Time Machine | Until it is overwritten, 90 days at most. Better: leave the folder out of Time Machine |
| Our own results and code | May stay, as long as the prices can't be rebuilt from them. So no price lists in the results |

- Personal use only: the owner's own trading, not a business.
- We don't wait for the limit: the prices are deleted once the verdicts are written down and checked. The program gets a command that lists what would go, and deletes after a yes.
- The terms can change. They are read again before the first download and before paying.

## What stays untouched

The [exit test](SMALLCAP-EXIT-TEST.md) and the [random-entry test](RANDOM-ENTRY-TEST.md) keep their data, dates, versions and pass marks. They start on 24 December 2026; this test's results end on 30 September
2026, so no trade is in both. The code check does cover late December, but it prints no results, and only the bot's own rules are run. No other target and no random entry is tried on the old years. The paper test runs on unchanged.

## Known limits

- One-minute prices flatter fast small stocks. Real fills are likely worse than even the 5 cents.
- Rules made in December 2026 were inspired by what traders reported in recent years, so stage 1 isn't fully unseen. Stage 2's older years are cleaner.
- About 20 months are one kind of market. That is why stage 2 exists.
