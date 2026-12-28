# Small-cap gapper scanner (paper test)

A second strategy for the same bot. Instead of watching 12 fixed big stocks, it asks IBKR's scanner each morning
which small stocks are up the most, and trades the first clean break of the premarket high.

It is a rule-based, long-only take on the setups YC describes in his interview. YC trades by hand: he reads the
order book, shorts, trades halts and uses leverage. The bot does none of that. **Nothing here is proven yet.** The
point of the paper test is to find out whether the simple, automatic part of the idea makes money on its own.

![The small-cap strategy on one page: scan, filter, signal, buy, exit; a worked GAPR trade; the safety limits; how the paper test is judged](img/smallcap-strategy.png)

## Switching it on (paper)

```bash
cd ~/path/to/taihoro-trader
git pull
docker compose build ibkr-trader
TRADER_STRATEGY_KIND=smallcap docker compose up -d
```

Or put `TRADER_STRATEGY_KIND=smallcap` in `.env`. Back to the opening-range strategy: remove it (default `orb`) and
run `docker compose up -d` again. One strategy runs at a time.

## The rules, in plain English

Every minute from 09:31 to 10:30 New York time:

1. **Scan** (every 5 minutes until 10:00): IBKR's `TOP_PERC_GAIN` scanner, US stocks priced 2-20 USD, at least
   500,000 shares traded, market cap under 2 billion USD. The top 5 rows that are US listings (NASDAQ, NYSE, ARCA:
   the same listings the configured symbols are pinned to) priced in USD are watched. OTC / pink sheets and foreign listings are dropped. Only ordinary company shares are watched: the
   scanner is asked for company shares (`CORP`), and each pick's IBKR stock type must be `COMMON`. ETFs such as
   2x leveraged funds (RKLX, OKLL on the first morning) gap just because their underlying moves, so they're skipped
   and listed in the Telegram message.
2. **Filter** each watched stock:
    - up at least 20% since yesterday's close
    - at least 500,000 shares traded in the premarket: **04:00 to 09:30**
    - price still between 2 and 20 USD
3. **Signal**: the first 1-minute bar after the open that *closes* above the premarket high (04:00 to 09:30), on at least the
   average volume of the bars before it. If an earlier bar already closed above it, the stock is skipped for the
   day: no chasing.
4. **Order**: a bracket, like every order this bot sends.
    - entry: limit 0.5% above the signal bar's close; **cancelled if not filled within 5 minutes**
    - stop: under the last three 1-minute lows, but never more than 6% below the entry
    - target: 2 x the risk
    - size: so the stop plus fees loses at most `max-loss-per-trade-usd` (60 USD now)
