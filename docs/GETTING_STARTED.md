# Getting started (your own copy)

Setting this bot up for yourself, by hand or with an AI coding assistant such as Claude. Follow the steps in order:
each one ends with a check, so you know it worked before going on. Nothing here places a real-money order.

> **Personal experiment, not financial advice.** Paper trading only; no proven edge. Read
> [STRATEGY.md](STRATEGY.md) and [SMALLCAP.md](SMALLCAP.md) to see what the bot does, and the backtest results, before
> running it.

## What you need

| Thing | Why | Cost |
|---|---|---|
| A computer that stays on during US market hours (Mac, Linux or Windows with Docker Desktop) | The bot and IB Gateway run in Docker | |
| An **Interactive Brokers** account with a **paper trading** login | The bot trades the paper account | Free; real-time data needs a funded live account |
| The **TWS API** from IBKR (`TwsApi.jar`) | IBKR's licence doesn't allow sharing it, so it isn't in this repo | Free |
| Java 21 and Maven (only to run the tests or build outside Docker) | | Free |
| A **Telegram** bot (optional) | Alerts and commands; without one, messages only go to the log | Free |
| A **Google account** (optional) | Daily backup of everything the bots collect | Free |
| **Real-time US market data** on the live account, shared with paper | Without it bars arrive ~15 minutes late and the bot refuses to trade | About USD 14.50 a month |

## Step 1: try it with no IBKR at all

```bash
git clone <this repo> && cd <repo>
mvn test                 # all tests run against a simulated broker
mvn quarkus:dev          # starts with the simulated broker; nothing is sent anywhere
```
**Check:** `BUILD SUCCESS`. You can read and change the rules from here on without any IBKR setup.

## Step 2: the IBKR API jar

1. Download the **TWS API** (stable) from https://interactivebrokers.github.io and accept IBKR's licence.
2. Copy `source/javaclient/TwsApi.jar` from the download to `lib/TwsApi.jar` in this repo. Never commit it
   (`lib/*.jar` is in `.gitignore`).
3. Built and tested with **10.50.02**. For another version: `docker compose build --build-arg TWS_API_VERSION=x.y.z`.

**Check:** `ls lib/TwsApi.jar` shows the file.

## Step 3: secrets and settings

```bash
mkdir -p secrets
printf '%s' 'YOUR_PAPER_PASSWORD'  > secrets/ib_password.txt
printf '%s' 'YOUR_TELEGRAM_TOKEN' > secrets/telegram_token.txt    # optional, see TELEGRAM.md
chmod 600 secrets/*.txt
cp .env.example .env    # set IB_USERNAME (your PAPER username) and TELEGRAM_CHAT_ID
```
`secrets/` and `.env` are in `.gitignore`: never commit them, never paste them into a chat. Telegram setup:
[TELEGRAM.md](TELEGRAM.md).

**Check:** `git status` does not list `secrets/` or `.env`.

## Step 4: real-time market data

In Client Portal, logged in with your **live** username: Settings → Market Data Subscriptions → the cog on
"Subscriptions" → North America → tick **US Securities Snapshot and Futures Value Bundle** and **US Equity and Options
Add-On Streaming Bundle** (non-professional). Then Settings → Paper Trading Account → share real-time market data
with the paper user: **Yes**. Details and checks: [MARKETDATA.md](MARKETDATA.md).

You can skip this at first: the scanner log, minute-bar history and virtual trades work on delayed data
([HISTORY.md](HISTORY.md)); only paper trading itself needs real-time data.

## Step 5: connection check (read-only)

```bash
docker compose build ibkr-trader
docker compose up -d ib-gateway        # approve the 2FA prompt in the IBKR Mobile app
CHECK_ONLY=true docker compose run --rm ibkr-trader
```
**Check:** `[check] connected: true`, a USD cash figure that matches Client Portal, the account check passes (paper
account IDs start with "D"), recent bars, and `CHECK OK`. This step never places, changes or cancels an order.

## Step 6: run on paper

Pick a strategy in `.env`: `TRADER_STRATEGY_KIND=smallcap` (scanner gappers, [SMALLCAP.md](SMALLCAP.md)) or leave it
out for the opening-range strategy ([STRATEGY.md](STRATEGY.md)).
```bash
docker compose up -d
docker compose logs -f ibkr-trader
```
**Check:** a "started" and, at 09:20 New York time, a "Ready for ..." message on Telegram. Times of every job:
[SCHEDULE.md](SCHEDULE.md). Stop any time with `/pause` on Telegram or `docker compose stop ibkr-trader`.

## Optional: options data from Tiger Brokers

A separate, read-only container saves option chains of a watchlist (SPY, QQQ and 11 more) every weekday for a future options backtest. It needs a
Tiger account with options, API access, and Tiger's "Option L1 Real-time Data" for the API (USD 1.99/month). Setup
and check: [TIGER.md](TIGER.md). Skip it if you don't use Tiger: nothing else depends on it.

## Optional: daily backup to Google Drive

