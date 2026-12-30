# Were the paper fills possible?

A paper account can "fill" an order that no real market would have filled. This report looks at every small-cap paper fill after the close: purchases, stops, targets and other sales, winners and losers, all by the same rules. **It only reads and reports.** It
is a program of its own (`fill-check/`), it has no key, and it can't place an order or change a bot.

It exists because of EHGO on 28 December 2026: the paper account sold at 5.45 in the very second in which Nasdaq halted the stock.

## What it does, weekdays at 18:20 New York

1. It asks the paper gateway for the executions of the bot's orders, to the second. The bot's journal isn't enough: it can write a fill down minutes later. Each execution is kept, because the broker forgets them after some days.
2. It asks Nasdaq for the list of all trading halts of that day (all US exchanges, free). Nasdaq asks for one question a minute at most; the program keeps to that, also over a restart.
3. It asks the paper gateway for every quote and trade from 5 seconds before to 5 seconds after each fill.
4. It works the whole report out anew from the kept records.

It never asks IBKR from 07:00 to 18:00 New York on weekdays, because the bot needs the limit for old prices then. What fails is named at the top under NOT DONE and tried again.

## First: is it the same trade?

The journal and the broker's records are matched **order by order**: number, purchase or sale, stock, shares and average price. The journal keeps the average with 4 decimals, so that much rounding is allowed and no more. If anything doesn't agree, also because the
broker corrected something later, the trade keeps its booked result and is **NOT CHECKED**, with the reason. Nothing is matched by force, and one execution never belongs to two orders.

## What was seen, and what that means

The two are kept apart. "Seen" says which quotes and trades there were within one second of the fill. The label is about the execution:

| Label | When |
|---|---|
| **consistent with nearby market activity** | No halt. An ordinary quote (buyer below seller) fits the price, and enough shares really traded at that price or better |
| **EXECUTION UNVERIFIED** | No quote fits, only locked or crossed ones fit, or too few shares really traded |
| **HALT OVERLAP / EXECUTION UNVERIFIED** | The stock was halted in that second. The first and the last second of a halt count too: the broker's times are whole seconds, so what came first isn't known |
| **NOT CHECKED** | The orders don't match, or the halt list or the records of that moment aren't there. Never taken as "fine" |

**Each traded share counts once.** Two fills a second apart can point at the same trades, so all fills of a stock and side share one pool, across orders and trades. If a group of fills can't all be served from it, none of the group counts.

A trade gets the worst label of its fills. **"Consistent" is no proof.** A fitting trade can come after the paper fill, and nobody can tell that a buyer was waiting at that instant, or who was first in the queue.

## What it does with the results

- **Every trade stays in the count with its booked result.** Nothing is dropped, and no invented loss takes the place of a booked gain.
- The totals with and without the flagged and unchecked trades stand side by side.
- If the total changes sides without them, the report says **no verdict may rest on this**. Otherwise it says that every pass mark must be looked at both ways first.

## Known limits

- The quotes are the consolidated ones IBKR gives. Trades IBKR marks as unreported (such as odd lots) don't count as shares traded, which is the stricter way.
- The results are the bot's own (EHGO: 43.00). The broker's accounting can differ by cents (42.99).
- A halt that began on an earlier day isn't on the day's list.
- The kept prices stay in this program's own storage on the owner's computer and are never published.
- **Old executions can't be relied on.** IBKR's page about executions says IB Gateway gives the current day only, while another page describes a filter for more days. What was seen: the trade of 24 December 2026 was in the list that evening, not on the 25th, and again on the 28th; the one of 28 December wasn't there on
  the morning of the 29th. Two cases, no rule. So what counts is the evening of the trade itself, and every execution is kept here at once. Asking for the last 7 days is only a second chance.
- **The report says where the records come from**: which question the broker answered (the last 7 days, or today only if it refused more), how many executions came now, and which ones are only kept from an earlier evening. Until an execution is there, its trade is NOT CHECKED.
- **Tried once on the real paper gateway and Nasdaq's server, on 29 December 2026** (`once.sh`): RGP of 24 December is consistent in all three fills, EHGO of 28 December wasn't checked because the broker's list didn't hold it that day. Not tried yet: running every evening by itself.

## Starting it

Only after the owner's yes. It needs `lib/TwsApi.jar`, the running paper gateway and the bot's storage.

```
fill-check/once.sh         # one try, nothing keeps running (about 5 minutes)
docker compose -f fill-check/docker-compose.yml up -d --build
fill-check/now.sh          # the last report
fill-check/now.sh ask      # an evening's work now
```
