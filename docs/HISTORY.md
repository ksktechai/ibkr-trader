# Scanner log, minute-bar history and the weekly summary

Added 22 Dec 2026, after Part Time Larry's "Automating an Intraday Trading Strategy with the Interactive Brokers
API" (Hacking the Markets). His point: **nobody has a history of IBKR scanner results**, so a strategy that picks its
stocks from the scanner can't be backtested on old data. The only way to get that history is to record it yourself,
every day. That is exactly why our small-cap strategy is tested forward on paper. These three pieces fix it over time.
All of them read market data or files only: **they never place, change or cancel an order.**

## 1. Scanner log: `data/scans/YYYY-MM-DD.csv`

Every row IBKR's scanner returns, kept or dropped, with the reason. Written by every trading scan (09:31-10:00 NY,
every 5 minutes) and by the 16:15 movers review.

```
time_ny,purpose,rank,symbol,exchange,currency,stock_type,decision
09:31:15,trading,0,OTCX,PINK,USD,,"dropped: not a US listing in USD"
09:31:15,trading,1,LEVX,ARCA,USD,ETF,"dropped: not ordinary shares"
09:31:15,trading,2,GAPR,NASDAQ,USD,COMMON,"watched"
09:31:15,trading,6,SECO,NYSE,USD,,"not watched: already watching 5"
16:15:00,movers,0,BIGW,NASDAQ,USD,,"top gainer after the close"
```

Rows past the first five watched stocks are recorded without looking up their stock type, to save IBKR requests.

## 2. Minute-bar history: `data/history/YYYY-MM-DD/SYMBOL.csv`

At **16:30 NY** (3:00 am IST) the bot saves 1-minute bars, premarket included, for every US-listed stock in that
day's scanner log, dropped ETFs too (useful to compare). Foreign and OTC listings are skipped: the bot could never
trade them.

```
time_ny,open,high,low,close,volume
2026-12-22T08:00,6.10,6.25,6.05,6.20,40000
```

- One IBKR request per stock, 2 seconds apart: 20-45 stocks a day takes 1-2 minutes, well inside IBKR's limits.
- **Catch-up at 08:00 NY** (6:30 pm IST): anything still missing from the last 7 days is fetched again, so a night
  when the gateway was down fills itself in. A stock whose file exists is never fetched twice.
- One Telegram line when something was saved: `History: saved 1-min bars for 23 stocks 2026-12-22 (23)`.
- Bars saved at 16:30 stop there: after-hours trading later that evening isn't in the file. The backtest only needs
  premarket and regular hours.

After 2-3 months there are enough real small-cap days to backtest variations of the small-cap rules (gap size, entry
window, stop, target) on our own data, with the same honesty checks as the opening-range backtest.

## 3. Virtual trades: `data/virtual/YYYY-MM-DD.csv`

Right after the minute bars are saved, the bot replays the day for **every stock the scanner offered** that its
rules could trade (watched, or left out only because 5 were already watched; ETFs and foreign listings stay out).
Each stock is replayed **on its own, with none of the bot's limits**: no "one position at a time", no daily trade or
order cap, no settled-cash limit. Same rules otherwise: the first close above the premarket high from the minute the
stock first appeared in a scan, no chasing, the same entry, stop, 2R target, 5-minute expiry and 15:50 close, sized
for at most 60 USD risk, filled with the backtester's cautious rules.

```
symbol,exchange,first_seen,in_watch_list,signal_time,entry_limit,stop,target,qty,filled,entry_time,entry,exit_time,exit,reason,fees,pnl,r
GAPR,NASDAQ,09:31:15,yes,09:32,6.64,6.30,7.32,170,yes,09:33,6.62,09:34,7.32,target,2.00,117.00,2.02
SECO,NYSE,09:36:15,no,,,,,,,,,,,,,,
```

One Telegram line per day: `Virtual trades 2026-12-22 (every scanned stock, same rules, no daily limits): 14 checked,
3 signals, 2 filled: 1 won, 1 lost, +55.00 USD after fees. 1 of the signals came from stocks outside the bot's
watch list.`

**Why:** it works **without real-time data** (the bars are saved after the close), so the strategy keeps being
measured even while paper can't trade. It shows how often the rules fire and whether they pay, separately from the
account's limits, and whether a bigger watch list or more trades a day would have helped. It is not a substitute for
real fills: it uses the same cautious fill rules as the backtest, and paper (later live) fills are the real test.

## 3. Weekly summary: Friday 16:40 NY, or `/week`

One Telegram message, also saved to `data/weekly/MONDAY.txt`:

```
Week 2026-12-21 to 2026-12-25 (smallcap)
Days with orders: 3 · orders 3 · filled 2 · not filled 1
Closed trades 2: 1 won, 1 lost (50%)
P&L: +36.50 USD from IBKR after fees (bot's estimate +36.50)
Fills: entries 3.40 USD better than the limit prices; 1 stop filled 5.10 USD worse than the stop prices
Paper vs backtest: 2 days, 1 agreed · backtest +58.44, paper -61.50 USD
Scanner: 40 stocks seen, 9 watched, minute bars saved for 38
Virtual trades (all scanned stocks, no limits): 6 signals, 5 filled, 3 won, +72.10 USD
Weekly loss limit: 0.00 of -160 USD used
```

The **Fills** line is the one the article stresses: how much worse real fills were than the prices the orders
aimed for. Small amounts per trade add up, and they are the usual reason a backtest looks better than live trading.
It arrives at about 3:10 am IST on Saturday, ready for the weekly review.

## What isn't done yet

- A **gateway watchdog** like his (test the API every 60 s, restart the gateway container after 5 failures). Today
  the bot alerts on Telegram when the gateway stops answering, but nothing restarts it. That needs a small script on
  the Mac itself, since the ibkr-trader container deliberately has no access to Docker.
- A small-cap backtest that reads `data/history/`: once there are a couple of months of data.
