# Amendment 1 to the three registered small-cap tests

**29 December 2026, before the first result of any of them.** It changes how an order is filled in the [exit test](SMALLCAP-EXIT-TEST.md), the [random-entry test](RANDOM-ENTRY-TEST.md) and the [history test](SMALLCAP-HISTORY-TEST.md).
The original pages stay as they were, with a note at the top. **No pass mark, date, period, version or setting changes, and neither does the live bot:** its order still goes out at once and waits 5 minutes.

Original registrations in Git: exit test `aafb665`, random-entry test `f12d230` (both 24 December; premarket note `311e1ab` of 26 December), history test `5a37314` to `d4936cb` (26 December).

## Why

Two independent reviews on 29 December found faults in the backtester's fills, which all three tests name as their rule:

1. **Prices from before the order.** The bot sends its order about 15 seconds into a minute. The backtester let it fill in that same minute, also at its opening price, which was gone by then.
2. **A gain from a gap.** A stock that opens far below the stop was bought at that opening price and "sold" at the stop, a price that wasn't there. A loss looked like a profit.
3. **Files that end too early.** The sale before the close went by the last minute in the file. A file cut off at 10:15 gave a made-up sale in the morning.

## What was known when this was written

- **Two paper trades**, 24 December (RGP, a loss) and 28 December (EHGO, booked as a gain, its sale not verified).
- **Two virtual trades inside the sample of the exit and random-entry tests**, both by the old rule and with the 2R target: RGP on 24 December, -1.00R, and EHGO on 28 December, -0.91R. The prices of both days were looked at closely.
- **This change is not neutral for them.** EHGO was bought by the old rule at 4.802, a price from before the order. From 09:35:47 to 09:40:47 it was halted. So by the new rule its order isn't filled, and **a known loss leaves the sample.** What
  happens to RGP hasn't been worked out.
- No result of 3R or of no target, no random entry and no price of the history test's two stages had been seen.

Because of that, the exit and random-entry tests are worked out **twice: with all days, and without 24 to 28 December** (the clean days).

- **When it ends (an amended stopping rule, and named as one):** at the end of the first whole week in which both, the days with and without 24 to 28 December, hold at least 60 filled trades on at least 25 different days each. Only the number of trades and days decides, never a result.
- **The original rule stays visible:** the first whole week in which all days together reach 60 trades on 25 days. The result at that point is shown too, for information. Nobody chooses between the two ends: the later, common one counts. If the two differ in the verdict, that is said.
- **A week** is Monday to Friday in New York, and a trade belongs to the week and day in which its order was sent. The first week has only 24 and 25 December (a holiday). Without the known days the first week is 29 to 31 December. The weeks drawn at random are these weeks.
- **The last week that can count ends on Friday, 25 June 2027.** 28 to 30 June, the days before the registered deadline of 30 June, are only a part of a week and aren't used. If the days without the known ones haven't reached 60 trades on 25 days by then, there is no verdict.
- **The seed is 20261229**, for every random draw in both tests and both versions of the days.
- Both must pass. **If they choose different exits, the choice waits**, even if each of them passes. If one passes and the other fails, there is no verdict.
- The known outcomes above and the history of the registration stay on this page.

## The rule from now on

The same for every version, for both sides of the random-entry test and for both stages of the history test. In the code: `LaterFills` (one class for all), `ExitArms`, `PastDay`.

| | Rule |
|---|---|
| **When an order can fill** | Only in whole minutes that begin after it was sent and end before it expires. Sent at 09:35:15, it expires at 09:40:15, so the minutes 09:36, 09:37, 09:38 and 09:39 count |
| **The two pieces left out** | (09:35:15 to 09:36:00, 09:40:00 to 09:40:15.) A touch there **alone** is no fill. It takes none away either: if one of the whole minutes fits, the order is filled, whatever the pieces did before or after. Every touch is counted and shown |
| **Price of the purchase** | The minute's opening price if it is at or below the limit, else the limit |
| **Opening at or below the stop** | Bought and sold at that opening price, less the usual 0.05%. Never at the stop |
| **Stop and target in one minute** | The stop counts. In the minute of the purchase the target counts only if the purchase was at the opening price |
| **A later minute that opens below the stop** | Sold at that opening price, less 0.05% (as before) |
| **Sale before the close** | By the clock: the minute that ends at 15:50 (12:50 on half days), or the next one with a trade |
| **Minutes without volume** | Nothing trades in them |
| **Minutes that aren't there at all** | IBKR's files (exit and random-entry test) hold every minute from a stock's first trade on, also the empty ones. So a missing one, from the order to the sale before the close, is missing data: "incomplete". Massive (history test) leaves out minutes without a trade, so the two look the same: see "Missing or quiet" below |
| **Halts** | The trade stays in. After it, the first price counts. 5 minutes or more without a trade while waiting or holding is counted and shown as "perhaps a halt" |
| **Prices that begin after the order or end before the sale before the close** | "Incomplete": no result, whatever happened in between, so that a stock-day is never kept because its trade ended early. Listed one by one |
| **Costs** | Unchanged: IBKR's fees, 0.05% on stops, 0.02% on the sale before the close |

