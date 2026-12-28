# Real-time market data (needed for both strategies)

Without a market data subscription, IBKR gives the API **delayed** prices, about 15 minutes behind. The bot then
sees 09:28 at 09:44. On 2026-12-21 the small-cap bot did exactly that: it thought the market hadn't opened yet.

The bot now refuses to trade when bars are behind (more than 3 minutes on 1-minute bars, more than 7 on
5-minute bars) and sends one Telegram message a day: "NO TRADES: market data is delayed ...".

## What to subscribe to (non-professional, in the live account)

Client Portal -> Settings -> Market Data Subscriptions (check prices and wording there; they change):

1. **US Securities Snapshot and Futures Value Bundle**: USD 10 a month, waived in any month the account generates
   USD 30 or more in commissions. On its own this gives *snapshot* quotes for stocks, not streaming.
2. **US Equity and Options Add-On Streaming Bundle**: streaming NYSE (Network A), AMEX (Network B) and
   NASDAQ (Network C). This is what makes the API's bars real-time. About USD 4.50 a month on top of the bundle.

You'll be asked to confirm non-professional status. Answer the questionnaire truthfully.

## Share it with the paper account

Client Portal -> Settings -> Account Settings -> Paper Trading Account -> "Share real-time market data
subscriptions with paper trading account" -> Yes. It can take until the next day to apply, and only one session
can use the data at a time: if you're logged in to TWS or the mobile app on the live account with market data,
the paper session may fall back to delayed data.

## Check it worked

**Quick answer (since 2026-12-23):** `scripts/check.sh data`. It runs the read-only connection check, which asks IBKR
for SPY's newest 1-minute bar (premarket included) and compares it with the clock, using the same 3-minute limit as
the bot's own refusal to trade. It works from 04:00 New York (2:30 pm IST), so you can check before the open:

```
[check] market data: REAL-TIME (newest 1-min SPY bar ends 08:44 New York, 1 min ago)
[check] market data: DELAYED (newest 1-min SPY bar ends 08:29 New York, 16 min ago): ...
```

**Live-quote check (since 2026-12-24).** The same command also asks IBKR for one live quote each of SPY, AAPL and IBM
(one per US data network) and prints whether this login may see them. This should answer even when the market is
closed. It is read-only and places no orders:

```
[check] live quote SPY (ARCA): YES (live quotes)
[check] live quote AAPL (NASDAQ): NO (IB 10089: ...)
```

`YES` = real-time quotes arrive. `NO` = not subscribed, or not shared with paper. `PARTLY` = one of the exchanges is
missing. `BLOCKED` = the live account is logged in elsewhere. `LIKELY` or `UNKNOWN` = no clear answer, try later. IBKR has no call
that lists your subscriptions. The bars line still decides, because the bot trades on bars.

The same lines are in every `CHECK_ONLY=true` run. Manual way, from the trading bot's own log:

```bash
docker compose logs --no-log-prefix ibkr-trader | grep -A1 "incl. premarket" | grep "<<<" | tail -2
```

During market hours, the `last Candle[start=...]` time (UTC) should be one or two minutes before the log line's
time (New York; add 5 hours in winter, 4 in summer). If it's about 15 minutes behind, the data is still delayed.
