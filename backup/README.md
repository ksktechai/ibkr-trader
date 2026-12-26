# Taihoro Backup

A small app that copies one person's own trading-bot data from their computer to their own Google Drive, once per trading day. Whoever runs it sets it up
for themselves, with their own Google project and key ([setup](../docs/BACKUP.md)). It is not a service and has no other users.

- It asks Google for one permission, `drive.file`: it can only see and change files it made itself.
- It puts its copies in its own folder, `taihoro-backup-app`, one folder per trading day, and moves old ones to the Drive bin.

[Privacy policy](PRIVACY.md)
