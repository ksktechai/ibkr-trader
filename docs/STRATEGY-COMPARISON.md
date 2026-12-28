# Strategy comparison (all tested strategies, as of 2026-12-23)

Copied from the independent-review export (`reports/quant-review/quant-review-export.zip`, SUMMARY.md). Raw data, trades and the manifest are in that export; the pre-registered research that follows is in [STRATEGY-RESEARCH.md](STRATEGY-RESEARCH.md).

Exported 2026-12-23. These are the results the project already had, copied without re-running anything.
Where this file computes something new (by-year splits, buy-and-hold per year), it says so; those tables are in
`*-computed.csv` files. All amounts in USD.

**One-line state:** no strategy has shown an edge that holds across periods after costs. The only out-of-sample
result that made money (daily-bar core + sleeves) made less than simply holding SPY or QQQ over the same years.
Paper trading has produced no closed trade yet.

## 1. Opening-range breakout (ORB), intraday, large-cap stocks and leveraged ETFs

Long only. Range = first N minutes; buy limit on a break above the range high with volume and gap filters; stop
at the range low; one trade a day; flatten at 15:50. Costs: IBKR Fixed commission (0.005/share, min 1.00 per
order); slippage 0.05% on stops, 0.02% on the close-out; cautious fill rules (stop first if a bar touches both).
Files: `backtests/orb/`.

| Run (NY time) | Period | Symbols | Start | Exits | Trades | Win % | Net P&L | Max DD | Random-entry baseline (200 runs) |
|---|---|---|---|---|---|---|---|---|---|
| 2026-12-20 12:31 | 2025-12-09..2026-12-18 | SOXL, SOXS | 1,000 | fixed 2R | 17 | 41.2 | −14.47 | 55.31 | not yet built |
| 2026-12-21 01:29 | same | 12 | 1,000 | fixed 2R | 55 | 36.4 | −30.52 | 88.08 | not yet built |
| | | | | scale-out | 55 | 41.8 | −42.74 | 85.01 | |
| 2026-12-21 06:55 | 2023-12-11..2026-12-18 | 12 | 6,000 | fixed 2R | 215 | 42.3 | +180.20 | 1,505.06 | beat 76% |
| | | | | scale-out | 215 | 45.1 | −643.33 | 1,925.36 | beat 30% |
| 2026-12-21 07:27 | same | 12 | 6,000 | bracket (no target) | 243 | 44.4 | +713.78 | 984.22 | beat 96% |
| | | | | scale-out | 243 | 48.1 | −78.76 | 1,374.23 | beat 79% |
| 2026-12-21 20:46 | 2023-12-12..2026-12-18 | 13 (+SQQQ) | 1,000 | bracket | 237 | 42.2 | +37.93 | 594.41 | beat 96% |
| | | | | scale-out | 234 | 44.0 | −450.26 | 830.23 | beat 73% |

By year, bracket exits (07:27 run): 2024 +91.40, **2025 −482.42**, 2026 +844.77. Scale-out: 2024 −43.83,
2025 −836.60, 2026 +662.59 (`orb-by-year-computed.csv` has every run).

What a reviewer should know:

- **Settings were tuned on 2026** (5-minute range, no target, 09:35 start were chosen after the 1-year runs).
  The 3-year result depends on 2026; 2025 loses in every exit style. Treat 2026 as in-sample.
- The 06:55 run's download stopped early (IBKR nightly reset), so it has fewer NBIS days than the 07:27 run.
- At 1,000 USD start, fees were 474 of the gross (20:46 run): commissions dominate at that size.
- "Beat 96% of random entries" holds in the 3-year bracket runs, but the random runs' median is negative
  (the period/symbols lost money for random long entries), and the result is driven by 2026.
- No Monte Carlo or hold-SPY line for ORB (added after the last ORB run).

### 1b. Up/down-market variants (20:46 run, bracket exits)
Down day = QQQ closed below its 20-day average the day before (chosen before looking, not tuned).

| Variant | Trades | Win % | Per trade | Total | Max DD |
|---|---|---|---|---|---|
| Normal stocks, every day | 195 | 44.1 | 1.12 | +218.63 | 554.37 |
| Sit out down days | 141 | 43.3 | 1.22 | +171.59 | 372.21 |
| Down-day mode (inverse ETFs on down days) | 157 | 42.0 | 0.38 | +60.35 | 498.00 |
| Inverse ETFs on down days only | 16 | 31.3 | −2.24 | −35.87 | 146.55 |
| Inverse ETFs every day | 47 | 40.4 | −1.77 | −83.23 | 245.34 |