**Exit test.** An order counts in all three versions or in none. If one version has no answer, the order is listed and left out of all three.

**Random-entry test.** A random entry is sent at second 15 of the drawn minute, like the bot's own. Stock-days with incomplete prices are out on both sides, before anything is drawn. A draw that isn't filled is drawn again, as registered.
A real order starts at second 15 as well, or at the second the stock was first seen if that is later in the same minute.

**History test.** What fills or doesn't also decides about the cash that is left, the day's result, the daily stop and until when the bot is busy. So the rule sits inside the walk through the day, not in a report afterwards. After an order without an
answer the rest of that day isn't played, because neither the cash nor the bot's next free moment is known; such days are listed.

**The number of trades** a test needs is counted by the new rule, and only with orders that have an answer.

## Orders without an answer

They are listed one by one and never count toward the number of trades. No invented result is ever added to a total. But if they can change the decision, **there is no verdict**.

**No number is a limit.** Bought at 4.85 with a stop at 4.55, a sale at 4.25 after a gap loses 2R before costs, and one at 3.05 loses 6R. So what follows are stress scenarios. They can show that a verdict is shaky. They can never prove that it is safe.

**The stress.** Every missing order is given the larger of 5R and the largest amount seen among the orders with an answer, against the verdict. "Largest amount" means their worst or best result; for the exit test, the largest difference between a version and 2R. A loss of 1R each is shown as well, only as an example.

**It is put through every rule that decides**, not only through the average:

- Exit test: the missing orders as a difference between the version and 2R (the same amount for all versions would cancel out), in the average, in the weeks drawn at random, in the result above zero and in the result without the three best trades. Where one version has an answer and another doesn't, the known one is used for this purpose only.
- Random-entry test: in the average of the real side against the random sets.
- History test: in every line of the table of pass marks, also the days that are taken out and the blocks of 12 months. One loss can't stand for the rest of a day, so for a day that stops early the amounts are those of whole days. The report gives the time that wasn't played and says that later orders, the cash and the day's
  result are unknown.
- **Where the losses fall matters.** Each is worked out twice: in the weeks to which the missing orders belong, and all of them in the one week in which they hurt most.

**The decision:**

- If the stress turns any pass mark around, there is **no verdict**.
- If it doesn't, that alone doesn't clear the verdict. The report also gives the amount that would turn it around, and lists each missing order with the reason why its answer is missing. An order that may have been held through a halt, or whose reason isn't known, is an open case that could be worse than any stress. While there is one that could turn a pass mark
  around, there is no verdict either.

## Missing or quiet (history test)

Four missing minutes can be a halt, a stock nobody trades, or a hole in the prices. From one stock alone nobody can tell. So before an order with missing minutes counts as "not filled", the other stocks downloaded for that day are looked at: if none of them has a price in those minutes either, it is a hole, and the order is "incomplete". This is
checked apart, before any result is worked out, and the number of such cases is shown.

**The old rule's result is shown beside the new one** in every report, marked as faulty. The new one counts.

**The code check** (history test) still compares the program's walk through a day with the bot's own replay, order by order. Both use the replay's old fills there, because the replay stays as it is. It is a **legacy comparison only**, and its output says so: it shows that the walk is right, nothing about the new fills. Those have tests of their own.

## What isn't built yet

The programs that run the exit test, the random-entry test and the two stages. They are built when their sample is complete, and must keep to this page. For the random-entry test that means: **fills version 2 on both sides, and no stock before the minute in which the scanner really showed it first.** `ExitArms` is ready and
connected to nothing. No result of any of the three has been worked out.

## What this rule is not

- **Not a guarantee of caution.** It misses real purchases: EHGO's 75 shares on 28 December were bought at 09:35:18, three seconds after the order, and this rule doesn't see them. If orders that fill in the first 45 seconds end worse than the others, leaving them out makes the result look better.
  That is why the cases are counted.
- Minute prices don't say in what order prices came, nor how many shares were there.

## Which version

**Fills version 2.** Merged with commit `f3fb208` on 29 December 2026, before the first result. Any further change needs a page of its own, before the result it concerns.
