# After a restart or a lost connection

The bot must never lose track of real shares. Its memory is the journal (`data/journal.jsonl`), but the journal only knows what the bot was told
while it was running. IBKR knows what really happened. So the bot asks, and books what it missed.

**When:** after every (re)connect, once a day before it sells at the close, and with the 5-minute connection check.

**What it does**

1. Reads its open orders from IBKR. An order the bot thought was open but IBKR no longer lists is not working any more.
2. Reads its own executions of **today** (`reqExecutions`; IB Gateway keeps nothing older, only orders with the tag `taihoro` on the account in use).
3. Adds them up per order and writes what the journal doesn't have, with the time it happened: `Found in IBKR's records: Filled: bought ...`.
   Each fill counts once, however often and in whatever order the reports arrive. An order that can still fill is left to its normal report.
4. After a (re)connect, compares the account with the journal and warns if they differ (`CHECK SOXL: ...`).

It only reads. It places and cancels nothing.

**No new trades until this worked once.** If IBKR can't answer, the bot says `NO NEW TRADES yet` and tries again every minute. Selling before
the close goes on regardless: getting out matters more.

## What is covered

Every line is a test in `RestartRecoveryTest` (simulated broker) or `TradeJournalTest`.

| The bot stops ... | Afterwards |
|---|---|
| after sending an order that then fills | The purchase is booked, counts as today's trade and is sold at the close |
| during a whole trade (bought and stopped out, or target hit) | Both sides booked with the result; the daily loss stop counts it |
| between the purchase and the sale | The sale still gets its result (it used to be blank) |
| between writing down the closing order and sending it, or the sending fails | See "Was it sold?" below: it waits 2 minutes, looks for proof, and then sells |
| after the closing order filled | Booked, never sold twice, your own shares of the same stock untouched |
| in the middle of writing a journal line | The half line goes to `journal.jsonl.torn`; everything else stays readable |

If one order is booked in two parts, the money adds up to what IBKR says: the second part gets its own price (5 at 31.20, then 15 at 31.22 on
average = 10 at 31.23), and the minimum fee counts once per order.

**If IBKR's prices for one order can't be true** (the rest would cost nothing or less, or there is no price), the bot doesn't guess. It books the right
number of shares, because those must be sold before the close, and marks the line `price not certain`. You get `CHECK SOXL ...`, and buying pauses until
`/resume`. Compare the trade with IBKR's own list first. Its result is marked `NOT CERTAIN`, is left out of the bot's estimates in the reports,
and doesn't count as one of the 100 trades. The result still counts for the daily loss stop; the weekly limit uses IBKR's own figure.

Also: several executions of one order, IBKR's corrections, partly filled exits, and a fill counted for the day it happened.

## Was it sold?

Before the close the bot first writes down "sale sent" and then sends the sale. From then on the shares count as sold, so they can't be sold
twice. But writing it down doesn't prove that they were sold. Until 27 December 2026 the bot could report `Closed before the bell` while the shares
were still there. Now it only says so when it knows.

| IBKR shows | What the bot does |
|---|---|
| The sale, or none of the shares are left | Done |
| The sale is still working | Leaves it alone, and alerts after 3 minutes (trading may be halted) |
| No sale | Waits 2 minutes, then looks every minute. It only sells again if today's records have the purchase but no sale, no order is working, IBKR is reachable and the shares are still there |
| Something unclear | **Doesn't sell again.** `ALERT: the bot doesn't know whether its sale of 15 SOXL happened`: look in the IBKR app and sell by hand if needed |

If that is still open the next morning and IBKR shows shares, the bot says `CHECK SOXL ...` and pauses buying until `/resume`. Those shares may have no stop,
because the stop is cancelled before the sale.

## Back on a later day

IB Gateway only gives the trades since midnight in New York (10:30 am in India in winter). Until 26 December 2026 this page said 7 days; that is only
true for IBKR's desktop program. The real gateway showed it: a trade of 24 December was gone on the 25th.

So when the bot was off as a day with orders ended, and comes back on a later day:

| What the bot's own records say | What it does |
|---|---|
| Everything was bought and sold, or never filled | Nothing to check. It adds that day's result to the weekly limit |
| An order, a purchase or a sale has no known end | `CHECK 2026-12-28 in the IBKR app: ...`, says what IBKR shows now, and **pauses buying** until `/resume` |
| Shares from an earlier day are gone and no sale is known | `CHECK SOXL: ...`, and pauses buying in the same way |

Selling before the close goes on during a pause, but only for shares the bot knows it bought. **Shares it doesn't know of are not sold: sell those by
hand.** Their stop and target should still be at IBKR; check that too. After `/resume` the same thing doesn't pause the bot again.

**If the computer goes down in the evening, start it again before 10:30 am (India).** Then nothing is lost.

## When the gateway loses IBKR

There are two links: the bot to the gateway, and the gateway to IBKR. The second can break while the first is fine. The bot used to say
"connected" then. Now it listens to the gateway's own messages (1100 and 2110: broken, 1101 and 1102: back).

| | While IBKR is out of reach |
|---|---|
| Buying | Stops at once. Checked every minute and again right before an order: the gateway could keep an order and send it later, at a bad moment |
| Your shares | The stop-loss and target are at IBKR and keep working |
| Selling before the close | Still tried, and you get a warning to look in the IBKR app |
| Telegram | One message if it lasts more than a minute (seen by the 5-minute check), one when it is back |
| `/status` | `gateway up, but IBKR UNREACHABLE since 10:02 New York` |
| Afterwards | IBKR's records are read again before the next buy, also after a break of seconds |

The bot also ignores a price bar with a price of 0 or below. If that is yesterday's daily bar, it leaves the stock alone, because yesterday's close would be
wrong.

**Can't be seen:** a gateway that has lost IBKR and doesn't say so. The bot still refuses old price bars, so it doesn't buy on old prices.
Tested against a stand-in gateway (`LinkLostTest`, `IbkrBrokerGatewayTest`). On 25 December 2026 the real gateway lost IBKR twice, for 47 and 5 seconds:
the bot saw both, and read IBKR's records afterwards. Not seen yet: a buy being held back, because the market was closed.

## Limits

- **Tried on the simulated broker and against a small fake gateway, not yet against the real IB Gateway.** To do on paper: restart the trader while it
  holds shares, and once while an entry is waiting.
- Results are still estimates (IBKR's real commissions aren't read yet, part of P1-01). The day summary and the weekly limit use IBKR's own number.
- A stop, target or closing order that fills partly and keeps working is booked when it ends, not piece by piece.
- Shares sold by hand are reported, not booked: the bot doesn't know that price.
- The journal is one file. The optional backup app copies it once a day ([BACKUP.md](BACKUP.md)); from IBKR only today's trades come back.

## Orders bought in parts

IBKR often fills one order in pieces: RGP came as 300 + 100 + 61 shares on 24 Dec 2026. Its log shows that IBKR sizes
the stop-loss to the shares bought so far (300, then 400, then 461).

| What happens | What the bot does |
|---|---|
| Only a part is bought before the order expires | Books what was bought; it counts as one trade |
| The stop sells the first part while the rest still waits | Books the sale, and adds its result once the buy has ended, so the loss counts for the daily limit. No other stock is bought in between |
| The shares are left without a stop, or with one of the wrong size | `ALERT NO STOP` / `ALERT WRONG STOP`. Not seen so far; what IBKR does with the stop when the rest expires is still to be watched on paper |
