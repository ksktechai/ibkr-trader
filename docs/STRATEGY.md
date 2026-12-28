# The trading strategy, in plain English

![The opening-range strategy on one page: four checks, a worked SOXL example, limits, and why it is parked](img/opening-range-strategy.png)


This page explains what the bot looks for, when it buys, when it sells and how much it risks, with a worked
example. The numbers come from `src/main/resources/application.yaml`; if you change a setting there, the
behaviour changes.

How the backtest tests these rules, and what it has found so far, on one page:

![How the backtest works and what it has told us: download, replay, fill fairly, score, challenge; four honesty checks; results and decisions so far](img/backtest-explained.png)

> **On paper now: the small-cap scanner ([SMALLCAP.md](SMALLCAP.md)), since 21 Dec 2026.** The opening-range setup
> below is unchanged and comes back with `TRADER_STRATEGY_KIND=orb` (or by removing that line from `.env`).

## Opening-range paper setup (21 Dec 2026)

The backtest found a better version, now running on **paper**. Where it differs from the worked example below:

| Setting | Worked example | Paper setup now |
|---|---|---|
| Symbols | SOXL, SOXS | SOXL, NVDA, AMD, MU, AVGO, TSM, ARM, SMCI, NBIS, PLTR, TSLA (SOXS backtest-only since 21 Dec) |
| Opening range | first 15 minutes (09:30-09:45) | first **5** minutes (09:30-09:35); signals from 09:35 |
| Target | 2 x risk | **none** in practice (50 x risk): hold until the stop or 15:50 |
| Max loss per trade | USD 15 | **USD 60** (about 1% of the paper account) |
| Max position | USD 600 | **USD 3,000** |
| Weekly loss limit | USD 40 | **USD 160** |

Everything else (gap, volume, breakout close, bracket orders, one trade a day, 15:50 close) is the same.
Backtest Dec 2025 - Dec 2026 with Tiered fees: 84 trades, +USD 873, worst drawdown USD 322, beat 98% of random
entries. One year only, in a rising market: not yet proven.

## The idea in one paragraph

Some mornings a stock or fund opens clearly higher than yesterday, and lots of people are trading it. When the
price then pushes above its first 15 minutes of trading, it often keeps going for a while, because buyers are in
control. The bot waits for exactly that moment, buys, puts a safety exit (stop) below and a profit exit (target)
above, and is always out of the market before the close. This is called an **opening range breakout**.

It only buys (never sells short). It holds for minutes to hours, never overnight.

## The rules

All times are New York time. The US market opens at 09:30 and closes at 16:00.

### 1. Is today worth watching? (checked at 09:45)

All four must be true:

| Check | Setting | Why |
|---|---|---|
| **Gap up**: today's open is at least 1% above yesterday's close | `min-gap-pct: 0.01` | Something happened overnight that people care about |
| **Above yesterday's high**: price is above yesterday's highest price | | It has broken out of yesterday's range |
| **Busy**: volume in the first 15 minutes is at least 1.5× the usual first-15-minute volume (14-day average) | `min-relative-volume: 1.5`, `volume-lookback-days: 14` | Real interest, not a drift on thin trading |
| **Opening range set**: the high and low of 09:30–09:45 are known | `opening-range-minutes: 15` | This is the line to break |

### 2. The signal (any 5-minute bar from 09:45 to 11:30)

A 5-minute bar **closes above the opening-range high**. Waiting for the close, not just a touch, avoids
buying a spike that falls straight back.

### 3. The order

- **Buy limit** = the breakout close + 0.1% (`entry-limit-buffer-pct`). The bot never chases above that price.
- **Stop** (safety exit) = the opening-range low. If the price falls back there, the breakout failed.
- **Target** (profit exit) = entry + 2 × the risk per share (`reward-to-risk: 2.0`), called "2R".
- All three go to IBKR together as one **bracket order**. The stop and target sit at IBKR, so they work even if
  the bot or your computer stops.
- If the buy has not filled by **11:30**, it is cancelled.

### 4. How many shares

