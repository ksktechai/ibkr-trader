# Telegram setup

The bot uses Telegram to tell you what it is doing and to take three commands from you.
This takes about 10 minutes and only needs the Telegram app and a web browser.

You will end up with two values:

| Value | Looks like | Secret? | Where it goes |
|---|---|---|---|
| **Bot token** | `123456789:AAH...` (long) | **Yes**, it controls your bot | `secrets/telegram_token.txt` |
| **Chat ID** | `1234567890` (just digits) | No | `.env` as `TELEGRAM_CHAT_ID` |

---

## Step 1: Create the bot

1. In Telegram, search for **@BotFather** (the official one has a blue tick) and open the chat.
2. Send `/newbot`.
3. BotFather asks for a **name**. This is the display name; anything works, e.g. `taihoro_trader_bot`.
4. BotFather asks for a **username**. It must be unique and end in `bot`, e.g. `taihoro_trader_bot`.
   If it is taken, try another, e.g. `yourname_taihoro_trader_bot`.
5. BotFather replies **"Done! Congratulations on your new bot"** with a link `t.me/<username>` and a line
   **"Use this token to access the HTTP API:"** followed by the token.

Keep that message open; you need the token in Step 3.

> Never paste the token into a chat, an issue, a screenshot or a commit. If it ever leaks, send `/revoke` to
> BotFather, pick the bot, and use the new token it gives you.

## Step 2: Find your chat ID

1. Open your bot with the `t.me/<username>` link from Step 1 (or search for its username).
2. Tap **Start**, then send any message, e.g. `hello`.
3. In a web browser, open this address, replacing `<TOKEN>` with your token (no `<` `>`):

   ```
   https://api.telegram.org/bot<TOKEN>/getUpdates
   ```

4. You will see text like this. Your chat ID is the number after `"chat": { "id":`

   ```json
   "chat": {
     "id": 1234567890,
     "first_name": "...",
     "type": "private"
   }
   ```

**If you see `"result": []`** (empty): you have not messaged the bot yet, or you messaged a different bot.
Send `hello` to *your new bot* and reload the page.

**If you see `"ok": false`**: the token in the address is wrong. Copy it again from BotFather.

## Step 3: Save both values on the home lab

In the `taihoro-trader` folder on the home-lab machine:

```bash
# 1. The token, in a file only you can read
mkdir -p secrets
printf '%s' 'PASTE_YOUR_TOKEN_HERE' > secrets/telegram_token.txt
chmod 600 secrets/telegram_token.txt

# 2. The chat ID, in .env
cp .env.example .env        # only the first time
nano .env                   # set: TELEGRAM_CHAT_ID=1234567890
```

Check:

```bash
cat .env | grep TELEGRAM_CHAT_ID     # shows your chat ID
wc -c secrets/telegram_token.txt     # shows a number around 46, not 0
```

Both `secrets/` and `.env` are in `.gitignore`, so they are never committed.

## Step 4: Check it works

Start the bot (see README "Run on paper"). Within a few seconds Telegram shows:

```
taihoro-trader started: mode PAPER, broker ibkr, active
```

Then send `/status` to your bot. It replies with mode, connection, trades today and this week's P&L.

The first time it starts, it may also answer the `hello` you sent in Step 2 with the list of commands. That is normal.

## What the bot sends you

