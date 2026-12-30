# taihoro-trader

**Easier to read as a website: <https://ksktechai.github.io/ibkr-trader/>** (all the guides, with a menu and search).

> **Personal experiment, not financial advice.** Paper trading only; no proven edge. Trading involves risk of loss.
> The IBKR TWS API jar is not included: download it from Interactive Brokers (see "IBKR API jar" below).
> MIT licence, see [LICENSE](LICENSE).

**All strategies on one page** (what each trades, when, how it exits, its limits and status):

![Strategies at a glance: small caps, opening range, monthly options spreads and same-day options spreads side by side](docs/img/strategies-at-a-glance.png)

A small, rules-based day-trading bot for US stocks on Interactive Brokers, with two strategies (one runs at a time):

- **Opening range** (`orb`, default): a breakout of the first 5 minutes on a fixed list of large stocks
  (SOXL, NVDA, AMD and others). Backtested over 3 years: no reliable edge. [docs/STRATEGY.md](docs/STRATEGY.md)
- **Small-cap gappers** (`smallcap`, **trading on paper since real-time prices arrived on 24 Dec 2026**): IBKR's scanner finds stocks up 20%+, and the bot
  buys the first clean break of the premarket high. Paper only. [docs/SMALLCAP.md](docs/SMALLCAP.md)

[![The small-cap strategy on one page: scan, filter, signal, buy, exit; a worked GAPR trade; the safety limits; how the paper test is judged](docs/img/smallcap-strategy.png)](docs/img/smallcap-strategy.png)

The small-cap strategy on one page ([full rules](docs/SMALLCAP.md), [the trading day in IST](docs/SCHEDULE.md)).

One Quarkus service plus IB Gateway, run with Docker Compose on a home lab.

**Options (experimental):** a separate, read-only collector saves daily option chains of 13 US stocks and ETFs from
Tiger Brokers for future options research ([docs/TIGER.md](docs/TIGER.md)), and a **paper-only** bot trades put
credit spreads on SPY, QQQ and IWM on Tiger's demo account: monthly spreads (options expiring in 30-45 days, held
2-4 weeks) and an optional same-day (0DTE) one ([docs/TIGER-TRADER.md](docs/TIGER-TRADER.md); pictures: [monthly](docs/img/options-explained.png),
[same-day](docs/img/options-sameday.png)). A Friday scorecard says, per strategy, whether it has passed the
paper-to-live gates yet (it starts as "not enough data").

**Backup (optional):** a separate container copies everything the bots collect to your own Google Drive after every trading day. Setup with
pictures: [docs/BACKUP.md](docs/BACKUP.md).

**Warned when the bot goes silent (optional):** a small helper lets Healthchecks.io warn you when the computer sleeps, is off, or the
IBKR bot is down or disconnected: [docs/IM-HERE.md](docs/IM-HERE.md).

**Were the paper fills possible? (optional)** After the close, a separate program compares every small-cap paper fill with the real market: [docs/FILL-CHECK.md](docs/FILL-CHECK.md).
**The week on one page:** `scripts/weekly-page.sh` ([docs/WEEKLY-PAGE.md](docs/WEEKLY-PAGE.md)). **A watcher (optional)** notices when a bot is stuck: [docs/WATCHER.md](docs/WATCHER.md).

