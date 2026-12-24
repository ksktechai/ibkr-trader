# Backup

Everything the bots collect is kept in three Docker volumes. Rebuilding and restarting don't touch them; a broken disk, a Docker reset or
`docker compose down -v` does. The scanner lists, saved option prices and trade records can't be downloaded again.

## The backup app

A separate small Quarkus app (`backup/`) in its own container. Every hour it looks whether the last finished trading day has a backup (a day is ready
from 18:00 New York). If not, for each bot: pack the data into one `.tar.gz`, read it back, upload it to Google Drive, and compare Google's checksum with its
own. Telegram gets one line a day: `Backup to Google Drive (2026-12-24) saved: ...` or `BACKUP FAILED ...`. **No line on a trading day means it isn't running.**

- **It can't touch the bots.** It sees their data read-only and has no broker keys or broker code. The bots don't have the Google key.
- **It can't see your other files in Drive.** Its permission is `drive.file`: only files it made itself. It keeps them in its own folder, `taihoro-backup-app`.
- **It never deletes for good.** After a good new copy it moves its own copies beyond the newest 14 per bot (`BACKUP_KEEP` in `.env`) to the Drive bin,
  where Google keeps them for 30 days.
- If one bot's copy fails, only that one is tried again each hour. Copies hold trade records and broker price data: **don't share the folder**.
- They hold no passwords or keys. `secrets/` and `.env` are not in the backup: keep those in a password manager.

## Getting the Google key (once)

Signed in to Google with the account whose Drive should hold the backups, with 2-Step Verification on. It costs nothing at this size, and no billing card is
needed.

1. `console.cloud.google.com` > project picker > **New project**, e.g. `taihoro-backup`.
2. Search for **Google Drive API** > **Enable**.
3. Menu > **Google Auth Platform** > **Get started**. App name, your email twice. Audience: **Personal** if offered (only your own account, and no
   7-day limit). With **External**, press **Publish app** under Audience afterwards: while it says "Testing", the sign-in ends after 7 days.
   If **Publish app** is grey, the **Branding** page needs a home page, a privacy policy and their domain. Link to `backup/README.md` and
   `backup/PRIVACY.md` of a public copy of this repository on github.com, and add `github.com` as authorized domain.
4. **Clients** > **Create client** > **Desktop app** > **Create** > **Download JSON**.
5. Save it as `secrets/google_oauth_client.json` (gitignored) and `chmod 600` it. Never paste it anywhere.

## Switching it on

```bash
docker compose --profile backup build backup
docker compose --profile backup run --rm -p 127.0.0.1:8765:8765 backup connect   # shows a Google link: open it, allow
docker compose --profile backup run --rm backup now                              # first backup, by hand
docker compose --profile backup up -d --no-deps backup                           # from now on by itself
```

Open the link in a browser **on the same computer**: Google sends the answer back to it. To take the permission away: your Google Account > Security >
your connections to third-party apps > Taihoro Backup > remove. `docker compose --profile backup stop backup` pauses the backups.

| Message | What to do |
|---|---|
| `run the connect step again` | Google ended the sign-in (removed, or an app still in "Testing"). Repeat `connect` |
| `HTTP 403 storageQuotaExceeded` | The Drive is full (free accounts: 15 GB with Gmail and Photos). Free some space |
| `HTTP 403 accessNotConfigured` | Step 2: the Google Drive API isn't enabled in that project |
| `the Google key file is missing` | Step 5. If `secrets/google_oauth_client.json` is a folder, Docker made it: delete it and save the file |

## By hand, without Google

`scripts/backup.sh` writes the same files to a folder (`BACKUP_DIR` in `.env`, e.g. a USB drive; default `~/taihoro-backups`), keeps the newest 14 there, and
`scripts/backup.sh list` shows them.

## Getting it back

Download the copy from Google Drive first. With the bot **stopped**, so nothing writes at the same time. The files are unpacked by the bot's own image, so they get the right owner:

```bash
docker compose stop trader
docker compose run --rm --no-deps -T --entrypoint tar trader -xzf - -C /app < ~/Downloads/trader-2026-12-24-1801.tar.gz
docker compose start trader
```

The same for `tiger-collector` and `tiger-trader`, with `--profile tiger` or `--profile tiger-trader` after `docker compose`. Files saved after the
backup stay; files with the same name are replaced. After restoring the IBKR bot it reads its last 7 days of trades from IBKR
([RECOVERY.md](RECOVERY.md)). The Tiger trader stops with a HALT if its records and the account disagree.

**The restore hasn't been tried on a real installation yet.** To check what a backup holds: `gzip -dc FILE | tar -tf - | head`.

## Why not a database?

A database on the same Mac is lost with the same disk, so it needs a backup too. Files are easy to copy, read and check. A database becomes worth it
when the backtests need fast searches over many months; it can then be filled from these files.
