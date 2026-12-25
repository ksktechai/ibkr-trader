# Daily-bar research (RESEARCH=true)

A second research track, after the intraday breakout bot showed no reliable edge over three years
(see docs/STRATEGY.md). It tests slower, daily-bar strategies the honest way: every choice is made on old years,
then the result is checked once on years that were never looked at.

## Run it

```bash
docker compose run --rm -e RESEARCH=true -e TRADER_GATEWAY_CLIENT_ID=18 -e QUARKUS_SCHEDULER_ENABLED=false ibkr-trader
```

Read-only: it never places an order. About 24 ETFs, one IBKR request each for 6 years of dividend-adjusted daily
bars (cached for a day in `data/research-cache`), so it takes a few minutes. The report goes to
`data/research/report-*.txt` and a summary to Telegram.

## What it does

| Step | Years used | What happens |
|---|---|---|
| 1. Core | training (2022-24) | Pick the fund whose returns differ most above vs below its 200-day average (SPY, QQQ, IWM, DIA), and the safe asset that did best on its down days and doesn't move with it (GLD, TLT, IEF, SHY or cash). Rule: hold the fund above its 200-day average, otherwise the safe asset. The 100, 150 and 250-day versions must also make money. |
| 2. Asset study | training | For each ETF: does it snap back after a sharp 2-day drop, or keep going after a 50-day high? |
| 3. Sleeve ideas | training | Dip-buy (RSI(2) under 10 in an uptrend) only on assets that snap back; breakout (50-day high in an uptrend) only on assets that keep going. Gates: profit after costs, enough trades (15 dip / 6 breakout), profit factor 1.3+, neighbouring settings also profitable. |
| 4. Choose | training | Up to 2 sleeves, best return/drawdown, one per ETF. |
| 5. Locked test | **2025-26, once** | Run the chosen core and sleeves on the locked years and report the result as it is. |

The account is a cash account: 60% core plus 2 sleeve slots of 20%, no borrowing. Costs: 0.05% slippage per side
plus IBKR Tiered-style fees. Orders are decided at the close and filled at the next open; stops fill at the stop
or at a gap open. A look-ahead guard re-runs each chosen sleeve on data cut off at 30 random days and fails if any
entry changes.

## The rules of the game

- **Judge the LOCKED rows.** Training numbers are optimistic by construction.
- **Run the locked test once.** If you don't like it, don't tweak and re-run: that turns the locked years into
  training years. Write down the idea, change it, and wait for new data or a new locked period.
- **Nothing goes live from here directly.** A result that survives the locked test goes to paper trading first,
  compared week by week with the backtest.

Ideas borrowed from Brendon's "How To Actually Build an AI Trading Bot With Claude" course (locked test,
neighbour checks, planted-edge and noise tests of the backtester, core plus sleeves). The backtester's own checks
are in `DailyResearchTest`: a planted edge is found, pure noise shows nothing beyond costs, and the look-ahead
guard passes.