Decision recorded: down-day mode rejected; sitting out not adopted. SOXS and SQQQ are backtest-only.

## 2. Daily-bar research (trend following, momentum, mean reversion)

`research/daily-bars/report-20261221-0744.txt`. Train 2022-2024 (every choice), locked test 2025-2026 (run once).
Costs: 0.05% slippage per side + 0.0065/share (min 0.40). Core 60%, two sleeves at 20%.

- **Core (trend following):** hold QQQ above its 200-day average, else GLD. Train +45.5% (13.4%/yr, maxDD 28.6%);
  neighbours 100/150/250-day all profitable. Locked test +24.7% (maxDD 24.8%).
- **Sleeves:** 20 ideas tested (50-day-high breakout = momentum; RSI(2)<10 dip-buy = mean reversion). 14 made
  money after costs in training, 9 passed every gate. Failures include SPY/IWM/XLE/TLT dip-buys and XLU/IEF
  breakouts (all listed in the report). Chosen: SMH breakout and XLC dip-buy. Locked test: SMH +38.5%
  (6 trades), XLC −3.2% (18 trades).
- **Whole account:** train +47.5% (maxDD 18.1%); **locked +23.5% (maxDD 18.8%)**.
- **Benchmarks over the locked years:** SPY buy and hold +26.2% (maxDD 18.8%), QQQ +32.9% (maxDD 22.8%).
  The strategy made less than either, with the same drawdown as SPY.
- Sample sizes are small (6-34 trades per line). Look-ahead guard passed. No per-trade file exists.

## 3. Range-breakout study (from a Reddit post on IWM 0DTE), pre-registered

`backtests/range-study/`. Share price, not options. 5-minute bars 2021-12-30..2026-12-21. Train before 2025,
test 2025 onwards. Costs 0.01/share each way. PASS rule fixed before the run: train and test average R > 0,
50+ test trades, Monte Carlo cautious (5%) average of test trades > 0.

| Symbol | Variant | Train trades | Train avg R | Test trades | Test avg R | Test PF | MC 5% | Hold-SPY test (+24.1%) | Verdict |
|---|---|---|---|---|---|---|---|---|---|
| IWM | his rules (15-min, both ways, target 0.67R) | 719 | −0.011 | 481 | −0.006 | 0.98 | −0.06 | −3.0% | NO EDGE |
| IWM | 5-min range | 750 | −0.019 | 493 | −0.026 | 0.93 | −0.08 | −13.0% | NO EDGE |
| IWM | up only | 420 | +0.001 | 279 | +0.032 | 1.09 | −0.04 | +8.9% | WEAK |
| IWM | chart exit, no target | 719 | +0.012 | 481 | +0.013 | 1.05 | −0.04 | +6.3% | WEAK |
| SPY | his rules | 744 | −0.020 | 492 | +0.050 | 1.14 | −0.01 | +24.7% | NO EDGE |
| SPY | 5-min range | 753 | −0.063 | 494 | +0.007 | 1.02 | −0.05 | +3.3% | NO EDGE |
| SPY | up only | 478 | −0.030 | 329 | +0.078 | 1.24 | +0.01 | +25.6% | NO EDGE |
| SPY | chart exit, no target | 744 | +0.049 | 492 | +0.050 | 1.18 | −0.03 | +24.8% | WEAK |
| QQQ | his rules | 746 | +0.016 | 488 | +0.027 | 1.08 | −0.03 | +13.4% | WEAK |
| QQQ | 5-min range | 753 | −0.006 | 493 | −0.009 | 0.98 | −0.07 | −4.4% | NO EDGE |
| QQQ | **up only** | 472 | +0.015 | 314 | **+0.108** | 1.36 | +0.04 | +34.0% | **PASS** |
| QQQ | chart exit, no target | 746 | +0.065 | 488 | +0.007 | 1.03 | −0.06 | +3.5% | WEAK |

Interpretation recorded in the project (2026-12-23), after the test:

