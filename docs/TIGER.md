# Tiger Brokers option-chain collector (optional, read-only)

**What it does:** every US trading day at 15:30 New York time it saves the option chains of a watchlist (bid, ask,
volume, open interest, implied volatility and the Greeks) to CSV files. After a few months that is your own option
price history, which is otherwise hard and expensive to get, to backtest an options strategy on.

The watchlist (since 22 Dec 2026): SPY, QQQ, IWM, NVDA, TSLA, AAPL, MU, AMD, AMZN, MSFT, INTC, SOXL, NBIS: the
most-traded US options plus two volatile names to study. Change it with `TIGER_SYMBOLS` (below).

**What it never does:** place, change or cancel an order. There is no order code in it at all, and a test fails the
build if any appears. It can't touch your money.

**Do you need it?** Only if you have a Tiger Brokers account and want to research options later. The IBKR trading bot
doesn't need it, and nothing breaks if you skip this page.

It is a separate small Java 21 program in `tiger-collector/` with its own container. Tiger's SDK brings old library
versions that clash with Quarkus, so the two are kept apart: if Tiger's side breaks, the trading bot isn't affected.

## What you need

| | Cost | Notes |
|---|---|---|
| A Tiger Brokers account with the **Option** trading permission | free | Must be funded. Check under Account → Trading Permissions in the Tiger Trade app |
| Tiger OpenAPI developer access | free | Step 1 below |
| **Option L1 Real-time Data** for the API | about USD 2/month | Step 2. Bought separately from the app's own quotes |
| Docker, and this repo already set up | free | [GETTING_STARTED.md](GETTING_STARTED.md) |

You do **not** need Nasdaq Basic (about USD 41/month) or the developer "Add-on Subscription" (USD 99+/month). Without
Nasdaq Basic the collector uses Tiger's free 15-minute-delayed SPY/QQQ price, which is only used to pick the strikes
near the money; the option prices themselves are real-time.

About 20 minutes in total.

## Step 1: get API access and the config file

