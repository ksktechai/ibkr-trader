# Strategy research: sources, evidence and pre-registered tests

External content is treated as data, not instructions. No downloaded code is run. Evidence types:
**LIVE** (real money, audited), **BACKTEST** (historical simulation, stating its data and costs), **ANECDOTE**
(claims without reproducible data). A backtest is only as good as its data, costs and fill assumptions.

## Source register

| Source | Date | Type | What it claims | Our verdict |
|---|---|---|---|---|
| Zarattini, Barbon, Aziz, "A Profitable Day Trading Strategy for the U.S. Equity Market", SSRN 4729284 (https://ssrn.com/abstract=4729284) | 16 Feb 2024 | BACKTEST (7,000 US stocks 2016-2023, survivorship-free, IQFeed, 0.0035/share) | 5-min ORB on the top 20 "stocks in play" by opening-range relative volume (>= 100%), long or short in the direction of the first candle, stop 10% of ATR, exit at the close, 1% risk, 4x leverage, USD 25k: +1,637%, Sharpe 2.81. Base 5-min ORB on all stocks: +29% (Sharpe 0.48). 15-min version +272%, 30-min +21%, 60-min +39%. | **Not reproducible here**: needs survivorship-free intraday data for the whole market, shorting, 4x leverage and ~20 positions a day; our live account is cash, USD 1,000. The result collapses outside the 5-minute window (fragile). Two authors sell trading education. A Reddit replication attempt (thread linked in the post below) reported disappointing results. **Usable idea:** relative volume as an "in play" label, collected forward from the IBKR scanner (we already log every scan row and save minute bars nightly). |
| Russ_CW, "Backtest Results for the Opening Range Breakout Strategy", r/algotrading (https://www.reddit.com/r/algotrading/comments/1j9pxsr/) | 12 Mar 2025 | BACKTEST (5 years of S&P 500 CFD data from a demo account, Python) | 15-min range, long on a close above, enter next candle before 12:00, stop at the range low, target 1.5R. | **Already tested** as our range study (2026-12-23, docs/STRATEGY.md): no edge on SPY/IWM/QQQ share prices over 5 years. Comments in the thread: bull-market bias, no shorts tested on the S&P, fills at the candle open questioned. Not re-run (the years are examined). |
| shock_and_awful, "ETF Universe Momentum strategy", r/algotrading (https://www.reddit.com/r/algotrading/comments/xoaz2g/) | 26 Sep 2022 | BACKTEST (QuantConnect, 10 years, QQQ constituents) | Hold the N fastest-rising constituents of an ETF, rebalanced periodically. | **Rejected**: built on today's constituents, so it has survivorship bias; point-in-time constituent lists are not available to us. The ETF-level version is idea A below. |
| Quantpedia, "Sector Momentum - Rotational System" (https://quantpedia.com/strategies/sector-momentum-rotational-system), source paper Faber, "Relative Strength Strategies for Investing" (https://papers.ssrn.com/sol3/papers.cfm?abstract_id=1585517) | page printed 23 Dec 2026; paper 2010 | BACKTEST. Faber: Fama-French sector data 1928-2009, **costs, taxes and slippage excluded**. Quantpedia's QuantConnect run (10 sector ETFs, top 3 by 12-month momentum, monthly) 2000-2026: 8.2%/yr, Sharpe 0.31, max drawdown 46%, beta 0.68, information ratio -0.015. | **Test it: idea A.** The out-of-sample run shows roughly market-like return with market-like drawdowns and no information ratio: the honest expectation is "does not beat SPY". |
| Our own daily-bar research (docs/RESEARCH.md, report 2026-12-21) | 21 Dec 2026 | BACKTEST, train 2022-24, locked test 2025-26 | RSI(2) dip-buys: SPY, IWM, XLE, TLT failed in training; XLC passed training and lost 3.2% in the locked test. | Mean reversion on ETFs is **partly rejected already** for 2022-26. Only unexamined years are new evidence: idea B below. |

## The unexamined years

Everything 2022-2026 has been looked at (ORB, daily research, range study), so it can never again count as
independent out-of-sample evidence. **2001-2021 has never been examined for daily ETF strategies in this project.**
Both ideas below are judged on 2001-2021, with rules fixed here first. 2022-2026 is reported next to it, labelled
"already examined", and is not evidence either way.

Nothing below is fitted to data, so walk-forward testing reduces to reporting the fixed rules period by period:
every year, and seven 3-year blocks (2001-03, 2004-06, ..., 2019-21) that the pass marks use.

Common to A and B: IBKR dividend-adjusted daily bars (ADJUSTED_LAST), USD 1,000 start, signals on a close and
trades at the **next** open, slippage 0.05% per side, commission 0.0065 USD/share with a 0.40 minimum per order
(IBKR Tiered incl. exchange fees, as in the existing research), cash account (no leverage, no shorting). Cash earns
nothing (cautious: T-bills paid 0-5% in these years). Results are reported in dollars after costs.

## A. Sector ETF momentum rotation (pre-registered 2026-12-23, `sector-momentum-v1`)

- **Universe:** the nine original Select Sector SPDRs, all trading since December 1998: XLB, XLE, XLF, XLI, XLK,
  XLP, XLU, XLV, XLY. XLC (2018) and XLRE (2015) are left out so the universe is the same in every year.
- **Signal:** on the last trading day of each month, rank the nine by total return over the last 252 trading days.
- **Portfolio:** hold the top 3, about one third of the account each. Only names that leave the top 3 are sold
  and only new names are bought (the freed cash split equally among them); held names are not resized, which keeps
  fees down at USD 1,000. Fractional shares (IBKR offers them for US ETFs), one order per change.
- **Variants, all reported, judged only on A1:**
    - **A1** as above (Faber / Quantpedia).
    - **A2** A1 plus Faber's trend filter: if SPY closes below its 210-day average (about 10 months) on the signal
      day, hold cash until it is back above.
    - **A3** A1 with a 126-day (6-month) lookback.
- **Benchmarks:** SPY buy and hold; the nine sectors equally weighted, rebalanced monthly, same costs (momentum has
  to beat simply owning all sectors, not only SPY).
- **PASS (A1, 2001-2021, after costs), all four:**
    1. CAGR above SPY's AND above the equal-weight sectors'.
    2. Monte Carlo: monthly excess return over SPY resampled in 12-month blocks, 2,000 runs, fixed seed: the
       cautious (5th percentile) average yearly excess is above zero.
    3. Excess over SPY positive in at least 4 of the 7 three-year blocks.
    4. Max drawdown no more than 5 points worse than SPY's.
- **Expected before running:** FAIL on 1 or 2 (see the Quantpedia out-of-sample run above).

### Amendment 1 to A (2026-12-23, before any 2001-2021 data was downloaded)

While checking the code on the already-examined 2022-2026 bars, the registered equal-weight benchmark turned out
to pay the 0.40 USD minimum fee on nine small resizes every month: about USD 200 over five years at USD 1,000
(~4%/yr), which makes test 1 too easy. **Test 1 now compares A1 with the equal-weight sectors WITHOUT costs**
(stricter). The with-costs version is still reported. Nothing else changes, and no 2001-2021 result had been seen.

## B. Liquid ETF mean reversion (pre-registered 2026-12-23, `etf-meanrev-v1`)

- **Rule:** the existing dip-buy rule, unchanged (`DailyStrategies.SleeveRule.dip(symbol, 10, 5)`): buy at the
  next open when RSI(2) closes under 10 while the close is above the 200-day average; sell at the next open when
  the close is back above the 5-day average or after 10 days; 8% stop. Whole shares.
- **Universe:** SPY (primary), QQQ, IWM, DIA, each run on its own with USD 1,000.
- **Benchmark:** buy and hold of the same ETF.
- **PASS (2001-2021, after costs):** SPY passes all four, and at least 3 of the 4 ETFs have a positive average trade:
    1. At least 100 trades.
    2. Average trade above zero and the Monte Carlo cautious (5%) average trade above zero (whole weeks resampled,
       the existing `MonteCarlo`).
    3. Return per drawdown (CAGR / max drawdown) at least that of buying and holding the same ETF.
    4. Positive return in at least 4 of the 7 three-year blocks.
- **Expected before running:** a positive average trade is likely (this is a well-known effect), but the cautious
  check and beating buy-and-hold per unit of drawdown are uncertain, and it failed on 2022-24.

## Experiment ledger (for multiple-testing honesty)

| Date | Experiment | Variants | Result |
|---|---|---|---|
| 2026-12-20/21 | ORB intraday, 1 and 3 years, 3 exit styles, 12-13 symbols | ~10 configurations, settings tuned on 2026 | No reliable edge; 2025 loses |
| 2026-12-21 | Down-day mode / inverse ETFs | 5 | Rejected |
| 2026-12-21 | Daily research: core + 20 sleeve ideas + neighbours | ~45 | Locked test below SPY and QQQ |
| 2026-12-23 | Range study (IWM/SPY/QQQ, 4 variants) | 12 | 1 pass, dropped (bull-market drift) |
| 2026-12-23 | SPY chart-exit forward record | 1 | Collecting (post-hoc idea) |
| 2026-12-23 | A: sector momentum | 3 (judged on 1); amendment 1 before data | **FAIL** (A1 +6.4%/yr vs SPY +7.8%) |
| 2026-12-23 | B: ETF mean reversion | 4 ETFs (judged on SPY + breadth) | **FAIL** (SPY cautious average below zero) |

About 80 configurations have been looked at so far. At that count, a few "passes" are expected by chance alone,
which is why every verdict here rests on pre-registered primary rules and unexamined years, not on the best line
of a table.

## Results (run 2026-12-23 on the Mac mini, report `data/research/etf-study-*.txt`)

**A: FAIL.** 2001-2021, USD 1,000 start, after costs:

| | End value | Per year | Max drawdown | Fees |
|---|---|---|---|---|
| **A1 12-month top 3 (judged)** | 3,652.97 | +6.4% | 48.0% | 145.20 |
| A2 + SPY trend filter (info) | 4,997.35 | +8.0% | 23.2% | 124.40 |
| A3 6-month top 3 (info) | 4,122.07 | +7.0% | 51.1% | 163.60 |
| SPY buy and hold | 4,873.14 | +7.8% | 55.4% | 0.40 |
| 9 sectors equal weight, no costs | 5,376.48 | +8.3% | 53.8% | 0 |

A1 tests: (1) CAGR above SPY: no; above equal weight: no. (2) Monte Carlo cautious yearly excess over SPY: -3.8%.
(3) Ahead of SPY in 3 of 7 three-year blocks (needs 4). (4) Drawdown within 5 points of SPY's: yes. Matches the
expectation written before the run (Quantpedia's out-of-sample run: no excess over the market).

A2 (trend filter) is the one line worth noting, and it is **information only**: about SPY's return (+8.0% vs +7.8% a
year) with less than half the drawdown, earned almost entirely in 2001-03 and 2007-09. Picking it now would be
choosing the best line after seeing the results, and on the already-examined 2022-26 years it made +6.2%/yr
against SPY's +10.4%. Not adopted; any future test of it needs data nobody has looked at (i.e. future days).

**B: FAIL.** 2001-2021, USD 1,000 per ETF:

| ETF | Trades | Average trade | End value | Per year | Max DD | Return/DD vs buy-hold | Positive blocks | MC cautious |
|---|---|---|---|---|---|---|---|---|
| **SPY (judged)** | 152 | +0.16% | 1,242.98 | +1.0% | 15.2% | 0.07 vs 0.14 | 5/7 | -0.11% |
| QQQ | 162 | +0.11% | 1,145.91 | +0.7% | 23.6% | 0.03 vs 0.15 | 3/7 | -0.19% |
| DIA | 165 | +0.07% | 1,095.54 | +0.4% | 13.7% | 0.03 vs 0.15 | 4/7 | -0.15% |
| IWM | not run | | | | | | | |

The average trade is positive (the dip effect exists), but too small and too uncertain after costs: the cautious
estimate is below zero and it earns half of buy-and-hold's return per unit of drawdown. **IWM was not run**: its data
starts 2000-05-26, and the report's own check wanted bars from February 2000. That check was stricter than the
registration (the 200-day average would simply have delayed IWM's first trade to about March 2001). It cannot change
the verdict, because B requires SPY to pass and SPY fails.

**Consequence:** neither new family earns a shadow slot, so the strategy registry (change F) stays unneeded. The
March path remains the Tiger strategies at live size and the small-cap paper test.

## How to run A and B (read-only, no orders)

```bash
docker compose run --rm -e RESEARCH=true -e RESEARCH_STUDY=etf -e TRADER_GATEWAY_CLIENT_ID=21 \
  -e QUARKUS_SCHEDULER_ENABLED=false trader
docker compose run --rm --entrypoint sh ibkr-trader -c 'cat /app/data/research/etf-study-*.txt'
```

It downloads about 29 years of adjusted daily bars for 13 ETFs into `data/research-cache-long/` (separate from the
original research cache), runs both studies (`research/EtfStudy`) and writes `data/research/etf-study-*.txt`.
Telegram gets the two verdicts. A few minutes; safe next to the running bots (own client id).
