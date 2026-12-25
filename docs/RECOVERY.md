# After a restart or a lost connection

The bot must never lose track of real shares. Its memory is the journal (`data/journal.jsonl`), but the journal only knows what the bot was told
while it was running. IBKR knows what really happened. So the bot asks, and books what it missed.

**When:** after every (re)connect, once a day before it sells at the close, and with the 5-minute connection check.

**What it does**

1. Reads its open orders from IBKR. An order the bot thought was open but IBKR no longer lists is not working any more.
2. Reads its own executions of the last 7 days (`reqExecutions`, only orders with the tag `taihoro` on the account in use).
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
| between writing down the closing order and sending it | IBKR has the purchase but no sale, and the shares are there: they are the bot's again and are sold |
| after the closing order filled | Booked, never sold twice, your own shares of the same stock untouched |
| in the middle of writing a journal line | The half line goes to `journal.jsonl.torn`; everything else stays readable |

Also: several executions of one order, IBKR's corrections, partly filled exits, and a fill from yesterday counted for yesterday.

## Limits

- **Tried on the simulated broker and against a small fake gateway, not yet against the real IB Gateway.** To do on paper: restart the trader while it
  holds shares, and once while an entry is waiting.
- IBKR gives a week at most. After a longer outage, check the holdings by hand.
- Results are still estimates (IBKR's real commissions aren't read yet, part of P1-01). The day summary and the weekly limit use IBKR's own number.
- A stop, target or closing order that fills partly and keeps working is booked when it ends, not piece by piece.
- Shares sold by hand are reported, not booked: the bot doesn't know that price.
- The journal is one file. The optional backup app copies it once a day ([BACKUP.md](BACKUP.md)); trades of the last 7 days come back from IBKR.

## Orders bought in parts

IBKR often fills one order in pieces: RGP came as 300 + 100 + 61 shares on 24 Dec 2026. Its log shows that IBKR sizes
the stop-loss to the shares bought so far (300, then 400, then 461).

| What happens | What the bot does |
|---|---|
| Only a part is bought before the order expires | Books what was bought; it counts as one trade |
| The stop sells the first part while the rest still waits | Books the sale, and adds its result once the buy has ended, so the loss counts for the daily limit. No other stock is bought in between |
| The shares are left without a stop, or with one of the wrong size | `ALERT NO STOP` / `ALERT WRONG STOP`. Not seen so far; what IBKR does with the stop when the rest expires is still to be watched on paper |
