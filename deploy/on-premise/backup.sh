#!/usr/bin/env bash
# Saves the whole database to ./backups/nexusprism-<date>.dump and keeps the newest BACKUP_KEEP.
# Run nightly from cron (see README.md). Copy ./backups somewhere off this server too.
set -euo pipefail
cd "$(dirname "$0")"
keep="$(grep -E '^BACKUP_KEEP=' .env 2>/dev/null | cut -d= -f2)"; keep="${keep:-14}"
mkdir -p backups
file="backups/nexusprism-$(date +%Y-%m-%d-%H%M%S).dump"
docker compose exec -T db pg_dump -U postgres -Fc nexusprism > "$file.part"
mv "$file.part" "$file"
echo "Backup saved: $file ($(du -h "$file" | cut -f1))"
ls -1t backups/nexusprism-*.dump | tail -n +"$((keep + 1))" | xargs -r rm -f
