# taihoro-trader

A small, rules-based trading bot that runs on a computer at home. It trades **paper money** (a practice account) at
Interactive Brokers and Tiger Brokers, writes down everything it does, and checks its own results every day.

!!! warning "Paper trading only"

    None of the strategies has shown a reliable profit yet. That is what the bot is for: finding out, with practice
    money. Nothing on this site is financial advice.

## Where do you want to go?

<div class="cards" markdown>

- **[Set up your own copy](GETTING_STARTED.md)**

    Step by step, with a check after each step.

- **[A trading day, hour by hour](SCHEDULE.md)**

    What happens when, in New York time and IST.

- **[All strategies compared](STRATEGY-COMPARISON.md)**

    What was tested, what failed and what is still running.

- **[Watching the logs](LOGS.md)**

    One command per app, and how to read what you see.

- **[After a restart or lost connection](RECOVERY.md)**

    How the bot finds out what it missed.

- **[Architecture and diagrams](ARCHITECTURE.md)**

    Eighteen pictures of how it all fits together.

</div>

## All strategies on one page

[![Strategies at a glance: small caps, opening range, monthly options spreads and same-day options spreads side by side](img/strategies-at-a-glance.png)](img/strategies-at-a-glance.png)

## The parts

| Part | What it does |
|---|---|
| `ibkr-trader` | Finds and trades US stocks at Interactive Brokers (paper) |
| `ib-gateway` | The logged-in connection to Interactive Brokers |
| `tiger-trader` | Trades options spreads at Tiger Brokers (paper), optional |
| `tiger-collector` | Saves option prices for research, never trades, optional |
| `backup` | Copies everything to your own Google Drive once per trading day, optional |
| `im-here` | Lets an outside service warn you when the bot goes silent, optional |
| `fill-check` | Checks after the close whether the paper fills were possible, optional |
| `watcher` | Looks at what the bots leave behind and notices when one is stuck, optional |
| `crypto-forward` | Simulates one crypto rule with invented money, optional |
| `price-download` | Fetches old stock prices for a test, then ends, optional |

## How it stays careful

- Every stock purchase goes out together with its stop-loss, which stays at the broker even if the bot is off.
- Limits per trade, per day and per week. When one is reached, the bot stops buying.
- Stocks are sold before the market closes. The options spreads are held for weeks and watched by the bot itself.
- No AI decides about orders. The rules are plain, tested code.
- Tests are written down before they are run, and a strategy that fails is dropped.

The code is on [GitHub](https://github.com/ksktechai/ibkr-trader).
