# The week on one page

One page for the owner: profit after costs, the largest fall, whether the paper fills were possible, how far each test is, and what needs a person. It only gathers what the bots have already written down. It changes and sends nothing, and no figure on it is a pass mark.

```
scripts/weekly-page.sh
```

Run it after the Friday summary (Saturday morning in India), or any time after `/week` in Telegram. The page is saved as `reports/weekly/MONDAY.md`.

- **What isn't there is called "not available"**, never 0.
- **Trades that can't be relied on stay in the total.** The total without them stands below it.
- **Price data** is in the small caps at the real size, because only there it is a cost of that account. It is your own entry (`TRADER_REAL_SIZE_DATA_USD_BY_MONTH`), not an invoice.
- **Not in any figure:** what Tiger's option prices cost, electricity and tax.
- The columns risk different amounts, so they are never added up.
- The largest fall counts finished trades only, except for C2, which has a figure for every day.