The bot sizes each trade so that **hitting the stop loses at most USD 15 including fees**
(`max-loss-per-trade-usd`), and never spends more than **USD 600** on one position (`max-position-usd`).
Fees are IBKR Pro Fixed: USD 0.005 a share, minimum USD 1 per order.

### 5. Getting out

Whichever comes first:

- the **target** is hit: profit of about 2R;
- the **stop** is hit: loss of about USD 15;
- **15:50**: anything still open is sold at market (10 minutes before an early close on half days).

### 6. Limits that protect the account

- **One trade a day** (`max-trades-per-day: 1`). In a cash account, money from a sale takes a day to settle.
- **Weekly loss limit USD 40** (`weekly-loss-limit-usd`): after that the bot pauses itself until you `/resume`.
- **Settled cash only**, never margin.
- Only symbols marked `live: true`, on a US listing in USD.
- `/pause` in Telegram, or a `PAUSED` file, stops new trades at once.

## Worked example

SOXL on an imaginary Tuesday.

**Monday:** high 30.20, close 29.50. Usual first-15-minute volume: 150,000 shares.

**Tuesday 09:30:** opens at 30.10.

- Gap: (30.10 − 29.50) / 29.50 = **+2.0%**. Above 1%. ✓

**09:30–09:45** (the opening range): high **31.20**, low **30.40**, volume 300,000.

- Volume: 300,000 / 150,000 = **2.0×**. Above 1.5×. ✓
- Price above Monday's high of 30.20. ✓

**09:45–09:50 bar** closes at **31.21**, above the range high of 31.20. **Signal.**

**The order:**

| | Calculation | Price |
|---|---|---|
| Buy limit | 31.21 + 0.1% | **31.24** |
| Stop | opening-range low | **30.40** |
| Risk per share | 31.24 − 30.40 | 0.84 |
| Target | 31.24 + 2 × 0.84 | **32.92** |

**Shares:** each share risks 0.84, and fees are about USD 2 (USD 1 in, USD 1 out). The most that keeps the loss at
or under USD 15 is (15 − 2) / 0.84 = 15.5, so **15 shares**, costing 15 × 31.24 = **USD 468.60**
(under the USD 600 cap).

**Three ways it can end:**

| Outcome | Calculation | Result |
|---|---|---|
| Target hit at 32.92 | 15 × 1.68 − 2 fees | **+USD 23.20** |
| Stop hit at 30.40 | 15 × −0.84 − 2 fees | **−USD 14.60** (a little more with slippage) |
| Neither; sold at 15:50 at, say, 31.60 | 15 × 0.36 − 2 fees | **+USD 3.40** |

So a win at the target is worth about **1.6 losses**. The strategy makes money only if it wins often enough:
at least about 4 times in 10 (39% breaks even) if trades end at the target or the stop.

## What the backtest found (SOXL/SOXS, Dec 2025 – Dec 2026)

- **17 trades in a year**: the setup is rare, about one every three weeks.
- 41% wins; **−USD 14.47 after fees** (+USD 19.53 before fees, USD 34 in fees).
- **Only 1 of 17 trades reached the target.** Most drifted until 15:50 and were sold for a small gain or loss.
- **Conclusion: no proven edge yet.** It is not ready for real money. Paper trading is used to test the bot
  itself (orders, alerts, exits), not to make money.

A second exit style, **scale-out**, is available in the backtest only (live orders stay brackets): sell a third
at 0.75R, move the stop to the entry price once 1R is reached, then raise the stop under each 5-minute swing low.
On SOXL/SOXS it won more often but lost slightly more (−USD 16.60), because each extra sale costs another
USD 1 fee.

## Glossary

| Term | Meaning |
|---|---|
| **Gap** | The difference between yesterday's close and today's open |
| **Opening range** | The highest and lowest price in the first 15 minutes |
| **Breakout** | Price closing above the opening-range high |
| **R** | The risk per share: entry minus stop. "2R" means a profit of twice that |
| **Bracket order** | A buy with its stop and target attached, all held at IBKR |
| **Relative volume** | Today's volume divided by the usual volume for the same time of day |
| **Settled cash** | Money from sales that has finished the one-day settlement |
| **Slippage** | Getting a slightly worse price than planned, usually on stops and market orders |
| **Backtest** | Replaying past prices through the same rules to see what would have happened |