- His exact rules: no edge on IWM (57% wins on the share price vs the post's 78% on options).
- The one PASS (QQQ up only) is 1 of 12 tries. By year (`range-study-by-year-computed.csv`, looked at after the
  test): 2022 −0.036R (the only falling year), 2023 +0.034, 2024 +0.053, 2025 +0.131, 2026 +0.087. Up-only was the
  best variant on all three ETFs only in 2025-26. Read as riding market drift; **dropped**.
- **Post-hoc, not tested:** SPY chart exit was positive in all five years (≈ +0.05R a trade, 20% wins, per-trade
  standard deviation ≈ 1.0R, so the 2-sigma uncertainty at 125 trades is ≈ ±0.18R). It failed the cautious check. A forward
  record with no orders was built (judged once at 125 trades, stressed cost 0.03/share); no rows yet.

## 4. Small-cap gappers (IBKR paper, since 2026-12-21)

Long-only break of the premarket high on scanner gappers (up 20%+, 2-20 USD, 500k+ premarket volume, cap < 2B),
stop ≤ 6%, target 2R, entry 09:31-10:30, unfilled entries cancelled after 5 minutes. Files: `paper-ibkr/`.

- 2 sessions so far. **One order (CSBR, 2026-12-21), not filled.** The daily comparison shows the backtest would
  have entered at 09:33 and hit the target (+118.44), but paper sent the order at 09:48: market data was 15
  minutes delayed. On 2026-12-22 the bot refused to trade on delayed bars ("skip: market data is 15 minutes behind").
- Virtual trades (every candidate, no limits) 2026-12-22: 22 candidates, no signal fired.
- Real-time data was subscribed on 2026-12-22; it had not yet been seen working on paper at export time (the next US session starts after the export).
- No backtest exists for this strategy (the project is collecting its own small-cap minute history first:
  `paper-ibkr/history-1min/`, 1 day so far).

## 5. Tiger options, paper (since 2026-12-22)

### 5a. Monthly put credit spreads (30-45 days)
SPY/QQQ/IWM, short ≈ 30 delta (from live prices since 2026-12-24), 3 wide since 2026-12-23 (before: 5, IWM 3), credit ≥ 20% of width, only above the 20-day average; exit at 50%
profit, 2× credit loss, or 21 days left. Rules revision "2026-12-22 real prices".

- **Open:** SPY 715/710 put spread, expiry 2027-01-29, opened 2026-12-22 (short 9.00, long 7.65 → credit 1.35,
  fees 6.05). QQQ 657/652, same expiry (short 13.63, long 12.16 → credit 1.47, fees 6.05). IWM: no entry (IWM 266.03 was below its 20-day average 268.56).
- **Closed trades: none.** No scorecard yet. **No backtest exists** (option chains: 1 day).
- Pass gates fixed in advance: 30 spreads and 12 weeks, profit factor ≥ 1.35, drawdown ≤ 8% of 10,000, profit after
  stressed costs (0.03 per option share per order), Monte Carlo cautious average > 0.

### 5b. Same-day (0DTE) put credit spreads
SPY/QQQ/IWM, 10:30-11:00 NY only on an up morning, short ≈ 17.5 delta, credit ≥ 0.55, TP 50%, stop 2× credit, hard
close 15:45. 2026-12-22: no entry (down morning). **No trades, no backtest.** Gate: 60 trading days, PF ≥ 1.30,
drawdown ≤ 6%.

## 6. Benchmarks
`benchmarks/existing-benchmark-results.csv` (every benchmark line in the reports) and
`benchmarks/buy-and-hold-by-year-computed.csv` (computed here from adjusted daily closes). SPY: 2022 −18.7%,
2023 +26.7%, 2024 +25.6%, 2025 +18.0%, 2026 (to 18 Dec) +7.7%. QQQ: 2022 −33.2%, 2023 +55.9%, 2024 +27.7%,
2025 +21.0%, 2026 +10.9%.

## 7. What the reviewer can and cannot check with this export

- Can recompute: every ORB and range-study number (trades CSVs + the 5-minute bars in `market-data/ibkr-5min/`),
  buy-and-hold, and the daily research from `market-data/daily/` with the source in `configuration/source-at-HEAD.zip`.
- Cannot: any options result (no closed trades, one day of chains), small-cap performance (no fills), daily
  research per trade (summary only).

## 8. Added after the export: pre-registered ETF research (2026-12-23)
Judged on 2001-2021, never examined before; rules committed first (docs/STRATEGY-RESEARCH.md).

- **Sector momentum (A1, 12-month top 3 of 9 SPDRs): FAIL.** USD 1,000 → 3,652.97 (+6.4%/yr, max drawdown 48%)
  vs SPY 4,873.14 (+7.8%/yr, 55%). The trend-filter variant (information only) matched SPY's return with 23%
  drawdown; not adopted (post-hoc, and weaker in 2022-26).
- **ETF mean reversion (RSI(2) dip-buy on SPY, QQQ, DIA): FAIL.** Positive but tiny average trade (+0.07-0.16%),
  cautious estimate below zero, ~1%/yr.
