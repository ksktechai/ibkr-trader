# Small caps with worse fills (report only)

**Written on 26 December 2026, before this report was built or had shown anything.** The 2 and 5 cents are not new: they are in the agreed
[stop rules](STOP-RULES.md) and in idea 13 of the [ideas list](IDEAS.md). They don't change after seeing a result, and no other number is tried.

What was already known: one paper trade (RGP, a loss of about 60) and three days of virtual trades from the daily messages.

## The question

Paper sells at exactly the stop price. In real life a stop on a small, fast stock often sells a few cents lower. **Would the results still be a profit
if every stop had sold 2 or 5 cents lower?**

**It changes no trade, rule or limit.** It only reads files the bot has already written.

## How it is worked out

- **Only stops change.** Each share sold by a stop gets 2 (or 5) cents less than was written down. Buys stay: the bot never pays more than its limit. Targets
  stay: they are limit orders. The sale before the close stays too, although a real one could also be a little worse.
- **Two groups, never added together:**
    - **Paper trades:** what the paper account did, from the bot's journal. Results are the bot's own after-fee figures for each trade, because IBKR only gives a total for the
      day.
    - **Virtual trades:** every scanned stock with none of the daily limits ([HISTORY.md](HISTORY.md)). They already count 0.05% on stops, and the cents come on
      top. Many are the same stocks as the paper trades, so they are no second proof.
- **Everything since the start** is counted, not only this week.
- A trade still open, or with a part whose result isn't known, is left out and counted as such.
- **Average before costs, average costs and what is left** are shown per trade. Costs are the fees plus the extra cents.

## The ones we missed

An order that doesn't fill within 5 minutes is cancelled. Paper can't show what that cost. So for each one the saved 1-minute prices are followed from the order until 10 minutes
before the close: did the stock reach the order's **target first, its stop first, or neither**? If one minute touches both, the stop counts.

If the missed ones mostly reach the target, the good ones run away from us. It is a count, not money: we didn't buy them.

## When does it mean something?

- **Paper: 100 closed trades**, the number in the stop rules. Below that the report says **TOO FEW TO JUDGE**. From 100 on it says whether the
  stop rules' condition is met: a total above zero as written down, with 2 cents and with 5 cents. That condition is one of several, and
  the owner decides.
- **Virtual: the same 100** before it means anything. It is information only and never counts as the condition.
- **Missed ones: 30** in a group. Below that it says too few.

## Known limits

- 2 and 5 cents are assumptions, not measurements. A trading halt can cost far more.
- The same cents weigh more on a cheap stock with a close stop.
- Only real orders can show real fills (idea 12).

## Where to see it

In a second message after the weekly summary, on Fridays at 16:40 New York (3:10 am on Saturday in India), and with `/week`. It is saved in `data/weekly/` too.
