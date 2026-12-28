# Backup to Google Drive

The bots collect data that can't be downloaded again: scanner lists, option prices, trade records. It lives in Docker on one computer. Rebuilding and restarting
don't touch it; a broken disk, a Docker reset or `docker compose down -v` deletes it.

The **backup app** copies it to your own Google Drive after every trading day. It is optional and separate from the bots.

![How it works: the backup container reads the bots' data read-only, packs it, uploads it to Google Drive, compares checksums, and sends one Telegram line a day](diagrams/15-backup.png)

**Is it safe?**

| Worry | Answer |
|---|---|
| Can it change the bots or trade? | No. It sees their data read-only and has no broker keys. The bots don't have the Google key |
| Can it see my other Drive files? | No. Its permission (`drive.file`) covers only files it made itself |
| Can it delete backups? | It keeps the newest 14 per bot and moves older ones, and a day's folder that has become empty, to the Drive bin, where they stay 30 days |
| Are passwords in the backup? | No. `secrets/` and `.env` are left out: keep those in a password manager |
| Are the logs in it? | Through the daily reports: `scripts/report.sh` saves each day's logs of every bot to `reports/DATE.txt`, and those files are copied. A report made in the morning goes with the next backup. Without a report, Docker deletes the logs when a bot is rebuilt |
| What does it cost? | Nothing. No billing card is needed. About 20 MB a day, and only the newest 14 days are kept: about 280 MB in all, growing slowly. A free Google account has 15 GB |

## Setup

![Eight steps: four on Google's website, four on your computer](diagrams/16-backup-setup.png)

**Before you start:** decide which Google account holds the backups and use only that one in every step (check the picture at the top right). Turn on
2-Step Verification for it, with backup codes saved outside Google.

### On Google's website

**1. Project and Drive API**

1. Open [console.cloud.google.com](https://console.cloud.google.com), click the project picker at the top, then **New project**. Name: `taihoro-backup`.
2. Search for **Google Drive API**, open it, click **Enable**.

*Check:* the page says `Status: Enabled`. Leave "quota adjuster" off, and don't add a card.

> Google Cloud also offers paid services and "free trials", such as databases (Cloud SQL). This setup needs none of them. If a page asks you to **enable
> billing**, you are in the wrong place: go back.

**2. Sign-in screen**

1. Left menu > **OAuth consent screen** > **Get started**. App name `Taihoro Backup`, your email in both email boxes.
2. Audience: **Personal** if it is offered, then skip step 3. Otherwise **External**.
3. For External, open **Branding** and fill in the links Google insists on. You can use the pages of the public copy of this project:

| Field | Value |
|---|---|
| Application home page | `https://github.com/ksktechai/ibkr-trader/blob/main/backup/README.md` |
| Privacy policy link | `https://github.com/ksktechai/ibkr-trader/blob/main/backup/PRIVACY.md` |
| Authorized domains | `github.com` |

No logo: a logo makes Google ask for a review.

**3. Publish (External only)**

**Audience** > **Publish app** > **Confirm**. Without this, the sign-in ends after 7 days and the backups stop. "Available to any user" sounds worse than it is:
others could at most connect *their own* Drive, and only if they had your key file.

*Check:* it says **In production**.

**4. Key**

**Clients** > **Create client** > **Desktop app** > name `taihoro-backup` > **Create** > **Download JSON**. The secret is shown only once.

> Never put this window in a screenshot or a chat. If it happens, delete the client and make a new one: it takes a minute.

### On your computer

**5. Key file** (exactly one `client_secret_...` file should be in Downloads)

```bash
mv ~/Downloads/client_secret_*.json secrets/google_oauth_client.json
chmod 600 secrets/google_oauth_client.json
```

**6. Build and connect**

```bash
docker compose --profile backup build backup
docker compose --profile backup run --rm -p 127.0.0.1:8765:8765 backup connect
```

It prints a Google link and waits 5 minutes. Open it in a browser **on the same computer**, choose the right account and click **Allow**.

*Check:* Google asks only for the specific files used with this app, and the terminal says `Connected to Google Drive`.

**7. First backup**

```bash
docker compose --profile backup run --rm backup now
```

*Check:* `Backup to Google Drive (now) saved: ...`, and on drive.google.com a folder `taihoro-backup-app`, in it a folder for the day, and in that one file per bot you use.

**8. Leave it running**

```bash
docker compose --profile backup up -d --no-deps backup
```

It starts again by itself whenever Docker does. It may first catch up on the last trading day.

## Day to day

Telegram gets one line per trading day, soon after 18:00 New York (4:30 am IST in winter): `Backup to Google Drive (2026-12-24) saved: ...`. After a failure it tries again every hour
and says so once. **No line after a trading day means it isn't running:** `docker compose --profile backup logs --tail 20 backup`.

In Google Drive there is **one folder per trading day**:

```text
taihoro-backup-app
├── 2026-12-24
│   ├── trader-2026-12-24-1801.tar.gz
│   ├── tiger-collector-2026-12-24-1801.tar.gz
│   ├── tiger-trader-2026-12-24-1801.tar.gz
│   └── reports-2026-12-24-1801.tar.gz
└── 2026-12-28
    └── ...
```

Copies from before 26 December 2026 lay loose in the main folder; the next backup moves them into the folder of their day. **Don't put files of your own into
a day's folder:** the app can't see them, and they would go to the bin with the folder when that day is 14 backups old.

| Message | What to do |
|---|---|
| `run the connect step again` | Google ended the sign-in. Repeat step 6; if it keeps happening, step 3 was missed |
| `the Google key file is missing` | Step 5. If `secrets/google_oauth_client.json` is a folder, Docker made it: delete it and save the file there |
| `isn't a "Desktop app" client` | Step 4 with type **Desktop app** |
| `HTTP 403 accessNotConfigured` | Step 1: the Drive API isn't enabled in that project |
| `HTTP 403 storageQuotaExceeded` | The Drive is full (a free account has 15 GB, shared with Gmail and Photos) |
| **Publish app** is grey | **Branding** isn't complete: step 2 |

- **Keep the folder private:** it holds your trade records and broker price data, which may not be shared.
- **Pause:** `docker compose --profile backup stop backup`. **Keep more or fewer:** `BACKUP_KEEP=30` in `.env`, then repeat step 8.
- **Computer lost, or the key leaked?** From any device: Google Account > Security > your connections to third-party apps > **Taihoro Backup** > remove all
  access. Then delete the client in the Google console. The files in Drive stay.

## By hand, without Google

`scripts/backup.sh` writes the same files to a folder (`BACKUP_DIR` in `.env`, e.g. a USB drive; default `~/taihoro-backups`) and keeps the newest 14.
`scripts/backup.sh list` shows them. A folder merely *named* like a cloud drive isn't synced: look for the files on the cloud's website.

## Getting it back

Open the day's folder in Google Drive and download the bot's file first. With the bot **stopped**, so nothing writes at the same time. The files are unpacked by the bot's own image, so they get the right owner:

```bash
docker compose stop ibkr-trader
docker compose run --rm --no-deps -T --entrypoint tar ibkr-trader -xzf - -C /app < ~/Downloads/trader-2026-12-24-1801.tar.gz
docker compose start ibkr-trader
```

The same for `tiger-collector` and `tiger-trader`, with `--profile tiger` or `--profile tiger-trader` after `docker compose`. Files saved after the
backup stay; files with the same name are replaced. After restoring the IBKR bot it reads today's trades from IBKR, and asks you to check any earlier day it can't account for
([RECOVERY.md](RECOVERY.md)). The Tiger trader stops with a HALT if its records and the account disagree.

### Practise it, without touching the real data

Worth doing now and then; the bots can keep running. Download a `trader-DATE` file from its day's folder in Google Drive, then:

```bash
mkdir -p ~/restore-test
tar -xf ~/Downloads/trader-2026-12-24-*.tar* -C ~/restore-test
find ~/restore-test -type f | wc -l                    # the number of files in that day's backup message
tail -3 ~/restore-test/data/journal.jsonl              # the last trades, readable
```

Done on 25 Dec 2026 with the copy of 24 Dec: every file was there and the day's trade was complete. Delete `~/restore-test`
afterwards. **Not tried yet:** putting a copy back into a running installation with the commands above.

## Why not a database?

A database on the same Mac is lost with the same disk, so it needs a backup too. Files are easy to copy, read and check. A database becomes worth it
when the backtests need fast searches over many months; it can then be filled from these files.
