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
| No sale, and IBKR says that exactly this order has ended | Sells again, if today's records have the purchase but no sale, no order is working, IBKR is reachable and the shares are still there |
| No sale, and nothing about the order | **Doesn't sell again**, however long it takes. Being listed nowhere doesn't prove that an order is gone (changed on 1 January 2027; before, it sold again after 2 minutes) |
| Something unclear | **Doesn't sell again.** `ALERT: the bot doesn't know whether its sale of 15 SOXL happened`: look in the IBKR app and sell by hand if needed |

The bot writes the order's number down before it sends the sale, so after a restart it can ask for exactly that order. If sending certainly failed, because there was
no connection or another order changed at that moment, it takes the sale back at once and tries again in the next minute. A market sale that IBKR cancelled while the
bot was off can't be proven this way; then you get the message and sell by hand.

IBKR's order numbers can begin again at 1, as between 24 and 28 December 2026. So a number alone never says which order a trade belongs to. The bot uses IBKR's
lasting number when it knows it. Otherwise stock, side, its own number and the time must all fit. What can't be told apart is an error, never a guess.

### Two orders with the same number

If IBKR shows another order under a number of the bot (another stock, side, kind of order, account, or lasting number), the bot says `ALERT: two orders at IBKR have
the number 44 ...` and remembers it in its journal, also after a restart. From then on nothing IBKR says about that number counts for the bot's order, unless
the lasting number proves it. A trade with that number that may be the other order's isn't booked and isn't overlooked: as long as IBKR shows it, the bot says `ERROR reading
IBKR's records` and buys, cancels and sells nothing. A buy order or a sale before the close that IBKR lists with another number of shares than written down is another order too. The bot sends no cancel for it, because that could hit the other order, and it sells nothing in its place. New orders get higher numbers.
After a restart this holds for every order it knows only from its journal, until IBKR lists it with a stock and side that fit.

### A buy order without a known end

One position at a time also means one buy order at a time. That its 5 minutes are over doesn't prove that it can't buy any more. So the next purchase, of any stock,
waits until IBKR confirms the end: bought, cancelled, refused, or in its list of finished orders. A refused target or stop isn't the end of the purchase.
When the time is over the bot asks IBKR, cancels the order and says `NO NEW TRADES: nobody knows whether the buy order of GAPR can still buy ...`. Without proof it buys
nothing more that day.

Neither the day's summary, nor a new day, nor a restart changes that. On the next day the bot asks IBKR again, and if there is still no proof it says
`CHECK GAPR in the IBKR app: nobody knows how the buy order 41 ...` and pauses. Look at three things: that the order isn't open any more, whether you hold the stock, and
whether that day's trades and result are the same as the bot's. **Then send `/resume`. For this order that means: I have looked, it has ended.** An earlier `/resume`
doesn't count. The bot first asks IBKR for its list: if the order is still in it, also as "Inactive", or IBKR doesn't answer, it says `NOT RESUMED ...` and stays paused.
If the order turns up in the list later, your answer no longer counts and the bot asks again.

IBKR corrects a trade by sending it again with a higher last number. Each trade counts once, in its latest version, everywhere in the bot. If the records
contradict themselves, or show more sold than an order was for, the bot says `ERROR reading IBKR's records`, and buys, cancels and sells nothing until they were read
completely and fit. It remembers that in its journal, so neither a restart nor a gateway without an answer makes it forget. Then it says `IBKR's records fit together again`.

An error code never proves that an order has ended if a cancel was sent for it: 135 "can't find order" can mean that it was filled. Without a cancel only a clear
refusal counts (110, 201, 10052). IBKR's status "Inactive" isn't an end either: such an order can come back.

If that is still open the next morning and IBKR shows shares, the bot says `CHECK SOXL ...` and pauses buying until `/resume`. Those shares may have no stop,
because the stop is cancelled before the sale.

## Back on a later day

IB Gateway may only give the trades since midnight in New York (10:30 am in India in winter). Until 26 December 2026 this page said 7 days; that is only
true for IBKR's desktop program. The real gateway showed it: a trade of 24 December was gone on the 25th.
But from the 28th to the 30th the same gateway listed it again. So earlier days can't be relied on, and they can turn up.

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

## The stop is there but doesn't sell

