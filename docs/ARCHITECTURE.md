# Architecture

Eighteen diagrams, each small enough to read at a glance. Images are rendered from the Mermaid sources in
[`diagrams/`](diagrams/) (see "Editing" at the bottom).

**Colour key:** white = our own parts · black = safety · orange = outside systems · dashed outline = stored data
and groups. In sequence diagrams the numbered circles give the order of steps.

---

## 1. System overview
What runs where. Nothing is exposed to the internet; the bot reaches IBKR only through the gateway container.

<img src="diagrams/1-overview.png" width="900" alt="System overview: trader, IB Gateway, two optional Tiger containers the optional backup and im-here containers, and the programs of their own (diagram 18) on the Mac mini; outside: IBKR, Tiger Brokers, Telegram, Google Drive and Healthchecks.io">

## 2. A trading day at a glance
New York times. 09:30 New York = 20:00 India = 03:30 New Zealand (NZ summer). Every step in IST, both strategies:
[SCHEDULE.md](SCHEDULE.md).

<img src="diagrams/2-day-at-a-glance.png" width="900" alt="Trading day at a glance: morning preparation and entries, holding, optional Tiger monthly and same-day spreads, the 15:30 Tiger snapshot, 15:50 close, 16:10 summary, then read-only learning jobs: Friday 16:10 options scorecard, 16:15 movers, 16:20 paper vs backtest, 16:30 history and virtual trades, Friday weekly, 18:00 optional backup to Google Drive, 18:20 optional fill check">

## 3. 09:20: preparing the day
The bot loads yesterday's high, low and close, and how much normally trades in the first 5 minutes (opening-range
mode; in small-cap mode it only checks the session's hours and cash).

<img src="diagrams/3-prepare.png" width="783" alt="Prepare sequence">

## 4. 09:35 to 11:30: finding and placing one trade (opening range)
Every 5 minutes until one trade is placed (or 11:30 passes). Nothing reaches IBKR unless every safety rule passes.

<img src="diagrams/4-find-and-place.png" width="900" alt="Find and place sequence">

## 5. 15:50 and 16:10: closing and the daily summary
Nothing of the bot's is held overnight. Selling before the close is a minute-by-minute routine that only ever touches
the bot's own orders and shares, waits for IBKR to confirm the stop and target are cancelled before selling, and
retries and alerts instead of reporting success early. A $160 loss in a week pauses the bot until you send `/resume`.

<img src="diagrams/5-close-and-summary.png" width="900" alt="Close and summary sequence">

## 6. The safety path for one order
Two independent checks must say yes. After that, the stop and target sit at IBKR, so the position stays protected
even if the bot or the home lab goes down.

<img src="diagrams/6-safety-path.png" width="699" alt="Safety path">

## 7. Telegram commands
Only your chat ID is obeyed. Commands: `/status`, `/cash`, `/pause`, `/resume`, `/compare`, `/week`. None can place an order.

<img src="diagrams/7-telegram.png" width="780" alt="Telegram command sequence">

## 8. Startup and the read-only check
The mode guard refuses to start if paper/live and the port disagree. `CHECK_ONLY=true` looks but never trades.
The bot asks IBKR for the cash balance once per connection and keeps that request open; IBKR then sends every change by
itself, about every three minutes. Asking anew each time fails: IBKR refuses the third request on a connection.

<img src="diagrams/8-startup.png" width="781" alt="Startup sequence">

## 9. 09:31 to 10:30: small-cap scanner mode
Every minute. The scanner refreshes every 5 minutes until 10:00; every check is written to the candidate log, traded
or not. Details: [SMALLCAP.md](SMALLCAP.md).

<img src="diagrams/9-smallcap.png" width="900" alt="Small-cap sequence">

## 10. 16:20: paper vs backtest
The day is replayed with the same rules on the day's real bars and compared with what paper did. Read-only.
Details: [RECONCILE.md](RECONCILE.md).

<img src="diagrams/10-compare.png" width="900" alt="Daily comparison sequence">

## 11. How backtests run: manual and scheduled

There are two kinds, and both replay history through the **same rule code** the live engine trades with
(strategy, sizing and fees, risk guard), so a rule change shows up in all three at once.

