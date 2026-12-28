# Can we pay less for the options trades?

Idea 9 from the [ideas list](IDEAS.md), worked out on 25 December 2026. A comparison on paper: no rule, setting or trade has changed.

## The short answer

- Tiger takes about **USD 12 per spread** because of its **minimum per order**, not its price per contract.
- Other brokers would charge about USD 2 to 4 for the same trade.
- **A cheaper broker alone doesn't make this strategy pay.** By our best guess it would leave about USD 5 a spread, before the cost of poor fills. That
  is around USD 100 a year.

So: don't move now. Finish the paper test, and look at this again only if the strategy passes.

## Why Tiger costs USD 12

One spread is four orders: two to get in, two to get out. Each order is for one contract.

| Per order of one contract | Price | Minimum | We pay |
|---|---|---|---|
| Commission | 0.65 | 1.99 | 1.99 |
| Platform fee | 0.30 | 1.00 | 1.00 |
| Clearing and regulator | 0.04 | | 0.04 |
| **Total** | **0.99** | | **3.03** |

Four orders make USD 12.11. Our own spread of 22 to 24 December was charged USD 12.09, so the sums fit.

Sending both halves as one combined order doesn't help: Tiger's fee page says each half is charged as if sent separately.

## The same spread elsewhere

One spread, in and out, one contract each. Prices read on 25 December 2026.

| Broker | In and out | Can our bot use it? |
|---|---|---|
| **Tiger (now)** | **12.11** | Yes, it runs there on paper |
| Interactive Brokers | 4.15, plus exchange fees | Not yet: needs options permission and a **margin** account with at least $2,000. A cash account may not hold these spreads. We plan a cash account |
| Tiger's low-fee plan | 2.75 | Seen for another region only. Worth asking Tiger |
| tastytrade | 2.45 | Has an interface for bots. Needs a margin account. Our account may be accepted (other sites say so; not confirmed by them) |
| moomoo | 2.15 | Doubtful: our region isn't on its list for trading by bot. Minimum fee per order not confirmed |

Any move means a new account, a new connection to write and test, and the paper test starting again.

## What is left after fees

The only estimate we have of the profit before fees is one [Reddit test](IDEAS.md): about USD 13 on a 5-wide spread, so about USD 8 on our 3-wide one.
We have not checked it. It uses middle prices, and holds to the end.

| | Left per 3-wide spread | Width where fees eat everything |
|---|---|---|
| Tiger (now) | **-4** | 4.7 |
| Interactive Brokers | +4, less exchange fees | 1.6 |
| Tiger's low-fee plan | +5 | 1.1 |
| tastytrade | +5 | 0.9 |
| moomoo | +6 | 0.8 |

At 15 to 20 spreads a year, USD 5 each is **USD 75 to 100 a year**, while a single bad spread can lose about USD 250.

**Poor fills cost as much as fees.** On the one day we measured, a 3-wide SPY spread brought in about USD 10 less at the price buyers really offered
than at the middle price. That is the worst case, and on the way in alone. No broker's price list removes that.

## Could we fix it at Tiger?

| Change | Fee per spread | Why not now |
|---|---|---|
| Two spreads at once | 6.13 | Twice the money at risk: about USD 500 |
| Three at once | 4.14 | About USD 750 at risk |
| Three spreads 1 wide instead of one 3 wide | 12.41 for all three | Same risk, same fees, nothing gained |
| 5 wide | 12.11 | Fees weigh less, but about USD 400 at risk in one trade |
| Hold to the last day | 6.05 if both halves end worthless | Already being measured by the [exit study](EXIT-STUDY.md) |

**More money at risk is not a way to save on fees.** It only makes sense for a strategy that has shown a profit.

## What to do

1. **Ask Tiger one question** (free): "Is there an options plan without the minimum fee per order for my account?" If yes, fees fall from USD 12 to
   about USD 3 with no other change.
2. **Leave the paper test alone.** It counts Tiger's real fees, so it answers the right question.
3. **At the real-money decision:** if the spreads only make money without the fees, that is a fail at Tiger. Then compare brokers again, with fresh prices.

## Sources

- Tiger: [options fees](https://www.tigertrade.app/help/detail/77314334), and the fees on our own paper orders
- Interactive Brokers: [options prices](https://www.interactivebrokers.com/en/pricing/commissions-options.php),
  [spreads need a margin account](https://www.interactivebrokers.com/support/faq/articles/order-rejection-information-71865831)
- tastytrade: [prices](https://tastytrade.com/commissions-and-fees),
  [spreads need a margin account](https://tastyworks.freshdesk.com/support/solutions/articles/43000435260-short-credit-vertical-spread)
- moomoo: options fees as shown in search results (the page itself didn't open),
  [where bots may trade](https://openapi.moomoo.com/moomoo-api-doc/en/intro/intro.html)
- Tiger's low-fee plan: [described here](https://www.forexbrokerlisting.com/stock-brokers/tiger-brokers/fees/), not by Tiger itself

Clearing and regulator fees are taken as USD 0.04 a contract everywhere; tastytrade adds 0.10 for clearing.