5. Anything still open is sold at 15:50 (12:50 on half days), as before.
6. **Several trades a day** (owner's choice, 2026-12-21), one position at a time:
    - up to **10 filled trades** a day; an entry that doesn't fill doesn't count
    - at most **20 orders** a day, filled or not (a backstop)
    - **one order per stock per day**: if it expires, that stock is done (no chasing)
    - no new order while the last entry is still waiting to fill
    - **daily loss stop**: no new trades once the day's closed trades have lost two full losses. The limit is **USD 120**, and
      the day ends once less than half a full loss (USD 30) of it is left, so 2 x 59.94 = 119.88 counts too
    - every order must fit in *settled* cash; in a cash account a sale only settles the next day, so with
      a small account expect 2-4 trades at most on a busy day
    - the weekly loss limit (USD 160) still applies on top

**Night trading doesn't count.** Since 6 December 2026 US shares also trade from 21:00 to 04:00 New York, and IBKR sends those minutes to the bot.
Until 26 December the bot also used the ones from midnight on. From then on only 04:00 to 09:30 counts, in the live bot, the virtual trades, the daily comparison and
every replay of saved prices. In the bot's logs of 22 to 24 December no premarket high came from the night. The night minutes are still saved in `data/history/`.

### Worked example (from the tests)

GAPR closed at 5.00 yesterday. Before the open it traded 600,000 shares and reached 6.50 (the premarket high).

| Time | Close | Volume | What the bot does |
|---|---|---|---|
| 09:30 | 6.45 | 50,000 | below 6.50: keep watching |
| 09:31 | 6.60 | 80,000 | first close above 6.50, volume above average: **signal** |

Up 32% since yesterday. Entry limit 6.64, stop 6.30 (the lowest 1-minute low since the open), target 7.32.
Risk 0.34 a share, so with 60 USD risk the bot buys about 170 shares (fees included). If it isn't filled by
09:37, the order is cancelled.

## Same safety rules

- Bracket orders only; one position at a time; daily trade limit and weekly loss limit as before.
- Flatten before the close, kill switch (`/pause`), and Telegram alerts work the same way.
- **One deliberate change to RiskGuard** (approved by the owner, 2026-12-21): in small-cap mode, a stock the scanner found may be traded **for that day
  only**, and only if it is a US listing priced in USD with an ordinary ticker (1-5 capital letters). In the
  opening-range mode nothing changes: only the `live: true` symbols can trade.
- **Paper only**: the bot refuses to start with `TRADER_STRATEGY_KIND=smallcap` in LIVE mode. Going live would be
  a deliberate code change after the paper test, not a setting.
- No AI call anywhere in the order path.

## What is recorded

Every scanner row, kept or dropped, goes to `data/scans/YYYY-MM-DD.csv`, and every evening the 1-minute bars of
those stocks are saved to `data/history/`. That builds our own small-cap history for a future backtest:
[HISTORY.md](HISTORY.md).


Every check of every watched stock goes to `data/smallcap/YYYY-MM-DD.csv`:

```
time_ny,symbol,exchange,last,gap_pct,premarket_volume,premarket_high,premarket_high_at,isin,country,qqq_trend,decision
09:32:15,GAPR,NASDAQ,6.60,32.0,600000,6.50,08:00,KYG1234A1012,KY,up,"SIGNAL: SMALLCAP GAPR: up 32.0% ..."
```

Three columns are **labels for the review, not rules** (added 21 Dec 2026, after Dom Mastromatteo's comments on
this year's small caps). After a few weeks they answer:

- `country` (first two letters of the ISIN: KY Cayman, VG British Virgin Islands, HK, CN, US ...): are the losers
  mostly Chinese / Cayman gappers, which halt and collapse? Empty if IBKR gives no ISIN. Also shown in the scanner
  message, e.g. "watching CSBR (US), MOBX (KY)".
- `qqq_trend`: `up` when QQQ closed above its 20-day average the day before, else `down`. Do breakouts only work
  in an up-trend?
- `premarket_high_at`: when the premarket high was set. Did the move already happen at 7-8 am?
- `vol_vs_avg_day` (added 22 Dec, from Dave Mabe's "Rel Vol"): volume traded today so far, premarket included, as
  a multiple of an average full day over the last 5 days. 3.0 = three normal days already. Is a big relative
  volume a better filter than our fixed 500,000 premarket shares?
- `likely_halts` and `last_halt_at`: pauses of 5+ minutes without trades since 09:30, which on a busy small cap
  almost always means a volatility halt. Do halting stocks lose (a halt can jump straight past the stop)?

## Top movers we missed (after the close)

At 16:15 New York (2:45 am IST) the bot asks IBKR's scanner for the day's 25 biggest gainers, with looser filters
than the trading scan (1-100 USD, 100,000+ shares, market cap under 10 billion), and writes
`data/review/DATE.csv`: each mover's change, close, high, volume, and whether the bot watched it (with its last
decision) or why not (price outside 2-20 USD, or not in the morning scan's top 5). Telegram gets one line:
"the bot watched 3 of today's 25 biggest gainers; biggest not watched: ...". This is Dave Mabe's daily review of
big movers, automated: it shows whether our filters skip the real runners. Copy it out with
`docker compose cp ibkr-trader:/app/data/review ./review-log`.

Nothing is filtered on them yet. A filter (for example: skip KY / VG / HK / CN) would be the owner's decision,
made from this data.

Copy it out with `docker compose cp ibkr-trader:/app/data/smallcap ./smallcap-log`.
The log covers the stocks the bot *didn't* trade, too. That is what lets us test the rules honestly after a few
weeks, instead of judging by the trades alone.

## How we judge it

- Run on paper for **4-6 weeks** (about 20-30 trading days), unchanged.
- Count: trades, win rate, average win vs loss in R, total after fees, worst day, how many entries didn't fill.
- Compare with the skipped candidates: did the "no chasing" and "weak volume" skips help or hurt?
- Go live only if it made money after fees **and** the result isn't down to one lucky day. Live would be the
  owner's switch, at a much smaller size, and only after 100 paper trades and two more tests: see the agreed
  [stop rules](STOP-RULES.md).

**Worse fills:** paper sells at exactly the stop price, real life often doesn't. A weekly report shows the results with stops selling 2 and
5 cents lower: [WORSE-FILLS.md](WORSE-FILLS.md).

**Exits:** whether a 3R target, or none, would do better than 2R is a separate test on the saved bars, with its pass marks written
before the results: [SMALLCAP-EXIT-TEST.md](SMALLCAP-EXIT-TEST.md).

**Signal:** whether the breakout beats buying a scanned stock at a random minute is tested the same way:
[RANDOM-ENTRY-TEST.md](RANDOM-ENTRY-TEST.md).

## Known gaps

- **Not yet run against the real IBKR scanner.** The first paper morning is the real test: check the wire log for
  `reqScannerSubscription` and the Telegram "watching ..." message.
- The scanner is asked for the market-cap limit in millions of USD (IBKR's unit). If the first scans come back
  empty, this is the first thing to check.
- Small caps halt often. A bracket's stop can fill far below the stop price after a halt or a gap. The paper fills
  will show how often.
- Paper fills are kinder than real fills on thin small caps. Treat the paper result as the best case.
- No backtest yet; the plan for one, with its pass marks, is in [SMALLCAP-HISTORY-TEST.md](SMALLCAP-HISTORY-TEST.md). Free 1-minute premarket history for past gappers is limited at IBKR, and a list of yesterday's
  gappers suffers from survivorship bias. The forward paper test is the honest check.