| Message | When |
|---|---|
| `taihoro-trader started ...` | Every start or restart |
| `Ready for <date> ...` with prices and USD cash | 09:20 New York time, every trading day. A WARNING here means it will not trade |
| `BUY 15 SOXL limit ... stop ... target ... worst case -$...` | When it places a trade |
| `Skipped SOXL breakout: ...` | When a signal was found but a safety rule said no |
| `Filled: bought 15 SOXL at 31.22` | IBKR filled the entry |
| `Target hit: sold ... about +$23.50 after fees` / `Stopped out: ... about -$14.60 after fees` | The target or the stop filled |
| `No fill: the SOXL entry was not filled by 11:30 NY ...` | The entry price was never reached; no trade that day |
| `REJECTED by IBKR: ... <reason>` | IBKR refused an order (e.g. permissions, funds) |
| `Closed before the bell: ...` | 15:50 New York time (12:50 on half days), if anything was still open |
| `WARNING: IBKR connection LOST ...` / `IBKR connection restored.` | The link to IB Gateway dropped / came back |
| `WARNING: IBKR UNREACHABLE since 10:02 New York ...` / `IBKR reachable again ...` | The gateway runs, but has lost its own line to IBKR for more than a minute / has it back. No buying meanwhile ([RECOVERY.md](RECOVERY.md#when-the-gateway-loses-ibkr)) |
| `WARNING: it is time to sell before the close, but IBKR is UNREACHABLE ...` | The bot keeps trying; check your positions in the IBKR app |
| `Found in IBKR's records: Filled: bought ...` | A fill the bot missed (restart, lost connection), now booked ([RECOVERY.md](RECOVERY.md)) |
| `NO NEW TRADES yet: IBKR's records ... can't be read` | After a reconnect IBKR hasn't answered yet; tries again every minute |
| `The sale of 15 SOXL before the close never happened ...` | The bot stopped, or the sending failed, between writing the sale down and sending it. Proven with IBKR's records; it tries again if there is time |
| `ALERT: the sale of 15 SOXL is at IBKR but hasn't finished ...` / `ALERT: the bot doesn't know whether its sale of 15 SOXL happened ...` | Look in the IBKR app. The bot doesn't sell a second time without proof ([RECOVERY.md](RECOVERY.md#was-it-sold)) |
| `CHECK SOXL in the IBKR app: the bot doesn't know whether its sale ...` | The same, still open the next morning. No buying until `/resume` |
| `CHECK SOXL in the IBKR app: IBKR's prices for order 41 don't fit together ...` | The shares are booked, the price isn't trusted. No buying until you've compared it and sent `/resume` ([RECOVERY.md](RECOVERY.md)) |
| `ALERT NO STOP: the bot holds 300 RGP, but IBKR has a stop-loss for 0 ...` | Shares without protection (checked every 5 minutes). The bot only reports it and sells before the close as always; look in IBKR |
| `ALERT WRONG STOP: the bot holds 300 RGP, but its stop-loss would sell 461` | The stop doesn't match the shares held; look in IBKR |
| `CHECK SOXL: the bot's journal says it holds 15, IBKR shows 0 ...` | Account and journal differ, e.g. you sold by hand |
| `CHECK 2026-12-28 in the IBKR app: ...` | The bot was off when that day ended and can't find out what happened. No buying until you've looked and sent `/resume` ([RECOVERY.md](RECOVERY.md#back-on-a-later-day)) |
| `Backup to Google Drive (2026-12-24) saved: ...` / `BACKUP FAILED ...` | The backup app, if switched on ([BACKUP.md](BACKUP.md)) |
| `The sale of 15 SOXL before the close never happened ...` | The bot stopped before sending it; the shares are sold at the next close-out |
| `Market closed today ...` | US market holiday |
| `Backtest started / finished ...` | Only when you run a backtest |
| `Day summary ...` | 16:10 New York time (morning in NZ) |
| `History: saved 1-min bars for ...` | 16:30 NY and 08:00 NY catch-up, when bars were saved ([HISTORY.md](HISTORY.md)) |
| `Virtual trades ...` | After the history capture: what the rules would have traded on every scanned stock, no limits |
| `Week ... to ...` | Fridays 16:40 NY: the week in one message |
| `Small caps with worse fills ...` | Right after it: all small-cap trades so far, if every stop had sold 2 or 5 cents lower ([WORSE-FILLS.md](WORSE-FILLS.md)) |
| `PAUSED: ...` | When you pause it, the weekly loss limit is hit, or an earlier day has to be checked first |
| `ERROR ...` / `WARNING ...` | When something needs your attention |

## Commands you can send

| Command | What it does |
|---|---|
| `/status` | Mode, connection, paused or active, trades today, week P&L, open positions |
| `/cash` | USD cash in the account, and whether it is enough to trade |
| `/pause` | Stops new trades. Open positions keep their stop and target at IBKR |
| `/resume` | Allows new trades again |
| `/compare` | Paper vs backtest for today so far (read-only; also sent automatically at 16:20 NY) |
| `/week` | The week so far: orders, fills, P&L, fill slippage, paper vs backtest, scanner activity (read-only; also sent automatically Fridays 16:40 NY) |

The bot only obeys the chat ID in `.env`; messages from anyone else are ignored and logged.
There is deliberately **no command that places a trade**.

## Troubleshooting

| Problem | Fix |
|---|---|
| No "started" message | `docker compose logs ibkr-trader | grep -i telegram`. Check the token file is not empty and `TELEGRAM_CHAT_ID` is set. |
| Log says `telegram sendMessage HTTP 401` | Token is wrong or was revoked. Replace `secrets/telegram_token.txt`, then `docker compose restart ibkr-trader`. |
| Log says `HTTP 400` | Chat ID is wrong, or you never pressed **Start** on the bot. |
| Bot ignores your commands | The chat ID in `.env` is not yours. Repeat Step 2. |
| Messages appear only in the log | No token file configured: the bot falls back to logging. |