The scanner lists, saved prices and trade records can't be downloaded again. A separate container copies them to your own Google Drive after every trading
day. About 20 minutes to set up, with pictures: [BACKUP.md](BACKUP.md). Worth doing within the first weeks: the data is what later backtests need.

## Step 7: keep it honest

- Read the daily paper-vs-backtest comparison ([RECONCILE.md](RECONCILE.md)) and the Friday weekly summary.
- Change rules only with tests, and backtest a change before trusting it ([STRATEGY.md](STRATEGY.md)).
- The bot refuses small caps on a live account, and live trading needs its own checks: see "Going live" in the
  README. Judge on several weeks of paper results first.

## Using an AI assistant on this repo

[CLAUDE.md](https://github.com/ksktechai/ibkr-trader/blob/main/CLAUDE.md) holds the rules any assistant must follow here (the "Non-negotiables"): never weaken a
safety check without the owner's OK, no AI in the order path, never place orders on a live account from a dev
session, never print or commit credentials, tests with every change. In your copy, **you are the owner**. Its
"Current status" section is the original author's history; replace it with your own as you go.

A good first prompt: *"Read CLAUDE.md and docs/GETTING_STARTED.md, then walk me through setting this up on paper,
one step at a time, checking each step before the next."*

How the pieces fit together: [ARCHITECTURE.md](ARCHITECTURE.md).

## Checking everything with one command

`scripts/check.sh` runs every read-only check and ends with a pass/fail summary; it places, changes and cancels no
orders. Run it from the repository folder:

```bash
scripts/check.sh            # everything: containers, health, disk, IBKR, Tiger trader, Tiger collector
scripts/check.sh status     # just containers, health endpoint and Docker disk use
scripts/check.sh ibkr       # IBKR connection check (uses client ID 18, so the running bot keeps 17)
scripts/check.sh tiger      # Tiger trader check, with the scorecard
scripts/check.sh collector  # Tiger collector check
scripts/check.sh data       # after the open: is IBKR data real-time or still delayed?
scripts/check.sh logs       # recent errors and warnings from every container
```

To send a day's run for review, run `scripts/report.sh` the next morning (IST): it writes everything about the
latest New York trading day (health, the logs of every container without the repetitive noise, and the day's
trades, positions, scans, virtual trades and saved option chains) to `reports/<date>.txt`. Read-only, no keys in it;
`reports/` is gitignored. `scripts/report.sh 2026-12-22` reports a given day.

If the IBKR check fails with error 162, the live account is logged in somewhere else (website, phone app, TWS):
log out everywhere and run it again. The script says so too.

## After a Docker update or a restart of the computer

**Once, on a Mac or Windows:** in Docker Desktop, Settings, General, tick **"Start Docker Desktop when you sign in"**.
Without it nothing comes back after a restart, because Docker itself isn't running. It starts only the containers that
were running; stopped ones from other projects stay off unless their restart rule is `always`.

Then the containers start again by themselves once somebody has signed in (tried 25 Dec 2026: all five came back). If the
computer asks for a password, a power cut leaves the bots off until someone types it. Turning that off means turning off
the disk's encryption too, so keeping the password is the safer choice.

After a Docker Desktop **update** they can stay stopped (seen 24 Dec 2026). Always look, and start them if needed:

```bash
scripts/check.sh status          # every container should say "Up"
docker compose --profile tiger --profile tiger-trader --profile backup up -d   # leave out what you don't use
```

It is safe to run when everything is already up. Afterwards send `/status` to the bot: it should say "connected". Right after a
restart the check can say `FAIL health ... broker DOWN`: the bot was faster than IB Gateway's login. `/status` makes it
connect at once; on trading days it also tries by itself every 5 minutes from 08:00 New York.
Update Docker outside US market hours.

## The IBKR bot's new name

Its container was called `trader` until 25 Dec 2026 and is now `ibkr-trader`. Only for copies set up before that date.
The data is in the volume `trader-data`, which keeps its name and isn't touched. Remove the old container **before**
`git pull`, while Docker Compose still knows it:

```bash
docker compose rm -sf trader                  # stops and removes the old container, not the data
git pull
docker compose up -d --build ibkr-trader
```

Pulled already? Then remove it with `docker rm -f taihoro-trader-trader-1` (the name `docker ps` shows), and start the new one.

## If Docker runs out of disk space

Symptom: the trader restarts over and over with "data folder is not writable: /app/data (No space left on device)".
Docker Desktop keeps everything in one virtual disk of fixed size, and every `--build` leaves old images and build
cache behind. Free space without touching your data:

```bash
scripts/free-disk.sh             # build cache + unused images; shows usage before and after
docker compose --profile tiger --profile tiger-trader --profile backup up -d   # leave out what you don't use
```

Never add `--volumes` to a prune command: the volumes hold the journal, trades and saved history. Container logs are
capped at 60 MB each (docker-compose.yml). If it keeps filling up, raise the disk limit in Docker Desktop
(Settings, Resources).
