# Exit study: would other exits earn more? (log only)

**Written on 24 December 2026, before the study had any result.** The pass marks below don't change afterwards.

## The question

The monthly spreads close at 50% profit, at a loss of 2x the credit, or 21 days before expiry. Published tests disagree on whether
such early exits help or cost money, and none uses Tiger's prices and fees. So the bot follows the same spreads on paper under
three sets of exits:

| Name | Take profit at 50% | Stop at 2x credit | Close at |
|---|---|---|---|
| `current` (what the bot does) | yes | yes | 21 days before expiry |
| `no stop` | yes | no | 21 days before expiry |
| `hold` | no | no | the last look on the expiry day |

No other variant is added later: more tries make a lucky winner more likely.

**It places no orders and changes no trade.** The study's code can only ask for prices; it has no way to send an order.

## Which spreads

- **Practice spreads, which are judged:** once a week per symbol (SPY, QQQ, IWM), the spread the bot's own rules would pick: above the
  20-day average, about 30 delta, 30-45 days, 3 wide. The first day of the week that passes, from 10:15 New York, one try a day. They
  ignore the limit of one open spread, the loss limit and the travel pause, because no money is involved. The bot's minimum credit is
  checked at the middle price, as the bot does, but entry is booked at the worse side of the quotes (short put at its bid, long put at its ask).
- **The bot's own spreads, shown but not judged.** At most one is open at a time, so there would be about 15 a year: too few.

## How it is measured

- A look every 30 minutes, 09:45 to 15:45 New York (12:45 on half days), after the bot's own check.
- Closing is priced at the worse side too: the short put at its ask, the long put at its bid. A quote too wide to trust can't trigger
  the target or the stop. All three see the same prices at the same moments.
- USD 3.10 per order, a little above what Tiger charged: four orders a spread, three when nobody bids for the long put any more.
- `hold` buys the spread back at the last look on the expiry day, so it is never assigned shares at expiry. An early assignment before
  that is possible in real life and not modelled.
- A spread whose last look was missed (computer off) is left out for all three, and counted in the report.
- Only spreads made under the same rules version are judged together.

## Pass marks

**Judged once**, on the first whole entry weeks that meet all of these:

- at least 60 finished practice spreads, from at least 30 different entry weeks
- the stop of `current` was hit in at least 10 of them, in at least 3 different entry weeks. Without that, a calm market would make
  "no stop" look safe when it was never tested.

`no stop` or `hold` **passes** only if all of these hold:

1. its average per spread is above that of `current`, and still is at the cautious end: 2.5% of 10,000 resamples (runs of 6 entry weeks,
   fixed seed). 2.5% and not 5%, because two alternatives are tried.
2. its own average per spread is above zero after fees
3. its worst drop, all practice spreads added up in the order they closed, is at most 1.25x that of `current`

Anything else means: keep the current exits. A pass changes nothing by itself either. It would be the owner's decision, and the
Friday scorecard would start counting from zero under the new rules.

**When?** Thirty entry weeks plus the last spreads' run to expiry is about nine months, longer if the stop is seldom hit. The Friday
report shows the numbers so far, marked as too early.

## Change before the first result

24 December 2026, before the study had ever run: the minimum credit was first meant to be checked at the worse price. On the saved
prices of 22 December that would have refused SPY and QQQ, which the bot itself would have tried. It is now checked as the bot checks it. No pass mark changed.

## Known limits

- SPY, QQQ and IWM move together, and spreads from neighbouring weeks overlap. That is why weeks, not spreads, are resampled, in runs of 6.
- Looks 30 minutes apart can miss a short dip that the bot, checking every 5 minutes, would have been stopped by.
- Tiger's quote age is unverified (docs/TIGER-TRADER.md), so late prices would affect all three.