**Is everything working?** Run `scripts/check.sh`: every read-only check in one go, with a pass/fail summary ([details](docs/GETTING_STARTED.md#checking-everything-with-one-command)).

**Setting up your own copy?** Start with **[docs/GETTING_STARTED.md](docs/GETTING_STARTED.md)**: step by step, with a check
after each step (also the place to point an AI assistant at).

> Status: **paper trading**. Verified against the paper gateway on 21 Dec 2026: connection, account, history,
> scanner and a full bracket order (placed, expired, alerted). First paper session on real-time prices: 24 Dec 2026. Without **real-time market data** it doesn't trade
> ([docs/MARKETDATA.md](docs/MARKETDATA.md)). Every day is compared with a backtest replay
> ([docs/RECONCILE.md](docs/RECONCILE.md)). Live trading is the owner's decision after weeks of paper results.
> Nothing here is financial advice.

## What it does

Each US trading day in the opening-range mode (New York time). Small-cap times, and everything in IST:
[docs/SCHEDULE.md](docs/SCHEDULE.md).

| Time | Step |
|---|---|
| 09:20 | Load yesterday's high/low/close and the average opening-range volume; send a "Ready" message with USD cash |
| 09:35 to 11:30 | Every 5 minutes, look for an **opening-range breakout** (long only) |
| on signal | Size the trade, run the risk guard, send **one bracket order** (entry + stop + target) to IBKR |
| 11:30 | An entry that has not filled expires at IBKR (and is cancelled by the bot as a backup) |
| 15:50 | Cancel open orders and close anything still held. Nothing is held overnight. **On half days (e.g. 24 Dec) this happens at 12:50**, 10 minutes before IBKR's actual close; holidays are skipped |
| 16:10 | Record realised P&L, send a Telegram summary, pause if the weekly loss limit is hit |
| 16:15 to 16:30 | Read-only learning: top movers vs what the bot watched, paper vs backtest, minute bars of every scanned stock and virtual trades ([docs/HISTORY.md](docs/HISTORY.md)) |
| Fri 16:40 | The week in one Telegram message (also `/week`) |

### Opening-range strategy
All must be true: today's open gapped up at least 1% over yesterday's close; price is above yesterday's high; the
5-minute opening range traded at least 1.5x its 14-day average volume; a completed 5-minute bar closed above the
opening-range high (first breakout bar only). Stop = opening-range low. No fixed target (held until the stop or 15:50).
**Plain-English explanation with a worked example: [docs/STRATEGY.md](docs/STRATEGY.md).**
**Daily-bar research with a locked test: [docs/RESEARCH.md](docs/RESEARCH.md)** (`RESEARCH=true`).
**Small-cap gapper scanner (paper test): [docs/SMALLCAP.md](docs/SMALLCAP.md)** (`TRADER_STRATEGY_KIND=smallcap`).
**What happens when, in IST and New York time: [docs/SCHEDULE.md](docs/SCHEDULE.md)** (colour infographic).
**Real-time market data is required: [docs/MARKETDATA.md](docs/MARKETDATA.md)** (delayed data = no trades).
**Paper vs backtest every day: [docs/RECONCILE.md](docs/RECONCILE.md)** (16:20 NY, or `/compare` in Telegram).

## Safety design

- **Risk guard** checks every order on its own (independent of the strategy): allowed instrument (exact symbol +
  US listing on ARCA, NASDAQ or NYSE + USD, so the Canadian BetaPro SOXL/SOXS can never be bought; only symbols
  marked `live: true`, or in small-cap mode a scanner pick approved for that day only), entry window, daily trade
  limit (1 for the opening range; 10 filled for small caps), no existing position, weekly loss limit, settled cash,
  max position size, worst-case loss including commissions.
- **Small-cap extras**: company shares only (no ETFs), one order per stock per day, entries expire after 5 minutes,
  USD 120 daily loss stop, and the mode guard refuses to start small caps on a live account.
- **Delayed data guard**: no trades when IBKR's bars are behind (no real-time subscription); one Telegram warning.
- **Brackets only**: the stop and target sit at IBKR from the moment of entry, so a crash of the bot never leaves a
  position unprotected. Both are good-till-cancelled: if the bot is offline at the close (Mac asleep, power or
  internet out), the position stays protected overnight; the next morning the bot reports it ("CARRIED
  OVERNIGHT"), cancels any of its orders left for shares no longer held, and sells the carried shares at that
  day's close-out.
- **Account check**: before every order and every close-out, the IBKR account must match the mode (paper IDs
  start with "D") and `trader.gateway.allowed-accounts` (required for live, and when the login sees several
  accounts). Anything else: no orders, one Telegram warning. `CHECK_ONLY=true` shows the verdict.
- **Selling before the close touches only the bot's own shares**: from 15:50 (12:50 on half days), every minute
  until done: cancel the bot's own stop and target for that stock (never a global cancel), sell only after IBKR
  confirms, and sell exactly what the bot bought today. Retries through disconnects and rejections, alerts if
  anything is left after the close. Your other holdings and manual orders are never touched. Bot orders carry the
  tag `taihoro` and are recovered from IBKR after a restart.
- **Restart recovery**: after every (re)connect the bot reads its orders and executions from IBKR and books what it
  missed; no new entry before that ([docs/RECOVERY.md](docs/RECOVERY.md)).
- **Mode guard**: refuses to start if paper/live and the gateway port disagree. Live needs mode LIVE + a live port +
  `TRADER_LIVE_CONFIRM=I_UNDERSTAND`.
- **Alerts**: Telegram reports every fill, target hit, stop-out, rejection (with IBKR's reason), unfilled entry,
  and a lost or restored IBKR connection (checked every 5 minutes on trading days).
- **Daily comparison**: after the close, the day is replayed with the backtest's rules and compared with what
  paper did (`/compare` any time). Read-only.
- **Kill switch**: `/pause` on Telegram, or the weekly loss limit, writes `data/PAUSED`. It survives restarts.
- **Journal**: `data/journal.jsonl` is append-only; daily and weekly limits are read from it, so a restart cannot
  reset them.
- **No exposure**: no ports published except the health check on `127.0.0.1:8080`. Secrets are Docker secrets,
  never in the repo. Telegram accepts commands from one chat ID only, and there is no order command.
- **No AI in the order path.** Rules decide; Claude only reviews logs and fills afterwards.

## Layout

Coloured architecture and sequence diagrams: **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**.


```
src/main/java/nz/co/ksktech/trader/
  config/      TraderConfig (@ConfigMapping, all settings)
  strategy/    OpeningRangeBreakout (pure logic, shared with the future backtest)
  risk/        PositionSizer, CommissionModel (IBKR Pro Fixed), RiskGuard
  safety/      ModeGuard, KillSwitch
  journal/     TradeJournal (JSONL)
  engine/      TradingEngine, TradingScheduler, ConnectionCheck
  broker/      BrokerGateway interface, sim/SimulatedBroker
  notify/      Telegram notifier and /status /pause /resume commands
src/ibkr/java/ IbkrBrokerGateway (built only with -Pibkr)
src/main/resources/application.yaml   every tunable number
```

## Run the tests / dry run (no IBKR needed)

```bash
mvn test                 # unit tests with the simulated broker
mvn -Pibkr test          # the same, plus the IBKR code against a stand-in gateway (needs lib/TwsApi.jar; every Docker build runs it)
mvn quarkus:dev          # starts with broker=sim; nothing is sent anywhere
```

## Home-lab setup

### 1. IBKR API jar
IBKR does not publish its Java API on Maven Central.
1. Download the **TWS API** (stable) from IBKR's API page. On macOS the installer puts it in
   `~/Applications/TWS API <version>/`.
2. Copy `source/javaclient/TwsApi.jar` to `lib/TwsApi.jar`. The jar is plain Java, so a copy from a Mac works on
   a Linux home lab. Its runtime dependency (protobuf-java 4.29.5) comes from Maven Central automatically.
3. Built and tested with **10.50.02**. For another version pass it on:
   `docker compose build --build-arg TWS_API_VERSION=x.y.z` (and `-Dtws-api.version=x.y.z` for Maven).

To build locally or in IntelliJ (one-time install of the jar into your local Maven repository):
```bash
mvn install:install-file -Dfile=lib/TwsApi.jar -DgroupId=com.interactivebrokers -DartifactId=tws-api -Dversion=10.50.02 -Dpackaging=jar
mvn package
```
The `ibkr` profile switches on by itself when `lib/TwsApi.jar` exists, so IntelliJ treats `src/ibkr/java` as source
after a Maven reload.

### 2. Secrets and settings
```bash
mkdir -p secrets
printf '%s' 'YOUR_PAPER_PASSWORD'  > secrets/ib_password.txt
printf '%s' 'YOUR_TELEGRAM_TOKEN' > secrets/telegram_token.txt
chmod 600 secrets/*.txt
cp .env.example .env              # set IB_USERNAME (paper username) and TELEGRAM_CHAT_ID
```
Telegram (token and chat ID): follow **[docs/TELEGRAM.md](docs/TELEGRAM.md)**, step by step.

### 3. Connection check (read-only, places no orders)
```bash
docker compose up -d ib-gateway
CHECK_ONLY=true docker compose run --rm ibkr-trader
```
Expect `[check] connected: true`, a USD cash figure that matches Client Portal, and recent SOXL/SOXS bars ending
`CHECK OK`.

### 4. Run on paper
```bash
docker compose up -d
docker compose logs -f ibkr-trader
curl -s localhost:8080/q/health
```
Telegram: `/status`, `/cash`, `/pause`, `/resume`, `/compare`, `/week` (see [docs/TELEGRAM.md](docs/TELEGRAM.md)).

### Reading the logs
```bash
docker compose logs -f ibkr-trader                                   # everything, live
docker compose logs -f ibkr-trader | grep taihoro.wire              # only traffic to/from Telegram and IBKR
docker compose logs -f ibkr-trader | grep taihoro.bot               # only the bot's Telegram messages
```
The other apps, all together, and time zones: **[docs/LOGS.md](docs/LOGS.md)**.
Logs are plain text by default; `LOG_JSON=true` in `.env` switches to JSON.
IBKR is not HTTP: the bot talks to IB Gateway over IBKR's socket protocol, so IBKR lines show the API call
(`reqHistoricalData`, `reqAccountSummary`, `placeOrder`, ...) and its answer rather than a URL.
Traffic lines look like `>>> [ibkr#req1023] reqHistoricalData SOXL@ARCA/USD ...` (going out) and
`<<< [ibkr#req1023] 78 bars, first ..., last ... (420 ms)` (coming back). Orders show as
`>>> [ibkr#order41] placeOrder entry BUY ...` followed by `<<< [ibkr#order41] status=Filled ...`.
The Telegram token is replaced with `***`; account numbers show only their last 4 characters.
To see the empty 15-second Telegram polls too, add `QUARKUS_LOG_CATEGORY__TAIHORO_WIRE__LEVEL: DEBUG` under
`trader.environment` in `docker-compose.yml`.

### Where the bot keeps its records
The journal and pause flag live in the Docker volume `trader-data` (it survives restarts and rebuilds):
```bash
docker compose exec ibkr-trader cat /app/data/journal.jsonl     # trade journal
docker compose exec ibkr-trader ls -la /app/data                # PAUSED appears here when paused
```
`docker compose down -v` would delete it; plain `down`/`up` keeps it.
The backup app copies it to Google Drive every trading day ([docs/BACKUP.md](docs/BACKUP.md)).

### Emergency stop
`/pause` on Telegram, or `docker compose stop ibkr-trader`. Open positions keep their stop and target at IBKR.
To close everything immediately, use the IBKR app.

### Keep the Mac mini running during US hours (20:00-03:00 IST)
- System Settings → Energy (or Battery → Options): **prevent automatic sleeping**, turn on **Start up
  automatically after a power failure**, and **Wake for network access**.
- Docker Desktop: **Start Docker Desktop when you sign in**; the containers restart by themselves
  (`restart: unless-stopped`).
- A small UPS (battery backup) covers short power cuts and router reboots.
- If the Mac is off at the close anyway, the stop and target stay at IBKR overnight (good-till-cancelled) and the
  bot cleans up the next morning; check IBKR's mobile app if you get no "Closed before the bell" message.

## Backtest (phase 2)

[![How the backtest works and what it has told us: download, replay, fill fairly, score, challenge; four honesty checks; results and decisions so far](docs/img/backtest-explained.png)](docs/img/backtest-explained.png)

Backtests are started **by hand** (below); a short daily replay also runs **on a schedule** at 16:20 NY. How the two fit
together: [ARCHITECTURE.md, diagram 11](docs/ARCHITECTURE.md#11-how-backtests-run-manual-and-scheduled).

Replays history through the **same** strategy, sizing, fee and risk code the live bot uses. It only reads data:
it never places orders. It can run while the live bot is running (it uses its own IBKR client id).

```bash
docker compose run --rm -e BACKTEST=true -e BACKTEST_DAYS=250 \
  -e TRADER_GATEWAY_CLIENT_ID=18 -e QUARKUS_SCHEDULER_ENABLED=false trader
```

- **Symbols:** every instrument in `application.yaml`. SOXL/SOXS are `live: true`; NVDA, AMD, MU, AVGO, TSM, ARM,
  SMCI, NBIS, PLTR and TSLA are `live: false` (backtest only, the bot never trades them). A symbol IBKR does not
  recognise is skipped and listed under "Problems" in the report.
- **Download:** about a year of 5-minute bars per symbol, one request per day with a 3-second pause
  (`BACKTEST_PACE_MILLIS`). New symbols take **about 15 minutes each** (roughly 2.5 hours for ten); symbols already
  in the cache are not downloaded again. If the log shows pacing errors, re-run with `-e BACKTEST_PACE_MILLIS=10500`:
  finished days stay cached, so nothing is lost.
- **Two exit styles**, both reported: `fixed-2R` (the live bot's bracket) and `scale-out` (the Humbled Trader blog:
  a third sold at 0.75R, stop to break-even at 1R, then a trailing stop under 5-minute swing lows; backtest only).
- **Skill or luck check:** the same number of trades at random days, symbols and times (same stops, sizing and
  fees), 200 times. The report says what share of those random runs the strategy beat; aim for about 95%.
- **Report:** all symbols together (one trade a day, as the bot would trade), then a table with each symbol on its
  own. Trades are saved as `trades-fixed-2R-*.csv` and `trades-scale-out-*.csv`.
- **Honesty checks (since 23 Dec 2026):** a Monte Carlo line (whole weeks of trades resampled 2,000 times: the cautious
  average per trade and a bad-case drawdown) and "would just holding SPY have done better?" over the same dates.
- **Range-breakout study:** `-e BACKTEST_STUDY=range` tests the IWM opening-range idea instead (rules fixed in
  advance, train/test split): [STRATEGY.md](docs/STRATEGY.md#range-breakout-study-research-only-pre-registered-23-dec-2026).
- Results: printed at the end, sent to Telegram, and saved in the data volume:
  ```bash
  docker compose run --rm --entrypoint sh ibkr-trader -c 'ls /app/data/backtest; cat /app/data/backtest/report-*.txt'
  ```
- Fill rules are deliberately cautious: stop before target when a bar touches both, slippage on stops and market
  closes, entries only fill if the price comes back to the limit, one trade a day, weekly loss limit applied.
- Read it with care: one year of one strategy is a small sample, and a backtest cannot show queue position,
  partial fills or gaps between bars. Paper trading is the next check.

## Health and versions
- `docker compose ps` shows the ibkr-trader as healthy or unhealthy (checked every 60 s).
- IB Gateway is pinned to `ghcr.io/gnzsnz/ib-gateway:10.50.1l`. If that tag cannot be pulled, set
  `IB_GATEWAY_IMAGE=ghcr.io/gnzsnz/ib-gateway:stable` in `.env`.
- Every push to GitHub runs the unit tests (`.github/workflows/ci.yml`).

## Going live (phase 4, only after 3-4 weeks of good paper results)
1. Account type changed to **Cash**; USD converted; a separate IBKR user for the bot (trade only, no transfers).
2. In `.env`: `IB_USERNAME` = bot user, `IB_TRADING_MODE=live`, `TRADER_MODE=LIVE`, `TRADER_GATEWAY_PORT=4003`,
   `TRADER_LIVE_CONFIRM=I_UNDERSTAND`; live password in `secrets/ib_password.txt`.
3. Set order size limits in IBKR's own precautionary settings as a second safety net.
4. Approve the login on IBKR Mobile when asked (usually weekly).

## Roadmap
- Phase 2: run the backtest (built) and decide whether the rules are worth paper trading.
- Phase 3: 3-4 weeks unattended paper trading; weekly review.
- Phase 4: live with a small amount, only after a strategy has passed its tests.
