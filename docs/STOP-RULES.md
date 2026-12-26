# When do we stop? Rules for real money

**Status: agreed by the owner on 26 December 2026.** No real money is trading. The bots don't enforce this page yet: the owner does. It changes
nothing on paper. A number may be changed later, but never during a loss (rule 3).

Written while no money is at risk, because in a losing run every rule looks negotiable. Idea 16 from the [ideas list](IDEAS.md).

## Five rules for everything

1. **Real money only after a pass.** A strategy that hasn't passed its written test stays on paper. "Nothing passed" is a normal outcome.
2. **Never add money to win back a loss.**
3. **Never loosen a rule during a loss.** A change is allowed only on paper, and counts from the next start.
4. **A stopped strategy stays stopped for at least 4 weeks**, even if the reason looks silly the next day.
5. **One return.** A strategy may go back to paper and return once. The second time it is over.

## The steps

There is no "half size" step. The accounts are small, and halving makes no sense in either: a small-cap trade would lose over a quarter
of its risk to fees, and one options spread can't be split. So there are two steps:

| Step | What it means |
|---|---|
| **Back to paper** | Real orders stop. The same rules carry on with paper money. To return: at least 4 weeks and 20 trades on paper, a profit after fees, the cause understood and written down, and the owner's yes |
| **The end** | Real money stops for good for this strategy. What we learned is written down. A changed version is a new strategy, with a new test |

## Small caps (IBKR)

| | Share of the account |
|---|---|
| Risk per trade | 1.5% (on paper it is a fixed amount, far too big for a small account) |
| Stop for the day | 3%, about two full losses |
| Stop for the week | 6% |
| **Back to paper** | down 15% from the start, or 20% from the best point |
| **The end** | down 25% from the start |

**Before real money:** all of these.

- At least **100 filled paper trades**, with a profit after fees.
- Still a profit when every stop sells 2 and 5 cents lower ([the weekly report](WORSE-FILLS.md)).
- The [random-entry test](RANDOM-ENTRY-TEST.md) passed: the signal must beat buying at a random minute.

The 4 to 6 weeks in [SMALLCAP.md](SMALLCAP.md) stay, but only answer "is something broken?".

## Options spreads (Tiger)

| | Share of the account |
|---|---|
| Open at once | 1 spread. Worst case about 12.5% |
| Stop for the week | 12.5%, as now |
| **Back to paper** | down 12.5% from the best point: one full loss, or two normal stops |
| **The end** | down 20% from the start |

**Before real money:** the scorecard as it is: 30 closed spreads, 12 weeks, all its gates. Nothing is made easier.

## All strategies together

| Total real loss | What happens |
|---|---|
| **A sixth** of the money planned for both accounts | Everything stops for at least 4 weeks. We find out why, and nothing restarts without the owner's yes |
| **A third** of it | The end of real-money trading with these bots, for good |

The second one counts everything since the first real trade: every strategy, every restart, and new strategies too. Later profits don't raise it.

**These are not exact.** A stock that drops suddenly or stops trading can sell below its stop, so a loss can go a little past the number.

## Stops that aren't about money

| What happens | What we do |
|---|---|
| Shares or options we didn't expect, an order sent twice, a missing stop, a loss bigger than the limit | Back to paper the same day, until the cause is fixed and tested |
| Real fills cost clearly more than on paper: 0.15 of the risk per trade, over 20 trades | Back to paper |
| Half as many or twice as many trades as on paper, for a month | Pause, find out why |
| 12 months of real money without a profit after fees and data costs | The end |
| The owner is away, ill, or doesn't want to look at it | Pause. No reason needed |

## How often would these stops be wrong?

Any stop sometimes ends a good strategy after bad luck. These are simulations with made-up strategies, not a forecast:

| Small caps, 100 trades | Sent back to paper | Reaches the end |
|---|---|---|
| Good (wins 45%, twice the risk) | 24% | 2% |
| Makes nothing | 67% | 24% |
| Bad (wins 30%) | 97% | 79% |

| Options, 20 spreads (about a year) | Sent back to paper | Reaches the end |
|---|---|---|
| Good (wins 95%) | 9% | under 1% |
| Makes nothing (87.5%) | 44% | 11% |
| Bad (80%) | 75% | 40% |

So a stop is no proof that a strategy is bad, and no stop is no proof that it is good. Real losses come in groups (a market fall hits several trades at
once), so real life is rougher than this.

## Three things in our plans that didn't fit

1. **The small-cap stop was as big as the whole planned account.** It becomes 25%.
2. **30 options spreads take well over a year**, not until March 2027. One at a time gives 15 to 20 a year. Agreed: **keep the 30, keep one at a time, and
   take options out of the March decision.** The other ways are worse: more at once doubles the money at risk, and fewer spreads prove nothing. The
   [exit study](EXIT-STUDY.md) should give a first look in about 9 months.
3. **4 to 6 weeks can't prove a small-cap profit.** How many trades are needed to see a real one:

    | True average profit per trade | Trades needed |
    |---|---|
    | 0.4 of the risk | about 80 |
    | 0.3 | about 150 |
    | 0.2 | about 330 |
    | 0.1 | about 1,300 |

    So 100 trades only show a strong strategy. That is why the random-entry test and the worse fills must be passed too.

**What this means for March 2027: most likely no real money yet.** That is better than starting without proof.
