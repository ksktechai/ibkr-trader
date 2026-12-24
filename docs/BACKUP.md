# Backup

Everything the bots collect is kept in three Docker volumes. Rebuilding and restarting don't touch them; a broken disk, a Docker reset or
`docker compose down -v` does. The scanner lists, saved option prices and trade records can't be downloaded again.

```bash
scripts/backup.sh          # make a backup now: three files, each checked
scripts/backup.sh list     # what there is
scripts/backup.sh install  # Mac: do it by itself after every trading day ("uninstall" stops it)
```

**Choose the folder once**, in `.env`. Use one that Google Drive or iCloud syncs, or a USB drive: a copy on the same disk doesn't survive that disk.

```
BACKUP_DIR=/Users/you/google-drive/taihoro-backups
```

- It only reads from the containers, so it can run while they work. Best after the US close and the nightly price download.
- It keeps the newest 14 of each and deletes older ones only after a new one passed its check.
- The files hold your trade records and broker price data. **Keep the folder private**: broker data may not be shared.
- They hold no passwords or keys. `secrets/` and `.env` are not in the backup: keep those in a password manager.

## By itself, every trading day

`install` adds a macOS job that looks once an hour whether the last trading day has a backup. A day is ready from 18:00 New York, when the evening
downloads are done. If the Mac slept or the drive was missing, it catches up. Telegram gets one line a day, `Backup for 2026-12-24 saved: ...` or
`BACKUP FAILED ...`; **no line at all means the job isn't running**. Its log is `~/Library/Logs/taihoro-backup.log`.

macOS may ask once whether `bash` may use the Google Drive folder: allow it. If the log says `Operation not permitted`, allow `/bin/bash` under System
Settings > Privacy & Security > Full Disk Access.

## Getting it back

With the bot **stopped**, so nothing writes at the same time. The files are unpacked by the bot's own image, so they get the right owner:

```bash
docker compose stop trader
docker compose run --rm --no-deps -T --entrypoint tar trader -xzf - -C /app < BACKUP_FOLDER/trader-2026-12-25-0900.tar.gz
docker compose start trader
```

The same for `tiger-collector` and `tiger-trader`, with `--profile tiger` or `--profile tiger-trader` after `docker compose`. Files saved after the
backup stay; files with the same name are replaced. After restoring the IBKR bot it reads its last 7 days of trades from IBKR
([RECOVERY.md](RECOVERY.md)). The Tiger trader stops with a HALT if its records and the account disagree.

**The restore hasn't been tried on a real installation yet.** To check what a backup holds: `gzip -dc FILE | tar -tf - | head`.

## Why not a database?

A database on the same Mac is lost with the same disk, so it needs a backup too. Files are easy to copy, read and check. A database becomes worth it
when the backtests need fast searches over many months; it can then be filled from these files.