## Up and down markets: "down-day mode" (backtest only, 2026-12-22)

The opening-range strategy only buys, so a falling market is a bad day for it. Inverse ETFs rise when their
index falls: SOXS (3x inverse semiconductors) and SQQQ (3x inverse Nasdaq-100). Buying their breakout is a bet on a
falling market that still only buys.

Every backtest report now ends with an **Up and down markets** section (bracket exits). A day is "down" when QQQ
closed below its 20-day average the day before (`MarketTrend`, the same label the small-cap log uses). The rule was
fixed before looking at results, not tuned. Five variants, each with trades, win %, per trade, total, max drawdown
and totals by year:

| Variant | Trades |
|---|---|
| Normal stocks, every day | today's setup |
| Normal stocks, sit out down days | the "do nothing when it's falling" option |
| **Down-day mode** | normal stocks on up days, inverse ETFs on down days |
| Inverse ETFs on down days only | does the inverse side make money on its own? |
| Inverse ETFs every day | the control: is it the regime, or just the fund? |

Instruments marked `inverse: true` in `application.yaml` (SOXS, SQQQ) count as inverse. Both are `live: false`.
Down-day mode only earns a place if its total **and** most of its years beat "every day", with 30+ inverse trades.

### Result (3-year run, Dec 2023 - Dec 2026, 270 of 763 days were "down")

| Variant | Trades | Win % | Per trade | Total | Max DD | 2024 | 2025 | 2026 |
|---|---|---|---|---|---|---|---|---|
| Normal stocks, every day | 195 | 44.1 | 1.12 | **+218.63** | 554.37 | +113.68 | -362.93 | +433.02 |
| Normal stocks, sit out down days | 141 | 43.3 | 1.22 | +171.59 | **372.21** | +111.27 | -192.80 | +218.26 |
| Down-day mode | 157 | 42.0 | 0.38 | +60.35 | 498.00 | +48.29 | -203.14 | +180.34 |
| Inverse ETFs on down days only | 16 | 31.3 | -2.24 | -35.87 | 146.55 | -46.44 | +14.60 | -4.03 |
| Inverse ETFs every day | 47 | 40.4 | -1.77 | -83.23 | 245.34 | -9.61 | -17.79 | -55.83 |

**Verdict:** down-day mode is rejected: it made less than trading normally in total and in 2024 and 2026. Buying
inverse-ETF breakouts lost money on down days and on every day. Sitting out down days earns about the same per trade
and cuts the worst drop by a third, but makes less overall. It's a risk choice, not an edge, so it hasn't been adopted.
Down days were still slightly profitable for normal stocks (about 54 trades, +47).
Keeping SOXS/SQQQ in the universe hurts: with them, the combined result falls to +38, because the one-trade-a-day
limit lets inverse trades push out normal ones. Both stay `live: false`.

## Range-breakout study (research only, pre-registered 23 Dec 2026)

**Where the idea comes from:** a r/Daytrading post (Dec 2026) about 100 days of trading IWM's 15-minute opening range
with same-day options: 88 trades, 78% wins, profit factor 1.80, but the average loss twice the average win, one
market period and a small sample. The question is whether the signal itself has an edge over several years. Nothing
here trades; IWM, SPY and QQQ are study symbols only.

**Rules, fixed before the first run** (`RangeBreakoutStudy`, measured on the share price, in R = entry-to-stop):

- Range: high and low of the first N minutes from 9:30 New York.
- Signal: the first 5-minute bar after the range that closes above the high (long) or below the low (short), starting
  before 12:00. Entry at the next bar's open, so the signal bar's close is never used for the entry price.
- Stop: the other side of the range. Target: 0.67R where used (his +20% / -30% on the option). A bar that touches both
  stop and target counts as a stop. Anything still open is closed at 15:50.
- Costs: 0.01 USD a share each way (`BACKTEST_STUDY_COST`).

**Four variants, all reported, none added later:**

