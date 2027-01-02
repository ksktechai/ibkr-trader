# A trading day, your time (IST vs New York)

![A trading day in IST and New York time: history catch-up 6:30 pm, Ready message 7:50 pm, open 8:00 pm, small-cap entries 8:01-9:00 pm, options bots 8:30 and 9:00 pm, options snapshot 2:00 am, sell everything 2:20 am, close 2:30 am, reports 2:40-2:50 am, SPY forward record 2:55 am, history and virtual trades 3:00 am, options scorecard 2:40 am and weekly summary 3:10 am Saturday, backup to Google Drive 4:30 am, fill check 4:50 am](img/trading-day-ist.png)

IST is 10½ hours ahead of New York until 14 March 2027 (US summer time from then until 7 November 2027: every IST
time below is 1 hour earlier). Weekdays only; US market holidays have no trading.

| IST | New York | What happens |
|---|---|---|
| 2:30 pm | 4:00 am | Premarket trading starts; IBKR records the premarket high |
| 7:50 pm | 9:20 am | Ready message on Telegram (mode, settings, USD cash) |
| 8:00 pm | 9:30 am | Market opens |
| 8:01 pm | 9:31 am | Small cap: first scan, entries open; checks every minute |
| 8:05 pm | 9:35 am | Opening range (ORB mode only): entries open |
| 8:30 pm | 10:00 am | Small cap: last rescan, watch list fixed |
| 9:00 pm | 10:30 am | Small cap: last new entry |
| 10:00 pm | 11:30 am | Opening range: last new entry |
| 9:00 pm - 2:20 am | 10:30 am - 3:50 pm | Open trades ride their stop and target at IBKR |
| 8:00 pm - 2:20 am | 9:30 am - 3:50 pm | While the bot holds shares, every minute: has the price passed the stop without IBKR selling? Then the bot sells once itself ([RECOVERY.md](RECOVERY.md#the-stop-is-there-but-doesnt-sell)) |
| 9:00 pm, 9:30 pm, 11:30 pm, 1:30 am | 10:30 am, 11:00 am, 1:00 pm, 3:00 pm | Optional Tiger collector: small same-day chain snapshots of SPY, QQQ, IWM ([TIGER.md](TIGER.md)) |
| 2:00 am | 3:30 pm | Optional Tiger collector: option chains of the 13-symbol watchlist saved ([TIGER.md](TIGER.md)) |
| 8:15 pm - 2:20 am | 9:45 am - 3:50 pm | Optional Tiger paper options bot, monthly spreads (SPY, QQQ, IWM): checks every 5 minutes; a new spread only 8:30 pm - 1:30 am ([TIGER-TRADER.md](TIGER-TRADER.md)) |
| 9:00 pm - 9:30 pm | 10:30 am - 11:00 am | Optional same-day (0DTE) strategy, if switched on: one put spread expiring today per ETF on an up morning, never on a half day |
| 2:15 am | 3:45 pm | Same-day strategy: everything still open is closed |
| 2:40 am Saturday | 4:10 pm Friday | Tiger paper scorecard: pass/fail gates per strategy ([TIGER-TRADER.md](TIGER-TRADER.md#scorecard-when-is-a-strategy-good-enough)) |
| 2:20 am | 3:50 pm | Sell everything still open |
| 2:30 am | 4:00 pm | Market closes |
| 2:40 am | 4:10 pm | Day summary (trades, P&L, weekly loss limit) |
| 2:45 am | 4:15 pm | Small cap: top movers of the day vs what the bot watched |
| 2:50 am | 4:20 pm | Paper vs backtest comparison ([RECONCILE.md](RECONCILE.md)) |
| 2:55 am | 4:25 pm | SPY forward record: the day's bars through the study's chart-exit rules, no orders ([STRATEGY.md](STRATEGY.md#spy-forward-record-no-orders-from-23-dec-2026)); 6:35 pm IST next day fills in any missed day |
| 3:00 am | 4:30 pm | Save 1-minute bars of every stock the scanner showed, then virtual trades ([HISTORY.md](HISTORY.md)) |
| 3:10 am Sat | 4:40 pm Fri | The week in one message (also any time with `/week`) |
| 4:30 am | 6:00 pm | Optional: backup of everything the bots saved to Google Drive, within the hour ([BACKUP.md](BACKUP.md)) |
| 4:50 am | 6:20 pm | Optional: fill check, were the small-cap paper fills possible in the real market? ([FILL-CHECK.md](FILL-CHECK.md)) |
| 5:30 am | 7:00 pm | Optional crypto simulator: its daily decision (00:00 UTC, every day of the week, and 5:30 am IST all year), invented money only ([CRYPTO-C2-FORWARD.md](CRYPTO-C2-FORWARD.md)) |
| 6:30 pm | 8:00 am | Catch-up: retry any bars still missing from the last 7 days |
| ≈10:45 am | ≈12:15 am | IBKR nightly reset; the bot reconnects by itself |

Half days (e.g. 24 December): the market closes 1:00 pm New York (11:30 pm IST) and the bot sells at 12:50 pm New
York (11:20 pm IST). The Tiger paper bot opens no same-day trade and stops its monthly checks at 1:00 pm New York.

Why entries stop at 10:30 New York: small-cap breakouts happen in the first hour while news and volume are fresh;
later, volume fades and breakouts fail more often. It's a setting (`trader.smallcap.entry-end`); the paper test's
candidate log will show whether to move it.

The times come from `schedule.cron.*` and `trader.smallcap.*` in `application.yaml`; if those change, update this
page and re-render the image.

**Missed work is reported.** If a job above stops getting done during its window (a scan, a spread check, the
history capture, a collector snapshot), Telegram gets one WARNING and later "OK again"
([TIGER-TRADER.md](TIGER-TRADER.md#expected-work-missing-alerts)).

