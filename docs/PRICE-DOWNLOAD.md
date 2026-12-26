# Downloading the old prices

The small-cap history test ([the plan](SMALLCAP-HISTORY-TEST.md)) needs two years of 1-minute prices. This small program fetches them from Massive's free plan.
**It only downloads.** It has no broker code, runs apart from the bots, and can't see their data or their keys. It shows no profit and judges nothing.

## Once: the key

1. Sign in at [massive.com](https://massive.com) and open the page with your API keys. The free plan (Stocks Basic) is enough.
2. In the project folder, run this. It asks for the key without showing it and without leaving it in the terminal's history:

    ```bash
    bash -c 'umask 077; read -rs -p "Massive key: " k; printf "%s\n" "$k" > secrets/massive_api_key.txt; echo'
    ```

The folder `secrets/` is never in Git. Don't paste the key into a chat.

## Then

```bash
scripts/prices.sh count      # about 3 hours, then it shows the exact number of requests
scripts/prices.sh logs       # look at it; Ctrl+C leaves it running
scripts/prices.sh go         # your yes to that number: the minutes, some days
```

| Command | What it does |
|---|---|
| `count` | One table a day of all stocks, the share splits, a list of stocks per month. Then it counts and **waits for your go** |
| `go` | Downloads the minutes, the oldest month first. Before a first `count` it only counts |
| `status` | How many files there are, what failed in the last run |
| `stop` | Stops for now. Nothing is lost |
| `delete` | Shows what would go and deletes the prices after you type `delete` |

**After a restart of the computer** it doesn't start by itself. Run the same command again: it goes on where it was. If the computer sleeps, it waits.

**December 2026** can be asked for only when it is over: run `count` and `go` once more in January.

## Where the prices are

`~/google-ai/taihoro-prices`, a few GB. The script and the program both refuse a folder inside a Git repository. The backup app doesn't copy it. To keep it out of Time Machine too:

```bash
mkdir -p ~/google-ai/taihoro-prices && tmutil addexclusion ~/google-ai/taihoro-prices
```

The prices are for your own use and are never shown to an AI tool. When they must be deleted is in [the plan](SMALLCAP-HISTORY-TEST.md#keeping-and-deleting-the-prices).

## What it does to stay correct

- **Speed:** at least 13 seconds between two requests, one at a time. The free plan allows 5 a minute. The time is saved before each request, so a restart causes no burst.
  Java repeats a request by itself when a connection drops; that is switched off.
- **Prices as they were:** every request says `adjusted=false`, and an answer that doesn't confirm it is refused.
- **No silent holes:** a stock that traded 500,000 shares on a day must have minutes on that day. A trading day must have at least 1,000 stocks. Otherwise the answer isn't saved.
- **Whole files only:** a file is written under another name, read back and then renamed.
- **Failures:** tried 5 times, then listed, and the rest goes on. After 3 in a row it stops. No network isn't a failure: it waits.
- **Too much work:** above 40,000 requests it stops, as the plan says.
- **Old months:** the free plan loses its oldest day every day. A month that can't be completed any more is left out, and the log says so.
- **The key** goes only to `api.massive.com`, in the request's header. It is never in an address or in the log.

## Not proven yet

Written against Massive's documentation and tried with made-up answers only. The first real `count` will show whether its answers look as described.

Tests: `cd price-download && mvn test` and `scripts/prices-test.sh`.
