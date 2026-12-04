#!/usr/bin/env bash
# Puts a backup back, replacing everything in the database. Asks before it starts.
#
#   ./restore.sh backups/nexusprism-2027-01-31-0200.dump
set -euo pipefail
cd "$(dirname "$0")"
file="${1:?Give the backup file, such as backups/nexusprism-2027-01-31-0200.dump}"
[[ -f "$file" ]] || { echo "No such file: $file" >&2; exit 1; }
read -r -p "This replaces ALL current data with $file. Type RESTORE to go ahead: " answer
[[ "$answer" == "RESTORE" ]] || { echo "Nothing changed."; exit 1; }

docker compose up -d db
until docker compose exec -T db pg_isready -U postgres >/dev/null 2>&1; do sleep 2; done
docker compose stop app
# On a new server the app has not made its role yet; make it as the schema owner, as the app would.
docker compose exec -T db psql -U erp_owner -d postgres -v ON_ERROR_STOP=1 <<'SQL'
SELECT 'CREATE ROLE erp_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'erp_app')\gexec
SQL
docker compose exec -T db psql -U postgres -v ON_ERROR_STOP=1 <<'SQL'
DROP DATABASE IF EXISTS nexusprism WITH (FORCE);
CREATE DATABASE nexusprism OWNER erp_owner;
SQL
docker compose exec -T db pg_restore -U postgres -d nexusprism --exit-on-error < "$file"
docker compose up -d app
echo "Restored $file. The app is starting again."