On 31 December 2026 IBKR listed the stop of DFLI (5.21) as waiting all day on paper. The price was at or below it in 367 of 378 minutes, and IBKR never sold.
The shares were sold by the close-out at 5.11. In the same second as the purchase IBKR had put the target on hold: `404: Order held while securities are
located`, a message meant for short sales. Whether that also blocked the stop isn't known. The bot only checked that a stop existed.

Now it looks every minute while it holds shares:

| Step | What the bot does |
|---|---|
| Is the stop late? | Suspected if a whole minute after the purchase **ended** at or below the stop, the stock was traded in a strictly later minute too, and the shares are still there. Only the regular session counts. Two different versions of one minute aren't used |
| Are the prices of now? | The last traded minute must have ended at most two minutes ago. If not (halted, no data): one `WARNING`, and the stop stays in place |
| First | Reads IBKR's records, in case the stop did sell. Writes the decision in the journal, with the number of shares that aren't the bot's (`EXIT DECIDED`). Then `ALERT STOP NOT WORKING`, and it cancels the stop and the target |
| Next minute | Once IBKR confirms the cancel, it reads records, holdings and open orders again and sells the bot's shares at the market price, once |
| After that | The same rules as before the close: no second sale without proof, at most three tries, and the close-out carries on where this stopped |
| After a restart | The decision is in the journal, so it goes on, also without any price bars |
| An order put on hold | One message, `WARNING: IBKR has put an order for DFLI on hold`. Nothing is changed |

Both this sale and the close-out follow the same rules about whose shares are whose:

- Before anything is cancelled the bot writes down its own number and the number in the account. The difference isn't the bot's and is never sold.
- Before that, every difference must be explained. Fewer shares in the account than the bot knows of: a sale nobody has reported yet, or one by hand. More: some
  aren't the bot's, and then IBKR's stop must still be for exactly the bot's number. If not: nothing is cancelled or sold, and `CHECK DFLI in the IBKR app`.
- After the cancel, the account must have lost exactly as many shares as the bot's orders sold. If not: no sale, and `CHECK DFLI in the IBKR app` after two
  minutes. That also happens if you buy or sell the same stock by hand in that time.
- IBKR's records must be readable. Only the close-out goes on without them, and only if every share in the account was the bot's and the number hasn't changed.
- A refused cancel (codes 161, 10147, 10148) doesn't end an order, and neither does missing from IBKR's list of open orders, however often. Such an order
  may still be alive and come back. Proof of its end is its own final status, all its shares in IBKR's records, or IBKR's list of the day's finished orders.
  Without proof nothing is sold; the bot cancels again every two minutes and says so.
- After a restart the bot knows which stop and target belonged to its purchase. If IBKR doesn't list them, they need the same proof.
- IBKR's side checks once more while sending: if one of these orders is open, unclear or changed since the last look, the sale isn't sent.
- An order that turns up after the bot has sold is cancelled within a minute and reported, until the close, also when the bot has finished for the day. Only for
  stocks the bot has sold completely that day; other orders are left alone.

What it can't do:

- It sells two to three minutes after the price passed the stop, at the market price of that moment. That can be well below the stop.
- It needs the bot, the gateway and the line to IBKR. IBKR's own stop stays the first protection.
- A dip that ends the minute above the stop is left to IBKR.
- With no trade after that minute the stock may be halted. Then it waits, because a stop that works couldn't sell either.
- It goes by the price and the shares, so it also sells when the stop is gone altogether and the price is below it.
- IBKR's list of finished orders covers the current day only, and the bot hasn't asked the real gateway for it yet. If it gives no answer, a restart in the middle
  of a sale ends with a message and not with a sale.
- Tried with the simulated broker, and the message about the hold with a stand-in gateway. Not yet seen on the real gateway.

## Orders bought in parts

IBKR often fills one order in pieces: RGP came as 300 + 100 + 61 shares on 24 Dec 2026. Its log shows that IBKR sizes
the stop-loss to the shares bought so far (300, then 400, then 461).

| What happens | What the bot does |
|---|---|
| Only a part is bought before the order expires | Books what was bought; it counts as one trade |
| The stop sells the first part while the rest still waits | Books the sale, and adds its result once the buy has ended, so the loss counts for the daily limit. No other stock is bought in between |
| The shares are left without a stop, or with one of the wrong size | `ALERT NO STOP` / `ALERT WRONG STOP`. Not seen so far; what IBKR does with the stop when the rest expires is still to be watched on paper |