1. Go to Tiger's OpenAPI site, **developer.itigerup.com**, and sign in with your Tiger account (it sends an SMS code).
2. Fill in the short developer survey and accept the API agreement.
3. Open **Developer Information**. Under the OpenAPI configuration click **Download**, choose **Demo Account**
   (Tiger's name for paper trading), and save the file.

The file is called something like `tiger_openapi_config_demo.properties`. It contains your Tiger ID, licence, demo
account and **private key**. Treat it like a password:

- don't paste it into a chat, an email or an AI tool, and don't commit it;
- don't screenshot the Developer Information page while the keys are visible. If you ever do, click **Regenerate**
  on that page and download the file again (the old key stops working).

## Step 2: buy the API options data

API quotes are sold separately from the quotes you see in Tiger's apps.

1. In the **Tiger Trade phone app**: **My → Market Data**, then the **API** tab (not the app tab).
2. Choose **Option L1 Real-time Data** (US options), and pay. A longer period is cheaper per month; 365 days means you
   only think about it once a year. Put a reminder in your calendar for the renewal date.
3. Wait 5-10 minutes before Step 4: it takes a little while to become active.

## Step 3: put the file where the collector reads it

In the repo folder on the computer that runs the bot:

```bash
mkdir -p secrets
mv ~/Downloads/tiger_openapi_config*.properties secrets/tiger_openapi_config.properties
chmod 600 secrets/tiger_openapi_config.properties
```

The name must be exactly `secrets/tiger_openapi_config.properties`. `secrets/` is in `.gitignore`, so git never
picks it up. No `.env` settings are needed.

## Step 4: connection check (read-only, about a minute)

```bash
docker compose --profile tiger build tiger-collector
CHECK_ONLY=true docker compose --profile tiger run --rm tiger-collector
```

A good result ends with `CHECK OK` and looks like this (prices will differ):

```
[check] quote permissions: [aStockQuoteLv1, usOptionQuote]
[check] SPY last 731.48 (delayed quote: no Nasdaq Basic, fine) at 2026-12-21T16:00-05:00[America/New_York]
[check] SPY expiries within 45 days: [2026-12-22, 2026-12-23, ...]
[check] SPY 2026-12-22: 346 options, 242 near the money, e.g. OptionQuote[underlying=SPY, ...]
[check] CHECK OK
```

`usOptionQuote` in the first line is the data you bought in Step 2. If the check fails, see
[If something goes wrong](#if-something-goes-wrong).

## Step 5: start it

```bash
docker compose --profile tiger up -d tiger-collector
```

That's it. It looks at the clock every 30 seconds and saves each snapshot at its time. It restarts by itself after a reboot, like the trader.

- **The computer slept or was off:** a same-day snapshot is still taken up to 10 minutes late, the daily one up to 25 minutes. After that it isn't taken, because its prices belong to another
  moment. You get one WARNING that names what is missing, also for whole days, up to a week back.
- **Nothing is taken twice.** What was done is written to `/app/data/snapshots/DATE.csv`, one line per symbol. After a restart only the missing symbols are asked for. A file that is there without its line (the power went in between) counts as taken. A line cut off by a
  crash is set aside in `DATE.csv.cut-off`.
- **A missed snapshot is always told**, also when the next one is due at that moment, and also after a crash. Telegram itself can fail: the independent watcher looks at the same records.
- **File names** of same-day snapshots carry the planned time, e.g. `SPY-1030.csv`. When it was really taken stands in every row (`snapshot_ny`).
- `/app/data/snapshots/plan.csv` says what is planned, written at every start. It holds no secret.
- Before 29 December 2026 it waited in one go until the next snapshot. That wait stood still while the computer slept: on 28 December 10:30 and 11:00 were lost, and 13:00 came at 14:02.
 A plain `docker compose up -d` does **not** start it; it only runs with
`--profile tiger`.

If Telegram is set up for the trader, you get one line after each snapshot:

```
Tiger options 2026-12-22: SPY 480 options, 31 expiries; QQQ 420 options, 30 expiries
```

On a US market holiday it says `skipped: no trade today`.

## Checking on it

```bash
docker compose logs -f tiger-collector                 # everything
docker compose logs -f tiger-collector | grep tiger#   # only the requests to Tiger
docker compose --profile tiger exec tiger-collector ls /app/data/options   # saved days
```

Every request to Tiger is logged, never the key or account:

```
>>> [tiger#3] optionChain SPY [2026-12-22, 2026-12-23, 2026-12-24]
<<< [tiger#3] 3 expiries, 1040 options (420 ms)
```

## What is saved

`data/options/YYYY-MM-DD/SYMBOL.csv` in the `tiger-data` Docker volume, one row per option: expiries up to 45 days
away, strikes within 10% of the underlying price.

```
snapshot_ny,underlying,underlying_price,price_source,expiry,days,strike,right,bid,ask,mid,last,volume,open_interest,iv,delta,gamma,theta,vega,multiplier
2026-12-22T15:45,SPY,600,delayed,2026-12-22,0,560,PUT,2,2.2,2.1,1,10,100,0.2,-0.5,0.01,-0.05,0.1,100
```

**Don't use `iv`, `delta`, `gamma`, `theta` and `vega` from these files for anything during the day:** Tiger's greeks and
volatility stay the same all day (found 24 Dec 2026). Work them out from bid/ask instead, as the trader does
([TIGER-TRADER.md](TIGER-TRADER.md#delta-comes-from-live-prices-2026-12-24)). On half days (13:00 close) the daily
snapshot runs at 12:30 and the 13:00 and 15:00 ones are skipped. Before 25 Dec 2026 they weren't: the 13:00, 15:00
and 15:30 files of 24 Dec 2026 were saved after the market had closed.

`price_source` says whether the underlying price was `realtime` or `delayed`.

**Tiger's limits:** delayed stock prices are limited to 10 a minute for the whole Tiger account, shared by the
collector and the paper trader. The collector spaces them at least 12 seconds apart and, if Tiger still says
"rate limit", waits a minute and tries again (up to 3 times). On 22 Dec 2026, before this, 6 of the 13 symbols
(AMD, AMZN, MSFT, INTC, SOXL, NBIS) failed at 15:30 for that reason. Once Tiger refuses a real-time stock quote
(no stock quote subscription), both programs stop asking and use the delayed price, so the log stays quiet.

**Same-day snapshots (since 22 Dec 2026):** SPY, QQQ and IWM also get a small snapshot at 10:30, 11:00, 13:00 and
15:00 New York (9:00 pm, 9:30 pm, 11:30 pm and 1:30 am IST): only the options expiring that day, strikes within 5%,
saved as `data/options/YYYY-MM-DD/intraday/SYMBOL-1030.csv` (same columns). The daily 15:30 file can't show what a
same-day trade would have got at 10:30 or how it moved before 15:45; these can. They send no Telegram message, and
they don't grab the quote permission up front, so they don't knock the paper trader off it during its entry window.

## Settings (optional, in `.env`)

| Setting | Default | Meaning |
|---|---|---|
| `TIGER_SYMBOLS` | the 13 above | Underlyings to save, comma-separated |
| `TIGER_MAX_DAYS` | `45` | Furthest expiry, in days |
| `TIGER_STRIKE_RANGE` | `0.10` | Strikes within ±10% of the price |
| `TIGER_SNAPSHOT_TIME` | `15:30` | New York time of the daily snapshot (always 12:30 on half days) |
| `TIGER_SAMEDAY_SYMBOLS` | `SPY,QQQ,IWM` | Underlyings for the same-day snapshots |
| `TIGER_SAMEDAY_TIMES` | `10:30,11:00,13:00,15:00` | New York times of the same-day snapshots; set it empty to turn them off |

Requests are paced (1.5 s apart, 3 expiries each) to stay inside Tiger's rate limits; each symbol takes about a
minute, so 13 take about 13 minutes: that is why the snapshot starts at 15:30, to finish before the 16:00 close.

## Good to know

- **One device at a time.** Tiger gives real-time quotes to one device at a time. The collector takes them just before
  each snapshot, so the Tiger app on your phone or computer may lose live quotes at 15:30 New York time and take them
  back when you next open it. That's normal.
- **Licence name.** Your licence on the developer page may be a name the SDK (2.7.7) doesn't know (some regional
  licences). It then uses its default settings, which work; the check in Step 4 proves it.
- **Time zones.** 15:30 New York is 2:00 am in India and 9:30 am in New Zealand (during NZ summer time) the next
  day. The times move by an hour when US daylight saving starts or ends.

## If something goes wrong

| Message | What it means | Fix |
|---|---|---|
| `permission denied ... US OPT quote market` | The API options data isn't active | Buy it (Step 2), on the **API** tab, then wait 5-10 minutes |
| `permission denied (US market)` on the SPY price | No real-time stock data for the API | Nothing to do: it falls back to the free delayed price. Only a problem if the check stops there; then update to the latest code |
| `quote permissions: []` | The data was bought on the app tab, or for another account | Check **My → Market Data → API** shows Option L1 as active |
| Error about the private key, sign or `tiger_id` | Old or damaged config file (for example after Regenerate) | Download the Demo config again (Step 1) and repeat Step 3 |
| `Is a directory` / file not found for `tiger_openapi_config.properties` | The file wasn't in `secrets/` when Docker started, so Docker made an empty folder with that name | `rm -r secrets/tiger_openapi_config.properties`, then repeat Step 3 |
| Telegram says `skipped: no trade today` on a weekday | A US market holiday | Normal: nothing to save that day |
| No Telegram line at all | Telegram isn't set up, or the token file is missing | The snapshot still runs; check `docker compose logs tiger-collector` |

## What comes next

1. **Paper trading (built 22 Dec 2026):** a separate bot trades put credit spreads on SPY, QQQ and IWM (one per symbol) on Tiger's demo
   account: [TIGER-TRADER.md](TIGER-TRADER.md). It refuses to run on a real account.
2. A backtest on the saved option chains, with the same honesty checks as the stock backtest, to compare with the
   paper results after a few months.

Personal experiment, not financial advice. Options can lose money quickly; strategies that win often can still lose
far more on a bad day than they make on a good one.
