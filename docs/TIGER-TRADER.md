# Tiger paper options trader (paper only)

Added 22 Dec 2026. A small bot that trades **put credit spreads on SPY, QQQ and IWM, one open at a time**, and optionally a **same-day (0DTE) strategy** on the same ETFs (see below), on Tiger Brokers' **paper
(demo) account**, so we can learn how the strategy behaves with real prices and fake money. It is separate from the
IBKR bot and from the read-only [option collector](TIGER.md).

![How the options bot works: sell a put, buy a cheaper one 5 dollars lower, keep the credit; sample SPY 690/685 for 1.10, max loss 390; check, pick, open, watch; exits at +55, -220 or 21 days; outcomes at expiry; why it can lose; safety rails](img/options-explained.png)

**It refuses to run on a real account.** Two checks, both required, before it does anything: the account in the
config file has 17 digits (Tiger paper IDs do; real ones have 5-10 digits or start with U), and Tiger's own account
list calls that account `PAPER`. There is no setting to switch it to live.

## Monthly spreads: the main strategy (plain rules, no AI)

Called "monthly" because the options it sells expire 30-45 days out and a trade usually lasts 2-4 weeks. (Its loss
limit is weekly; the code calls this strategy `Trader` and the weekly limit `weekly`.)

| | Rule |
|---|---|
| What | Sell a put, buy the put 3 dollars lower, same expiry: a "bull put spread". You receive a credit up front |
| Symbols | SPY, QQQ and IWM since 22 Dec 2026 (SPY only before): index ETFs, so no earnings surprises. One spread open at a time (since 23 Dec 2026) |
| When | Once a day per symbol, between 10:00 and 15:00 New York (8:30 pm and 1:30 am IST), only when that symbol has no spread open |
| Filter | Only when that ETF is above its average close of the last 20 days |
| Which | Expiry 30-45 days out (nearest to 38); the short put is the one nearest to 30 delta (a measure of how strongly its price follows the ETF, not a chance of winning), worked out from live option prices ([why](#delta-comes-from-live-prices-2026-12-24)) |
| Size | 1 spread at a time. The credit must be at least 20% of the width (0.60) and the most it can lose at most USD 250 per spread |
| Prices | Judged on prices you can actually trade at (since 22 Dec 2026): the short put fill minus the long put fill must reach the minimum credit, and take profit and stop use the real cost to close (short put ask minus long put bid), not the mid price. When a quote is too wide to trust, that check uses the mid price and the log says so |
| Take profit | When it can be bought back for half the credit or less |
| Stop loss | When the loss reaches twice the credit (spread worth 3x the credit) |
| Time exit | 21 days before expiry, whatever happens: no expiry-week or assignment risk |
| Weekly limit | No new spread once this week's closed trades plus the open spreads' current losses reach USD 250 |

Example (drawn 5 wide, as traded until 23 Dec): SPY 700; sell the 690 put for 4.05 and buy the 685 put for 2.95: credit 1.10 (USD 110). Best case +110,
take profit at about +55, stop at about -220, worst case -390.

**How it trades the legs.** Not as one combined order (Tiger's paper account may not support them yet), but one leg
at a time in the safe order, so the risk is never open-ended:

- opening: **buy the long put first**, then sell the short put; if the short put doesn't fill at an acceptable
  price, it sells the long put back;
- closing: **buy back the short put first**, then sell the long put.

Each leg is a limit order: first at the mid price, then up to 4 small steps towards the bid/ask, about a minute
each. Never a market order, never two orders working at once.

**Safety stops (HALT).** If the account holds options the bot didn't expect (for example you traded SPY options by
hand in the paper account), or Tiger won't confirm a cancel, the bot writes a HALT file, tells you on Telegram and
places no more orders until you've looked. See [Resuming after a HALT](#resuming-after-a-halt).

## Same-day strategy (0DTE, optional)

Added 22 Dec 2026, **off until you switch it on**. Recommended off since 24 Dec 2026: with correct deltas its credits
are far below the 0.55 minimum ([details](#delta-comes-from-live-prices-2026-12-24)). A second strategy in the same bot, to find out whether same-day
option selling makes money after fees. It has its own records and limits, so its results never mix with the monthly
strategy's.

![The same-day options strategy on one page: at 10:30 New York on an up morning, sell a put spread expiring today, take profit at half the credit, stop at twice the credit, close everything at 15:45](img/options-sameday.png)

| | Rule |
|---|---|
| Symbols | SPY, QQQ, IWM (they have options expiring every trading day). One same-day trade per symbol per day |
| Entry | 10:30-11:00 New York (9:00-9:30 pm IST), only on an **up morning**: the ETF above today's open. Never on a half day (13:00 close), because the 15:45 close-out would come too late |
| Trade | Put credit spread **expiring today**: sell the put nearest 17.5 delta (12-25 allowed, from live option prices), buy the one 5 dollars lower (IWM 2) |
| Minimum credit | 0.55 (USD 55), so fees (about USD 13 a round trip) stay under 25%. IWM's narrow spread will rarely qualify |
| Take profit | When it can be bought back for half the credit |
| Stop | When the spread is worth 2x the credit: the loss then equals the credit |
| Hard close | **15:45 New York (2:15 am IST)**, whatever happens: nothing is left to expire |
| Daily limit | No new same-day trade once today's same-day trades have lost USD 150 |
| Checks | Every minute while a same-day trade is open (the monthly strategy keeps checking every 5 minutes) |
| Records | `sameday/trades.csv` and `sameday/state-SYMBOL.properties`; Telegram lines start "Tiger same-day" |
| Judge it on | 40-60 trades (2-3 months), net P&L after fees, not the win rate |

Example: SPY at 700, up from 696 at the open. At 10:30 it buys today's 685 put for 0.58, then sells the 690 put for
1.22: credit 0.64 (USD 64), most it can lose (5 - 0.64) x 100 = USD 436. Take profit when the spread is worth 0.32
(about +32), stop when it's worth 1.28 (about -64), or close at 15:45 at whatever it is worth.

**Legs, not one combined order (yet).** The smoke test showed Tiger accepts combined spread orders but its pricing
rules for them aren't confirmed, so for now the bot trades the legs one at a time, quickly (15-second steps), in the
safe order: long put first in, short put first out. A combined order may come after a dedicated smoke test.

**The two strategies share** the account, the HALT file and the paper check, but each owns its own positions:
same-day owns options expiring within 3 days, monthly owns the rest, so neither stops the other.

**Switch it on** (in `.env`, then restart the trader):
```
TIGER_SAMEDAY_ENABLED=true
```
The "started" message then has a "Same-day:" line with the rules. Switch it off the same way (`false`).

**Honest expectations:** published 0DTE results are mixed. High win rates are normal (70-90%), but one stop-out can
undo several wins and fees eat small credits; one recent SPY 0DTE backtest won 70% of days and still lost money after
costs. This paper run is how we find out for these rules.

## Sizing for a small account (2026-12-23)

Tiger's fees are about **USD 12 a round trip** for a spread (four leg orders; the paper account charged USD 6.05 to
open two legs). That sets the smallest workable spread. Measured on the 22 Dec 2026 SPY chain (38 days, short put
at about 30 delta):

| Width | Credit (mid) | Credit at bid/ask | Worst case | Fees vs credit |
|---|---|---|---|---|
| 1 | USD 20 | USD 10 | USD 80 | 60%+: loses money even on winners |
| 2 | USD 46 | USD 35 | USD 154 | 26% |
| **3 (current)** | **USD 64** | **USD 54** | **USD 236** | **19%** |
| 5 (before) | USD 105 | USD 95 | USD 395 | 11% |

Current paper settings (`docker-compose.yml`): 3-wide on SPY, QQQ and IWM, minimum credit 0.60 (20% of the width),
**at most 1 open** (since the 2026-12-23 review: SPY, QQQ and IWM fall together, so two open spreads could lose about
USD 500), max loss and weekly loss limit USD 250, scorecard capital = the planned live amount.

**The weekly limit counts open spreads** (since 2026-12-23, rules revision "weekly limit counts open spreads"): no new
spread when this week's closed trades plus the open spreads' current P&L reach the limit, or when an open spread
can't be priced. Open spreads are checked first each cycle so their P&L is fresh; a new spread counts its fees until
its first check. Closed trades come from trades.csv and open spreads from the live check, so nothing is counted twice.

**Accounting 2 (24 Dec 2026).** Only spreads that opened and closed count towards the 30. When the long put is bought but
the short one never fills, the long put is sold back: that is an **abandoned entry**, not a spread. Its loss and fees stay in
every money figure (result, profit factor, drawdown, weekly limit). The extra USD 3 is charged per order that really traded:
4 for a full spread, 2 for an abandoned entry, 3 when a worthless long put is left to expire. The Friday message lists entries
tried, opened, completed and abandoned, with their cost. Without a completed spread the average per spread is N/A. The Monte
Carlo line averages over all rows of trades.csv, abandoned entries included, so its mean is not the average per spread. The old way of counting is kept in the code and shown beside it
whenever the two differ. No gate changed. New record: `entries.csv` (tried, opened, or refused with the reason).

**When an order counts as filled.** Only when Tiger's answer is about that very order and shows exactly the quantity asked for.
Anything unclear stops the bot (HALT), and nothing is sent again: no or another order number, "Filled" with nothing filled, too
much filled, a part filled, answers that contradict each other, no answer to a status question, or a timeout when sending. What
Tiger once said is kept: more filled than ordered, or a filled quantity that goes down, stays a contradiction even if the next
answer looks right, and a price or a commission on an order with "0 filled" counts as a sign of a fill. An order Tiger clearly turned down is not a
stop, but only for the reasons its documentation lists (no access, rate limit, bad parameters, not allowed at this moment, and so
on). An error Tiger doesn't explain, or a "duplicate order ID", stops the bot. An order also goes over the network only once:
the HTTP client inside Tiger's library repeats a request by itself when a connection drops, which `SendOnce` blocks for orders. After you remove the HALT file, the account is compared with the bot's records before
anything else happens. The same proof is needed for the commission when a spread is booked; more filled than traded stops the bot.

**When a spread is booked.** A row is written to trades.csv only when its result is certain. Until then it is *ended but not
booked*: the state file says what it waits for, the loss limits already count it, the Friday message lists it, and that symbol
opens nothing new (for monthly spreads nothing new opens at all, as one spread may be open).

- **Commission unknown.** A missing commission is not free. Nor is a zero right after a fill: Tiger also shows 0 on orders that
  haven't filled. USD 3.10 an order is assumed meanwhile, a little above the 3.02-3.03 charged on 22 Dec. Tiger is asked again
  for every order at each check. An answer counts only if it is about that order and the order filled. A zero is believed only
  when Tiger said zero on one New York day and says zero again on a later one; no answer is never a zero.
- **Long put left to expire** (same-day only). No bid, or no quote at all, doesn't prove it is worthless. It is still sold if a bid
  turns up that day. After that it is booked as worthless only when four complete answers from Tiger agree: the put is gone from
  the account, no shares are held, no exercise, assignment, forced sale or share trade happened since, and the ETF closed above
  the strike. An incomplete answer means it keeps waiting. Any contradiction stops the bot (HALT) for you to look.
- **Booked once.** Every spread gets an id when it is first saved. The id is in the state file and in the last column of
  trades.csv, and has no price, fee or result in it. If the bot stops halfway through booking, the next start finds the row by
  its id, clears the state file and changes nothing else; until then its result counts once, not twice. A booked row is final: a
  commission Tiger changes afterwards neither adds a row nor edits one. trades.csv is replaced in one step, so it never holds half a row.

**Known inconsistency, owner to decide:** the monthly scorecard's drawdown gate is 8% of the planned capital, but one
3-wide spread can lose about USD 250 with fees. A single full loss fails the gate. The gate was left as it is (not
changed after the fact); the choice is between accepting a larger drawdown budget explicitly or a smaller spread,
which Tiger's fees make uneconomic (2-wide: worst case ~USD 166, fees ~26% of the credit).

**What the USD 250 cap covers:** the spread itself, (width - credit) x 100, without fees. At the 0.60 minimum that is USD
240, or about USD 252 with fees. The weekly limit does count fees.

**Break-even, simplified (target or stop, no time exits):** a USD 64 credit wins USD 32 at the 50% target and loses
USD 128 at the stop (buy-back at 3x the credit). Break-even win rate: 80% without fees, 87.5% with ~USD 12 fees, 95%
with the scorecard's extra USD 12 stress. Exits at 21 days left give in-between results, so these are approximate.
Whether 30-delta spreads win that often has not been measured here (one day of chains).

Same-day spreads **do not clear the fees even at 5 wide** once the strike is right (corrected 2026-12-24, see below);
they stay paper-only and are judged against their own capital (`TIGER_SAMEDAY_SCORECARD_CAPITAL_USD`).

**Rules version at entry.** Each spread records the rules version in force when it opens and keeps it when it
closes, so a settings change can't count an older spread under the new rules. Spreads opened before this was
recorded (the 5-wide SPY and QQQ spreads of 22 Dec) close as `opened-before-2026-12-23` and count for no version.

## Delta comes from live prices (2026-12-24)

**Tiger's own delta does not move during the day.** On 22 Dec every SPY, QQQ and IWM option had exactly the same delta
(and implied volatility) at 10:30, 11:00, 13:00 and 15:00, while prices moved. The bot picks strikes by delta, so it
picked the wrong ones. At 10:30 its same-day rule pointed to a QQQ put with a real delta of 0.68, not 0.17 (no trade:
a down morning); on 23 Dec it pointed to puts so far away that the credit was 0.07.

Now `LiveDelta` works out each put's delta from the chain's own bid/ask prices: put-call parity gives an
**estimated forward** (not a share price quote: interest, dividends and early exercise are ignored), and each put's
price gives its volatility and delta against it. Without enough two-sided quotes there is no delta and no trade. Checked on one day of saved chains: the old picks were up to 0.5 delta away from the target.

- **Monthly:** still tradable, but credits sit just above the 0.60 minimum, so some days will be skipped.
- **Same-day:** USD 26-30 at 5 wide against about USD 12 of fees, and below the 0.55 minimum: with the right strike it
  would hardly ever trade. One day of data so far; judge again after a few weeks of saved same-day chains.
- The two spreads opened on 22 Dec used Tiger's delta; they run on under their own rules.

**Half days** (`EarlyClose`: the day after Thanksgiving, 24 December and 3 July when they fall on Monday to Thursday):
no same-day trades, and the monthly checks stop at 13:00 New York.

Both changes are rules revision "2026-12-24 delta from live prices, no same-day trade on half days", so the scorecard
starts from zero (no trade had counted yet). The quote checks below are the next revision, "2026-12-24b ...", again with
no counted trade lost.

### Checks before a new spread (2026-12-24, external review)

A wrong price can give a delta that looks fine, so before a new spread, both strategies now check the option quotes.
If a check fails there is no new spread that day and Telegram says why. **Open spreads are looked after as before**:
none of this touches exits or the daily comparison with the account.

| Check | Stops |
|---|---|
| At least three strikes with a clean call and put of the right expiry; none listed twice | Too few or mixed-up quotes |
| Quotes wider than the leg limit (0.30 monthly, 0.15 same-day) don't count towards the estimated forward | One bad quote moving every delta |
| Those three strikes agree to within that same limit | Some strikes with old prices |
| At least one option price changes between two looks 30 seconds apart | A frozen chain, which agrees with itself perfectly |

The leg limit is an existing rule, used here as a coarse limit. On the 22 Dec chains the largest disagreement was 0.04 and
nothing the bot would have traded was refused. The entry log line also shows the forward's range, the short put's delta
range and whether that would change the strike.

**Not solved: prices that move but run late, and a leg's own old price.** The [quote study](#quote-study-how-old-are-the-option-prices)
is measuring this. Until it is answered, it blocks going live. The ETF's own price is Tiger's free delayed quote, about 15
minutes old: the 20-day-average and up-morning filters use that.

**How exact is the delta?** Against an independent American option model with 4% interest and a dividend, about 0.002 off
for the monthly spreads and almost nothing for same-day (`LiveDeltaReferenceTest`, made-up examples).

**Credit:** worked out exactly to the half cent and compared with the minimum unrounded. Rounding each leg first had
turned a 0.300 credit into 0.31.

### Quote study: how old are the option prices?

Tiger's [documentation](https://docs-en.itigerup.com/docs/quote-option) describes its times only as "time of the mid price",
"time of the mark price" and "time of the latest trade", in milliseconds. It doesn't say how the mid is made, or whether
chain quotes run late. (It does say the greeks are updated once a day and aren't for intraday use, which is the frozen delta.)

So every look at a chain is measured and written to `quotes/DATE.csv`, next to the arrival time on this computer:

- how old the mid and the mark times are, for the quotes that set the forward and for the two legs, and how many of those
  quotes had a time at all (coverage);
- how far apart those times are, within each group and across all the quotes of a decision together;
- **whether the mid or mark time moves when the bid or ask moves**, and stays when they stay: only then does it show the age
  of the quote. Later, unchanged, earlier and missing are counted apart, so a missing time never looks like disagreement.
  The last-trade time never shows it, since an option can be quoted all day without trading;
- frozen chains, strikes that disagree, how far the delta could be off, and whether that would change the strike.

`scripts/check.sh quotes` prints the report, and so does the Friday message. Below 10 usable sessions it says not to
conclude anything. A session is usable when two looks at the same chain, made while that day's market was open, both had mid
times. Dates are counted separately, and nothing is compared overnight. It counts how often the external review's trial limits (30 s old, 10 s apart, 0.010 delta) would have been
passed. **None of it is applied to trading.** The bot only looks at a chain when it has an open spread or wants a new one.

### Exit study: would other exits earn more?

A log-only comparison: the same spreads, followed under the bot's exits, without the stop, and held to the expiry day. It places no
orders and changes no trade. The rules and pass marks were written before the first result: [EXIT-STUDY.md](EXIT-STUDY.md).
It looks every 30 minutes, after the bot's own check, and writes `exits/spreads.csv`. `scripts/check.sh exits` prints the report, and so does a
Friday message. `TIGER_EXIT_STUDY=false` switches it off.

### Premium study: was the premium worth it?

Also log only. For the same spreads it saves the swing the options expected at entry (`premium/spreads.csv`), and after expiry the swing that really
came. The rules were written before the first result: [PREMIUM-STUDY.md](PREMIUM-STUDY.md). `scripts/check.sh premium` prints the report, and so does
a Friday message. `TIGER_EXIT_STUDY=false` switches it off too.

### Settings in force

The log shows the settings the bot really runs with, at the start and once a day (`[settings]` lines; `scripts/check.sh tiger`
shows them too): paper or not, capital, open spreads, widths, limits, the drawdown gate in dollars, extra costs, same-day on
or off, where delta comes from, the rules version, and that quote age is unverified. No account number or key. If something
differs from the registered paper test, the log and the Telegram start message say so.

## Scorecard: when is a strategy good enough?

Every Friday at 16:10 New York (Saturday 2:40 am IST) the bot sends one pass/fail line per strategy, from its
trades file. Paper fills are kinder than real ones, so every number takes an extra USD 3 per contract off each
of the four orders of a spread (USD 12 per spread; `TIGER_SCORECARD_STRESS`, 0.03 per share). The worst drop is
measured against the money you would really trade (`TIGER_SCORECARD_CAPITAL_USD`, 10,000 as an example), not the demo
account's USD 1M. The check (`CHECK_ONLY=true`) prints it too.

| Gate | Monthly spreads | Same-day spreads |
|---|---|---|
| Enough trades | 30 closed spreads and 12 weeks | 60 spreads on 60 different days |
| Expectancy (average stressed P&L per spread) | above 0 | above 0 |
| Profit factor (stressed wins / stressed losses) | 1.35 or more | 1.30 or more |
| Worst drop (closed trades, stressed) | 8% of capital or less | 6% of capital or less |

**Rules are frozen during a test.** Every trade records a short fingerprint of the rules it was made under (the
`rules` column of trades.csv, e.g. `v3f9a0c12`; also in the start message). The scorecard counts only trades made
under the rules in force now and says how many earlier ones it skipped. Change a setting (delta, width, credit,
exits, loss limits) and the count starts again from zero; the travel pause doesn't count as a change. So resist
tweaking after a few bad weeks: otherwise each week measures a different strategy and the gates never mean anything.

Two more checks once there are 10 or more trades: a **Monte Carlo** line (whole weeks of trades resampled 2,000
times; once the sample is complete, the cautious 5% average per spread must be above zero too), and **"just holding
SPY"** since the first counted trade, against the strategy's stressed P&L on the same capital.

The verdict is NOT ENOUGH DATA until the sample is complete, then HOLD IN PAPER / RETIRE if any gate fails, or
ALL GATES PASSED. Passing switches nothing on: going live always needs the owner's decision and starts at the
smallest size. Three or four weeks of paper prove the plumbing works, not that a strategy makes money.

## "Expected work missing" alerts

The bots can look healthy (container up, connected) while their work has quietly stopped. Each job reports when it
last finished cleanly, and a separate watcher sends one WARNING on Telegram if a job is overdue during its window
(weekdays, New York time), then "OK again" when it recovers:

| Job | Window | Warns after |
|---|---|---|
| Tiger monthly-spread check | 9:46-15:50 | 15 min without a clean check |
| Tiger same-day check (if on) | 9:46-15:50 | 6 min |
| IBKR small-cap scan (small-cap mode) | 9:32-10:59 | 5 min |
| IBKR opening-range check (ORB mode) | 9:36-11:59 | 12 min |
| IBKR link check | 8:06-16:59 | 12 min |
| IBKR history capture | from 16:30 | not done by 17:15 |
| IBKR SPY forward record | from 16:25 | not done by 17:15 |

The collector also warns when it saves fewer symbols than asked (daily: "WARNING: collector saved 7 of 13 symbols";
same-day snapshots: a warning only when one fails).

## Setup (once)

You need the Tiger setup from [TIGER.md](TIGER.md) steps 1-3 (the Demo config file in `secrets/` and the API
options data). Then:

```bash
git pull
docker compose --profile tiger-trader build tiger-trader
```

### 1. Check (read-only, any time)

```bash
CHECK_ONLY=true docker compose --profile tiger-trader run --rm tiger-trader
```

Look for:
```
[check] paper account ***1234: OK
[check] SPY 731.48 (delayed) at ...
[check] 20 daily closes, 20-day average 712.30: above, entries allowed
[check] SPY option positions: none
[check] bot state: no spread open, week +USD 0.00
[check] today's spread: 2027-01-29 695/690 put spread, credit about 1.25 (max loss USD 375)
[check] CHECK OK
```
If the daily closes line says FAILED, the bot works but won't open spreads (it needs the 20-day average): send me
the line.

### 2. Smoke test (places and cancels two orders, only outside US market hours)

Run it before 7:55 pm IST (09:25 New York) or after 2:35 am IST:

```bash
SMOKE_TEST=true docker compose --profile tiger-trader run --rm tiger-trader
```

It buys 1 put at 0.05 (far below its price) and places a spread asking an impossible credit, while the options
market is closed, so neither can fill; then it cancels both and checks nothing is held. Expect `SMOKE TEST OK`
(also on Telegram). The multi-leg line may say REJECTED: that's fine, the bot trades one leg at a time.

### 3. Start

```bash
docker compose --profile tiger-trader up -d tiger-trader
docker compose logs -f tiger-trader
```

Telegram: `Tiger PAPER trader started` with the rules. It checks every 5 minutes from 09:45 to 15:50 New York
(8:15 pm to 2:20 am IST) on trading days.

## What you'll see on Telegram

| When | Message |
|---|---|
| Start | `Tiger PAPER trader started.` + the rules, and any open spread |
| Daily, ~10:00 NY | Either `OPENED SPY 2027-01-29 695/690 put spread for a credit of 1.25 ...` or why not (below the average, credit too small, weekly limit, ...) |
| Exit | `CLOSED ... (take profit): +USD 58.70 after fees. Week +USD 58.70.` (or stop loss / time) |
| ~15:45 NY | One status line: the open spread's value and open P&L, or "no spread open" |
| Problem | `HALTED: ...` (see below) or `error (will retry)` |

## Files

In the `tiger-trader-data` volume, `/app/data/tiger-trader/`:

- `trades.csv`: one row per finished trade: dates, strikes, fill prices, credit, fees, P&L, reason and the rules version;
- `state-SPY.properties`, `state-QQQ.properties`, `state-IWM.properties`: each symbol's open spread (don't edit while the bot runs; an older `state.properties` is renamed to the SPY one automatically);
- `HALT`: only present when the bot stopped itself.

```bash
docker compose --profile tiger-trader exec tiger-trader cat /app/data/tiger-trader/trades.csv
```

## Resuming after a HALT

1. Read the reason on Telegram or with `docker compose logs tiger-trader | grep HALT`.
2. Open the Tiger app, paper account: make the SPY option positions match what the bot expects (or close them all
   and also remove that symbol's `state-XXX.properties` if no spread should be open).
3. Remove the HALT file:
   ```bash
   docker compose --profile tiger-trader exec tiger-trader rm /app/data/tiger-trader/HALT
   ```

## Stop it

```bash
docker compose stop tiger-trader
```
An open spread stays in the paper account; when the bot starts again it picks it up from the state files.

## Settings (optional, in `.env`)

`TIGER_SCORECARD_CAPITAL_USD` (10000, an example) and `TIGER_SCORECARD_STRESS` (0.03): the Friday scorecard. `TIGER_TRADER_UNDERLYINGS` (`SPY,QQQ,IWM`; only these three are allowed until single stocks get an earnings filter), `TIGER_TRADER_MAX_OPEN` (1), `TIGER_TRADER_MAX_LOSS_USD` (250), `TIGER_TRADER_WEEKLY_LOSS_USD` (250), `TIGER_TRADER_PAUSE_ENTRIES`
(for example `2027-01-02..2027-01-08`: no new spreads on those New York dates, exits keep running; set it before
time away with the computer off, then `docker compose --profile tiger-trader up -d tiger-trader`; empty for none). The strategy itself (delta, width, days,
take profit, stop) is fixed in code (`Rules.java`) so paper results stay comparable; change it only together with
the docs and tests.

## Honest expectations

Selling put spreads wins most of the time and loses more when it loses: a few weeks of paper wins prove little. The
plan stays: paper for 2-3 months, compare with a backtest on the collected option chains, and only then talk about
real money. Personal experiment, not financial advice.

## "Still here"

Every minute, day and night, the trader writes `heartbeat.txt` in its data folder: when its last round began and ended, when the last check went well, how many spreads are open, and whether it is
halted. It does so with no spread open too, so something outside can tell quiet from stuck. The trader never reads the file, and if it can't be written, trading goes on and the log says so once. No price,
strike or amount is in it.

A spread that is only being settled, or whose long put has no buyer and is left to expire, isn't under `open` but in a line of its own (`ending`): nobody asks for its price any more.

**Prices are shown apart from being alive.** For each open spread it says when its own two options last had a usable bid and ask in the trader's own check (`open_prices`), and when one of those four prices
last changed (`open_moved`). Empty answers, other stocks and the looks of the exit and premium studies don't count. How old Tiger's quotes are stays `unknown`: its times belong to trades and mid prices
and prove nothing about a quote.
