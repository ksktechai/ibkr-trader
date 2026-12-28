# Warned when the bot goes silent

A bot that sleeps, has no power or has no internet can't send a warning. So somebody outside has to notice the silence.

A small helper beside the IBKR bot says "I'm here" to [Healthchecks.io](https://healthchecks.io) (free) every 5 minutes.
If that stops during trading hours, Healthchecks.io warns you by e-mail and Telegram.

## What it does

<img src="diagrams/17-im-here.png" width="700" alt="I'm here: on your computer the im-here container asks the bot's health page every 5 minutes and, if it is well, sends an empty message to Healthchecks.io; after 15 to 20 minutes of silence in trading hours you get an alarm by Telegram and e-mail">

Every 5 minutes it asks the bot's health page one question: are you running, and connected to IBKR?

| The bot | The helper |
|---|---|
| Running and connected | Says "I'm here" |
| Running, not connected to IBKR | Stays silent |
| Doesn't answer | Stays silent |
| The computer sleeps, is off or has no internet | Can't say anything, so it is silent too |

The message is empty: no price, position, balance, name or key. Healthchecks.io sees only the time and your internet address.

The helper is a container of its own. It has no broker keys, can't see the bot's data and can't give an order.
If it breaks, the bot trades on as before; you only get a false alarm.

It doesn't watch the Tiger bots. They run on the same computer, so a computer that is off is noticed for them too.

## Set it up

1. Make a free account at Healthchecks.io, with one check. Under **Integrations**, switch on e-mail and Telegram for it.
2. In the check, open the schedule, choose **Cron** and fill in:

    | Field | Value |
    |---|---|
    | Cron expression | `*/5 8-16 * * 1-5` |
    | Time zone | `America/New_York` |
    | Grace time | 15 minutes |

    That is Monday to Friday, 6:30 pm to 3:30 am IST in winter, an hour earlier in summer. An alarm comes after 15 to 20 minutes of silence.

3. Copy the check's address (it starts with `https://hc-ping.com/`), then on the Mac:

    ```bash
    pbpaste > secrets/healthchecks_url.txt && chmod 600 secrets/healthchecks_url.txt
    ```

    The address is a secret: whoever has it can say "I'm here" in the bot's name, and you would miss an alarm. Don't put it in a
    chat or a screenshot. If it was seen, make a new check and use its address.

4. Start only the helper. The bots aren't touched:

    ```bash
    docker compose --profile im-here up -d --build im-here
    docker compose logs im-here
    ```

    `the bot is well, and Healthchecks.io knows` = it works. At a weekend it may say that the bot isn't connected to IBKR; that is normal,
    and no alarm comes.

## Practise it

Once, on a trading day between 6:45 pm and 3 am IST, so that you know the alarm reaches your phone:

```bash
docker compose stop im-here           # the bot runs on
# wait for the Telegram message and the e-mail: 15 to 20 minutes
docker compose --profile im-here up -d im-here
```

A second message says that it is back.

## When an alarm comes

1. Is the computer on and awake, with internet?
2. `scripts/check.sh status`: is everything "Up", and is the health "UP"?
3. `docker compose logs im-here`: its last line says what is wrong.
   After a new address: `docker compose restart im-here`.
4. If the bot holds shares: the stop and the target are at IBKR and work without the computer. The sale before the close doesn't.

## Good to know

- **The computer is off on purpose?** Press **Pause** on the check first. The next "I'm here" ends the pause by itself.
- **It knows only "running and connected".** A bot that is up but doing something wrong isn't noticed. The bot's own Telegram messages are for that.
- **Healthchecks.io can be down too.** Then no alarm comes. The bot's own messages still do.
- The log has a line only when something changes, and never the address.

Tests: `scripts/im-here-test.sh`, with a stand-in for the internet; nothing is sent.
