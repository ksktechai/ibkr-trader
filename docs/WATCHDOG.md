# The gateway watchdog

IB Gateway is the program that holds the login to IBKR. If it hangs, the bot can't buy, and it can't sell before the
close either. The bot already reports a lost connection on Telegram. The watchdog also **restarts the gateway**.

## How it works

Every minute the `ib-gateway` container checks itself: it asks IB Gateway for its version, the first step of every
connection. That is not a login, and it never sees the account or an order.

After **5 failures in a row** it stops the container, and Docker starts it again, like after a restart of the computer.
The gateway logs in by itself and the bot reconnects.

Nothing is installed on the computer, and no container gets control over Docker.

## When it does nothing

Every restart is a new login at IBKR, so it is careful:

| Rule | Why |
|---|---|
| Only Monday to Friday, 07:00 to 17:00 New York (5:30 pm to 3:30 am IST in winter) | The hours the bot needs it. IBKR's nightly reset and the weekend are left alone |
| Not in the first 5 minutes after a start | A slow login isn't a hang |
| At most 3 restarts a day, 20 minutes apart | Too many logins could lock the account |
| Only if this gateway has answered the check before | If it never did, the login fails, and restarting wouldn't help |
| Only for the paper login | On a live login a restart can mean a 2FA prompt that nobody answers |

What it **can't see**: a gateway that answers but has lost its own connection to IBKR. The bot
notices that itself, tells you on Telegram and stops buying ([RECOVERY.md](RECOVERY.md#when-the-gateway-loses-ibkr)).

## Is it working?

```bash
scripts/check.sh status                              # ib-gateway should say (healthy)
docker compose logs ib-gateway | grep watchdog       # what it did; nothing = it never had to
```

`(health: starting)` is normal in the first minutes. `(unhealthy)` means it isn't answering now.

## Practise it

This freezes the gateway on purpose and checks that it comes back. No orders; the bot is disconnected for about 2 minutes. It
refuses while the US market is open.

```bash
scripts/test-watchdog.sh
```

## Switching it off

Remove the `healthcheck:` block of `ib-gateway` in `docker-compose.yml`, then `docker compose up -d ib-gateway`.

The rules are in `scripts/gateway/watchdog.sh`, their tests in `scripts/gateway/watchdog-test.sh`.
