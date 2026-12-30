# Watching the logs

Run everything from the project folder. **Ctrl+C stops watching.** It closes only the log view; the bots keep running.

## One app at a time

| App | Command |
|---|---|
| IBKR bot | `docker compose logs -f --tail 50 ibkr-trader` |
| IBKR connection | `docker compose logs -f --tail 50 ib-gateway` |
| Tiger bot | `docker compose --profile tiger-trader logs -f --tail 50 tiger-trader` |
| Tiger price collector | `docker compose --profile tiger logs -f --tail 50 tiger-collector` |
| Backup | `docker compose --profile backup logs -f --tail 50 backup` |
| "I'm here" | `docker compose --profile im-here logs -f --tail 50 im-here` |
| Fill check | `docker compose -f fill-check/docker-compose.yml logs -f --tail 50`, its report: `fill-check/now.sh` |
| Watcher | `watcher/status.sh` |
| Crypto simulator | `crypto-forward/status.sh` |
| Price download | `scripts/prices.sh logs` |

`-f` keeps showing new lines as they come in. `--tail 50` starts with the last 50; without it you get the whole log first.

## All of them together

Each line starts with the app's name:

```bash
docker compose --profile tiger --profile tiger-trader --profile backup logs -f --tail 20
```

## The most useful views

```bash
# only the IBKR bot's Telegram messages: the easiest to follow on a trading evening
docker compose logs -f --tail 200 ibkr-trader | grep taihoro.bot

# only the messages to and from IBKR and Telegram
docker compose logs -f --tail 200 ibkr-trader | grep taihoro.wire

# errors and warnings of all apps in the last 2 hours (stops by itself)
scripts/check.sh logs

# one trading day of everything, saved to reports/DATE.txt (stops by itself)
scripts/report.sh 2026-12-24
```

## Good to know

- **Times are New York time** for the bots and the IBKR connection. For IST add 10 h 30 min (9 h 30 min in US summer
  time): 09:30 in the log is 8:00 pm IST in winter. The backup app's own time stamps are in UTC (add 5 h 30 min).
- `>>>` is a message going out, `<<<` the answer coming back.
- Each app keeps its last 60 MB of log. Removing or rebuilding a container starts a new, empty log, so run
  `scripts/report.sh` first if you still need the old one.
- It is normal for the log to be quiet while the market is closed.
- Is something wrong? `scripts/check.sh` checks it for you ([GETTING_STARTED.md](GETTING_STARTED.md)).
