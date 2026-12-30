# crypto-forward: the C2 forward simulator

Simulates the breakout idea C2 on public prices, day by day. Rules: [docs/CRYPTO-C2-FORWARD.md](../docs/CRYPTO-C2-FORWARD.md). **No account, no key, no order code.** It shares no container, network, storage or
setting with the IBKR and Tiger bots.

**State: reviewed and merged on 29 December 2026; the owner approved the start the same day.** Real answers were read once, on 29 December 2026, with `look`. The Docker image was built and tried on the owner's Mac the same day (below).

## What is where

| File | Job |
|---|---|
| `Settings` | Every fixed figure. A change is a new version, and a running journal refuses it |
| `PublicHttp` | The only connection: GET to six public price addresses, no redirects, answers saved first |
| `PublicMarket` | Reads Kraken's and Binance's answers. Anything unexpected is an error |
| `Engine` | What is due now: closes, decisions, past fills, quotes, balances |
| `Ledger`, `Book` | The sums and the accounts, rebuilt from the journal. The rule itself comes from `crypto-research` |
| `Journal` | One line per event, forced to disk, each only once |
| `Audit`, `second-opinion/check_journal.py` | Work the whole journal out again, in Java and apart from it in Python |
| `SmallOffers` | What waiting did when the best price offered too few coins. Made afterwards |
| `Report`, `Messages` | Tables; Telegram texts as files. There is no code that sends them |

## Commands

```
cd crypto-forward && mvn package
J="java -cp target/crypto-forward.jar:target/lib/* nz.co.ksktech.cryptoforward.Main"
$J look   FOLDER                    # asks each public question once, starts nothing
$J replay PRICES FOLDER             # the past, 2018 to September 2026, through the same engine
$J audit  JOURNAL                   # every decision, fill and balance again
$J export JOURNAL FOLDER            # tables and REPORT.md
$J small  JOURNAL RAW FOLDER        # orders that met offers that were too small; RAW holds the saved answers
python3 second-opinion/check_journal.py JOURNAL
```

**The replay as an example:** with the files of `scripts/crypto-download.sh`, C2-15 with past costs is worth USD 1,703.13 at the close of 30 September 2026. The old study sold everything at that close: less the last sale's costs that
is its 1,702.74. `mvn test` leaves a second example in `target/demo`: twelve **invented** days with quotes, bad quotes, an outage and a restart.

## Starting it (with the owner's yes)

```
cd ~/google-ai/taihoro-trader
CRYPTO_FORWARD_APPROVED=yes docker compose -f crypto-forward/docker-compose.yml up -d --build
docker compose -f crypto-forward/docker-compose.yml logs --tail 50
```

- The first decision is for the next midnight UTC (5:30 am in India). Orders wait until 01:00 UTC (6:30 am).
- Without the approval it stops at once and writes nothing.
- How is it doing: `crypto-forward/status.sh`. It shows the container, the storage, the version, the last decision and the alerts, checks the journal, and copies it to `reports/crypto-forward/`.
- **After the computer or Docker was off it doesn't come back by itself.** Go on with `docker compose -f crypto-forward/docker-compose.yml start`, once the internet works. Not with `up`: without the approval in front that would replace
  the container by one that refuses to start.
- Stop: the same command with `stop`. Never `down -v`: that deletes the journal.
- Read the journal: `docker compose -f crypto-forward/docker-compose.yml cp crypto-forward:/data ./reports/crypto-forward`, then `audit`, `export` and `small`.

## The Docker image

`crypto-forward/check-image.sh [JOURNAL]` builds the image and tries it. It gives no approval, the containers have no network, and its test storage is taken away at the end.

**Results on the owner's Mac, 29 December 2026, with the commits `4ed16c0`, `1ee458f` and `e30d3d7`: all 8 checks passed, and the simulator was not started.** The image builds with all tests; it refuses to start without the approval and writes nothing; it doesn't run as root; it can
write its storage and nothing else; a new container finds what the last one wrote; a journal reads the same in two containers (768 decisions, 96 fills, 352 daily balances). The image of a later commit must be checked again before a start.

## When something is wrong

| What it says | Meaning | What to do |
|---|---|---|
| `other settings` | The program is newer than the journal | Keep the journal, start a new one in a new storage |
| `doesn't add up`, `two different events` | The journal was changed or damaged | Don't start. Keep the file and look with `audit` |
| `another program is using this journal` | It runs twice | Stop one |
| `no usable answer since` | One kind of request has only failed for 15 minutes. The others go on | Nothing: past fills are caught up, quote orders of a finished day are missed |
| `no usable close` | A day without a price, or no usable answer until 00:55 UTC | Nothing: no decision for that coin that day, and no purchase of it for 20 days |
| `no hourly prices for` | No usable answer until 00:55 UTC of the next day | Nothing: the orders at past prices of that day are missed |
| `the answers can't be saved` | The disk is full or can't be written | Make room, then start it again |
| `the clocks don't agree` | The Mac's clock is off by more than 10 seconds | Set the time automatically |

After a stop it goes on where the journal ends. The computer being off costs quote orders, never the journal.

## Known limits

- Kraken's fee is a setting: its price interface no longer reports it. Check kraken.com/pro/fees now and then. Binance's fee is second-hand.
- Only the best price level counts. A larger order that would eat through several levels is skipped, not estimated. `skip.csv` has one line per rejected quote and account, not per order; `small` counts orders.
- Binance's order book has no time of its own. Its age is judged by the answer's speed and the server's clock.
- If the program stops between reading a quote and the last account's fill, the remaining accounts use the next quote.
- While a market doesn't answer, each of its requests can take 10 seconds. The other market's quotes are then read a little less often than every 30 seconds.
- The check of a journal proves the sums and that no purchase used later money. It doesn't prove that no better quote came earlier.
- The backup app doesn't copy this journal yet.