| Variant | Range | Directions | Exit |
|---|---|---|---|
| His rules | 15 min | both | target 0.67R, stop, or 15:50 |
| Shorter range | 5 min | both | target 0.67R, stop, or 15:50 |
| Up only | 15 min | long | target 0.67R, stop, or 15:50 |
| Chart exit | 15 min | both | out when a bar closes back inside the range (or stop, or 15:50), no target |

**Pass mark:** train = before 2025, test = 2025 onwards (looked at once). PASS needs average R above zero in train AND
test, at least 50 test trades, and the Monte Carlo cautious (5%) average of the test trades above zero. Each result is
also compared with just holding SPY over the test years (every trade risking 1% of capital).

**Run it** (about 30-40 minutes the first time; bars are cached):
```bash
docker compose run --rm -e BACKTEST=true -e BACKTEST_STUDY=range -e BACKTEST_DAYS=1250 \
  -e TRADER_GATEWAY_CLIENT_ID=19 -e QUARKUS_SCHEDULER_ENABLED=false trader
docker compose run --rm --entrypoint sh ibkr-trader -c 'cat /app/data/backtest/range-study-*.txt'
```
**Result (run 23 Dec 2026, Dec 2021 - Dec 2026): 1 of 12 passed, and that one is probably the bull market.**

- His rules on IWM: no edge in either period (avg -0.011R train, -0.006R test, 57% wins, not the post's 78%).
- The one PASS is QQQ, up only: +0.108R a trade in the test years, but +0.015R (PF 1.04) in 2022-24. Up-only was the
  best version on all three ETFs, and only in 2025-26, while SPY rose 24%: that looks like riding the market, not a
  signal. With 12 tries, one marginal pass is about what chance gives.
- The chart-exit version is slightly positive on SPY and QQQ in both periods, but the cautious estimate is not above zero.
- By year (checked the same day), QQQ up-only: 2022 -0.036R, 2023 +0.034R, 2024 +0.053R, 2025 +0.131R, 2026 +0.087R.
  It lost in the one falling year and made 40% of its total in 2025. SPY up-only lost in 2022 (-0.094R) and in 2024
  too, although 2024 was a rising year. **Dropped.**
- Found while looking, so NOT tested: SPY with the chart exit made money in all five years (+0.038, +0.105, +0.006,
  +0.025, +0.076R; about +0.05R a trade, 20% wins). It still failed the cautious check, and there are no unseen years
  left, so it can only be judged on future days (a forward record, no orders), never on these.

### SPY forward record (no orders, from 23 Dec 2026)

The SPY chart-exit version can only be judged on days nobody has seen yet, so the bot records it going forward.
At 16:25 New York (and 08:05 the next morning, to fill in any missed day), the trader reads SPY's 5-minute bars
for each finished day and runs them through the **unchanged** study rules (`ForwardRecord`, version
`spy-chart-exit-v1`): one row per day in `data/forward/spy-chart-exit.csv`, also on days without a trade. It starts on 22 Dec 2026, the
first day after the study's data, so no day the study saw is ever counted. Days the market was closed get no row, and bars
are only accepted when every one of them is from the day asked for (on 25 Dec 2026 IBKR answered with the 24th's bars, and that
day was counted twice; `scripts/remove-holiday-row.sh` takes the extra row out). It never
places an order. The Friday weekly summary shows where it stands.

**Pass mark, fixed before the first day:** judged once, at **125 trades** (about six months). PASS needs the average
R AND the Monte Carlo cautious (5%) average both above zero, measured with a **stressed cost of 0.03 USD a share each
way** (three times the study's cost, for worse fills on stops). Otherwise the idea is dropped. A rule change means a
new version and starting from zero. A PASS earns only the next step, with the owner: paper orders, which need
engine and RiskGuard changes (a second strategy and an exit the bracket can't express).

If nothing passes, the idea is dropped: a new variant has to be written down first and tested on data it hasn't seen,
not tuned on these years. If something passes, the next step (only with the owner) is pricing it as options from the
saved IWM same-day chains and paper trading it with its own scorecard.