| | 3-year backtest | Daily comparison |
|---|---|---|
| Started by | **you, by hand**: `docker compose run ... BACKTEST=true` | **the schedule**: 16:20 NY Mon-Fri, or `/compare` |
| Runs in | a one-off ibkr-trader container (own client id, scheduler off) that exits when done | the running paper bot |
| Data | about 3 years of 5-min bars per stock, cached in `data/backtest-cache` | today's bars only |
| Output | `data/backtest/report-*.txt`, `trades-*.csv`, Telegram summary | a row in `data/reconcile/reconcile.csv`, Telegram line |
| Orders | none, ever | none, ever |
| Code | `BacktestRunner` → `BacktestSuite` → `Backtester` | `TradingEngine.reconcileDay` → `Reconciler`, `SmallCapReplay` |

The 3-year report ends with two honesty checks: a Monte Carlo line (whole weeks of trades resampled 2,000 times) and a
comparison with just holding SPY. The range-breakout study (`BACKTEST_STUDY=range`) uses the same runner and cache but
its own pre-registered rules (`RangeBreakoutStudy`, `RangeStudyReport`) on IWM, SPY and QQQ
([STRATEGY.md](STRATEGY.md#range-breakout-study-research-only-pre-registered-23-dec-2026)).
The research run (`RESEARCH=true`, [RESEARCH.md](RESEARCH.md)) is manual too, with daily bars. Details:
[STRATEGY.md](STRATEGY.md), [RECONCILE.md](RECONCILE.md).

<img src="diagrams/11-backtest.png" width="760" alt="Backtest architecture: you start the 3-year backtest by hand in a one-off container; the daily comparison runs on a schedule inside the paper bot; both use the same strategy, sizing and risk-guard code as the live engine, and read price bars from IB Gateway">

## 12. Building our own history (read-only)

IBKR keeps no history of its scanner, and nobody keeps cheap option-chain history for us, so the bot records both.
Morning scans go to `data/scans/`; after the close the minute bars of every scanned stock are saved and replayed as
virtual trades; the optional Tiger collector saves option chains of a 13-symbol watchlist at 15:30 and small same-day ones of SPY, QQQ and IWM four times
a day, and notes which it saved and which it missed. None of it touches orders. Details:
[HISTORY.md](HISTORY.md), [TIGER.md](TIGER.md).

<img src="diagrams/12-history.png" width="560" alt="Data collection: morning scans to data/scans; 16:30 minute bars for every scanned stock to data/history, then virtual trades to data/virtual and the Friday weekly summary; the Tiger collector saves option chains at 10:30, 11:00, 13:00, 15:00 and 15:30 to data/options; all feed later backtests">

---

## 13. Tiger paper options bot: monthly spreads (optional)

A separate container trades put credit spreads on SPY, QQQ and IWM (one open at a time) on Tiger Brokers' **paper** account
([TIGER-TRADER.md](TIGER-TRADER.md)). It refuses to start unless Tiger lists the account as `PAPER`. Every 5 minutes
during US hours it either manages the open spread (exit at 50% profit, at a loss of 2x the credit, or 21 days before
expiry) or, once a day, looks for a new one (options expiring in 30-45 days, so "monthly spreads"). Exits are
judged on the real cost to close (short put ask minus long put bid), and the credit actually received must reach the
minimum. Every Friday at 16:10 New York a scorecard says whether each strategy has passed the paper-to-live gates. Legs go one at a time in the safe order: the long put is bought first
and sold last, so the risk is always limited to the spread's width.

<img src="diagrams/13-tiger-trader.png" width="620" alt="Tiger paper bot every 5 minutes: HALT file or unexpected positions stop it; with a spread open it values it and exits by buying back the short put then selling the long put; without one, once a day between 10:00 and 15:00 and only above the 20-day average, it picks a 30-delta (from live prices), 30-45 day, 3-wide spread, buys the long put, then sells the short put or sells the long put back">

## 14. Tiger same-day (0DTE) strategy (optional)

Off until switched on (`TIGER_SAMEDAY_ENABLED=true`). Inside the same Tiger paper bot, with its own records and
limits. Checks every minute; enters once per ETF between 10:30 and 11:00 New York on an up morning; everything is
closed by 15:45 ([TIGER-TRADER.md](TIGER-TRADER.md#same-day-strategy-0dte-optional)).

<img src="diagrams/14-tiger-sameday.png" width="620" alt="Same-day strategy every minute: HALT or unexpected short-dated positions stop it; with a trade open it closes at 15:45, at half the credit or at twice the credit, short put first; without one, between 10:30 and 11:00 on an up morning, not a half day, not paused and under the USD 150 daily loss, it sells a 17.5-delta put spread expiring today, long put first">

## 15. Backup to Google Drive (optional)
A separate container, so nothing about it can touch trading. It reads the bots' data read-only and may only see its own files in Drive. Setup, step by step:
[BACKUP.md](BACKUP.md).

<img src="diagrams/15-backup.png" width="780" alt="Backup: once per trading day the container packs the bots' data, uploads it, compares Google's checksum with its own, keeps the newest 14 copies and sends one Telegram line">

## 16. Setting up the backup
<img src="diagrams/16-backup-setup.png" width="900" alt="Eight setup steps: project, sign-in screen, publish and key on Google's website; key file, build and connect, first backup and leave it running on your computer">

## 17. "I'm here" (optional)
A separate container beside the IBKR bot, which is unchanged. The alarm comes from outside, so it works even when the whole computer is
off. Setup and practice: [IM-HERE.md](IM-HERE.md).

<img src="diagrams/17-im-here.png" width="700" alt="I'm here: on your computer the im-here container asks the bot's health page every 5 minutes and, if it is well, sends an empty message to Healthchecks.io; after 15 to 20 minutes of silence in trading hours you get an alarm by Telegram and e-mail">

## 18. Programs of their own (optional)
Each has its own project, container and storage, so none can disturb the bots. None contains order code. The fill check asks for old records through the bots' IB Gateway,
but only outside 07:00 to 18:00 New York on weekdays. The weekly page is a script you start by hand.

| Program | What it does | Guide |
|---|---|---|
| `fill-check` | After the close: were the small-cap paper fills possible in the real market? | [FILL-CHECK.md](FILL-CHECK.md) |
| `watcher` | Was the work done, and are the prices fresh? Its first week sends nothing | [WATCHER.md](WATCHER.md) |
| `crypto-forward` | Simulates one crypto rule with invented money | [CRYPTO-C2-FORWARD.md](CRYPTO-C2-FORWARD.md) |
| `price-download` | Fetches old stock prices for the history test, then ends | [PRICE-DOWNLOAD.md](PRICE-DOWNLOAD.md) |
| `scripts/weekly-page.sh` | Gathers everything on one page | [WEEKLY-PAGE.md](WEEKLY-PAGE.md) |

<img src="diagrams/18-own-programs.png" width="900" alt="Programs of their own: fill-check reads the bots' data, IBKR's records and Nasdaq's halts; the watcher reads the bots' data and the simulator's journal; crypto-forward uses public prices from Kraken and Binance; price-download fetches old prices into a folder outside Git; the weekly page gathers the results">

## Editing the diagrams

Edit the `.mmd` file, then re-render its image (needs Node and Chrome):

```bash
cd docs/diagrams
npx -y @mermaid-js/mermaid-cli -i 4-find-and-place.mmd -o 4-find-and-place.png \
    -c mermaid-config.json -b "#B8F4D2" -s 2
```

`mermaid-config.json` holds the shared look: mint background (`#B8F4D2`), white boxes with thick black outlines,
**black boxes for the safety parts** (risk guard, notes), **orange for outside systems** (IBKR, Telegram), dashed
outlines for stored data and groups, DM Sans type (install it, or Inter, before rendering; Chrome falls back to
another font otherwise). In flowcharts use the classes `logic`/`io` (white), `safety` (black), `ext` (orange),
`state` (dashed). Avoid `;` in sequence-diagram text: Mermaid reads it as a line break. Keep each diagram to about six participants so the
text stays large when GitHub scales the image to the page width.


## Infographics

- `docs/img/strategies-at-a-glance.png`: all four strategies side by side, with status (README).
- `docs/img/opening-range-strategy.png`: the parked opening-range strategy with a worked SOXL example (STRATEGY.md).
- `docs/img/smallcap-strategy.png`: the small-cap strategy on one page (README, SMALLCAP.md).
- `docs/img/backtest-explained.png`: what the backtest is, its honesty checks and results so far (README, STRATEGY.md).
- `docs/img/trading-day-ist.png`: the trading day in IST and New York time (SCHEDULE.md).
- `docs/img/options-explained.png`: the Tiger paper options bot with a worked SPY example (README, TIGER-TRADER.md).
- `docs/img/options-sameday.png`: the same-day (0DTE) strategy with a worked SPY example (README, TIGER-TRADER.md).

All are exported from Claude design canvases; after a rule change, update the canvas and export the PNG again.
