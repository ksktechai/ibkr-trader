# The watcher

**Status: built and tested with invented files. On 29 December 2026 it also read the real records once, with nothing sent. It does not run all the time yet.** First comes a week in which it sends nothing and only writes down what it would have sent.

Each bot reports its own trouble. A bot that is stopped, asleep or stuck can't. The watcher is a small program of its own that looks at what the bots leave behind and asks: was the work done?

## What it can't do, on purpose

| | How it is kept apart |
|---|---|
| Trade | No broker login, no broker library, no order code |
| Change a bot | The bots' storages are connected read-only. It writes only to its own |
| Start, stop or restart anything | No access to Docker |
| Take a command | It never reads from Telegram, and nothing can connect to it |
| Give away a key | In the silent week it has none. Later only its own two: its own Telegram bot and its own check at Healthchecks.io |
| Say a price, an amount or an account number | Its messages name strategies, stocks and what is missing |

`IsolationTest` checks these points in the code and the settings.

## What it watches

Times are New York's, C2's are UTC. Weekends, holidays and half days are known.

| | Wrong when | Told after | Level |
|---|---|---|---|
| **IBKR bot** | Its health page doesn't answer or says "not connected", 08:00 to 17:00 | 10 minutes | Urgent |
| | Shares bought and not sold, 5 minutes after the close | At once | Urgent |
| | No new small-cap check for 10 minutes, 09:42 to 10:30. Not judged after an order, while paused, or with nothing on the list | 2 minutes | Warning |
| | **Late prices:** in the last 3 minutes every checked stock's prices were late | At once | Warning |
| | No summary of the day at 16:30, no minute prices at 18:00 | At once | Warning |
| **Tiger trader** | It halted itself | At once | Urgent |
| | No sign of life for 10 minutes, day and night | 5 minutes | Urgent in market hours with a spread open (or if that isn't known), else a warning |
| | It lives, but no check went well for 10 minutes, 09:46 until 10 minutes before the close | 5 minutes | The same |
| | **No usable prices** for the open spread: its own two options had no bid and ask in the trader's own check for 15 minutes, or the same four prices for 30. How old a quote really is can't be measured | 5 minutes | Warning |
| **Collector** | A planned snapshot isn't there, or a planned symbol is missing in it, 15 minutes after its time (the daily one 30). What is planned comes from the collector's own `plan.csv`. A symbol skipped with a reason is fine | At once | Warning |
| | It has left no plan | 5 minutes | Warning |
| **C2 simulator** | No sign of life for 10 minutes, day and night | 5 minutes | Warning |
| | No decision for both markets at 01:30 UTC | At once | Warning |
| | A new alert in its journal | At once | Warning |
| **The Mac** | The watcher itself stood still for over 4 minutes: the Mac slept or was off | Once awake | Warning |
| | Less than 10 GB left on Docker's disk | 5 minutes | Warning |
| **Any** | Its records can't be read. The other bots are watched as usual | 5 minutes | Warning |

## Messages

- One when something is wrong, one when it is over. An urgent one is repeated every hour, six times at most, at night too.
- Something that comes and goes is told once an hour (urgent: every 15 minutes).
- After a sleep the bots get their time back before anything is told about them.
- One line a day at 02:15 UTC. It says "All well" only if nothing at all is open: also what was just seen, held back by a quiet time or can't be read is named. If the line is missing, something is wrong too.

**When a message can't be sent,** it waits in the watcher's storage, also over a restart, and is tried again after 1, 2, 5 and then every 10 minutes. It then says from when it is. A text that Telegram
refuses for good is kept in `refused.txt`, and a short notice is sent in its place.

**At most 200 messages wait.** If more come, the oldest that isn't urgent goes, and if all are urgent, the oldest; the messages of the current minute always stay. That is never silent: what couldn't be kept is counted in the waiting list itself, also over a restart; the watcher
stops saying "I'm here", so Healthchecks.io warns; and once Telegram works again, the count is told first and everything that is still wrong is told anew. The lost texts are in `log/dropped.txt` (`watcher/status.sh` shows them).

**The second way:** after 15 minutes of failing, or while a refusal hasn't been told, the watcher stops telling Healthchecks.io "I'm here", and the warning comes from there. A restart doesn't start the 15 minutes
again. If the watcher can't write an alarm down, it counts as not told, and the next round says it.

## Quiet times

For planned work or a journey. Every quiet time has an end, 72 hours at the latest, so it can't be forgotten. Urgent messages are quiet too, and what is still wrong afterwards is told then.

```
watcher/quiet.sh 6h tiger new cable     # or all, ibkr, collector, c2, watcher
watcher/quiet.sh                        # what is set
watcher/quiet.sh off
```

Healthchecks.io doesn't know about quiet times: pause its checks there before the Mac is switched off.

## The silent week

First the new versions of the Tiger trader (its sign of life) and the collector (its list of snapshots) must be running. Without them the watcher would report them as missing.

```
docker compose --env-file .env -f watcher/docker-compose.yml up -d --build
watcher/status.sh
```

`WATCHER_ZONE` in `.env` sets the clock in the messages, for example `Asia/Kolkata` (UTC if it isn't set).

`status.sh` takes one look and shows what the watcher would have sent. It also shows in the first minute whether it can reach the health page and read every storage.

**Before the week,** `watcher/check-image.sh` builds the image (with all its tests) and tries it on invented records. `watcher/check-image.sh real` also takes one look at the real ones, read-only.

**The week has gone well only if all of this is true:**

- every storage could be read the whole time (`read-...` was always OK), and so could the health page,
- at most one message was a false alarm,
- every fault made on purpose was noticed: for example the collector stopped over a snapshot, and the Tiger trader stopped for 20 minutes **while no spread is open**. A fault that goes unnoticed fails the week, even without
  a single false alarm.

**Messages on** come only after that, with the owner's yes: two files in `secrets/`, `watcher_telegram_token.txt` (a second Telegram bot from BotFather) and `watcher_healthchecks_url.txt` (a second check: every 5 minutes, day
and night, 15 minutes of grace), and

```
docker compose --env-file .env -f watcher/docker-compose.yml -f watcher/docker-compose.messages.yml up -d
```

**The first round with messages** sends once what is still wrong at that moment. What came and went during the silent week isn't sent afterwards. A real delivery and a real failure (the wrong key for 20 minutes, until Healthchecks.io
warns) are tried on this new Telegram bot before anyone relies on it.

## What it doesn't see

- **The backup.** Its records lie beside the Google sign-in, and the watcher shouldn't be near a key. The backup reports its own failures. Closing the gap needs a small change there.
- **Whether a decision was right.** Only whether it was made.
- **Open trades while the Mac is off.** IBKR keeps its stop and target. An open Tiger spread has no stop there.
- **Exchange closures nobody planned.** Then there is one warning too many.
- **How old IBKR's prices are outside the small-cap checks.** The bot writes it down only there.
- **Telegram and Healthchecks.io both down.** Then no message comes until one is back.
