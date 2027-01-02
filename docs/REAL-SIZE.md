# Small caps at the real size

The paper account is large. A small account pays the same minimum fee on a much smaller trade, so a profit on paper can be gone at the real size. This weekly report works out the same trades in a small cash
account of its own. It sends no order and changes no rule, limit or pass mark.

**Switch it on** with your own amounts in `.env`, then `docker compose up -d ibkr-trader`:

```
TRADER_REAL_SIZE_START_USD=
TRADER_REAL_SIZE_RISK_PCT=
TRADER_REAL_SIZE_DATA_USD_BY_MONTH=
```

The risk is a percentage of the money at the start, for example `1`. It is worked out once and stays the same after gains and losses. The day may lose twice the risk, the week four times. These two lines are the
only place for the amounts. The first day that counts is `start-day` in `application.yaml`.

The last one is what your price data costs, by month: `2026-12=10,2027-03=5` means 10 a month until February and 5 from March on. A new price is a new entry, so the months before it never change. It is your own
entry, not an invoice.

While the first two are empty, there is no report. It comes with the weekly summary (Friday, or `/week`) and is saved as `data/weekly/MONDAY-real-size.txt`.

## How it counts

- Every small-cap order the bot really sent, in order. An order the bot didn't send isn't there.
- Whole shares: as many as the risk per trade allows with both commissions, and as the free cash can pay.
- Cash account: an order's money is set aside while it waits, and money from a sale can be used from the next trading day.
- Filled is the smaller of our own size and what the paper account got, at the same prices.
- If the risk allowed more shares than the paper account got, the report counts such trades as "cut". Their results are smaller than the full risk would give, so look at the simulations for the full size.
- Costs: IBKR's fixed price per order with its minimum, and the small fees on sales.
- No new order after about two full losses in a day, or four in a week.
- **Money that is spent stays spent.** A position still open, or one whose price isn't certain, keeps its money tied up. The report then says from which day on it isn't complete.
- The largest fall is shown twice: with closed trades only, and with the worst price while shares were held (only the shares held at that minute). Without minute prices the second is "not available".
- The levels of the [stop rules](STOP-RULES.md) are shown as information. Nothing here stops anything.
- Trading costs and price data are two separate lines.
- Trades marked "not verified" ([corrections](RECONCILE.md)) are in the result, and the total without them stands beside it.

No verdict before 100 closed trades. Paper fills are imitations: a real order may get other prices, or none.
