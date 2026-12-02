#!/usr/bin/env bash
# Container entrypoint for hosted deployments (e.g. Render).
#
# Expects DATABASE_URL in the form postgres://owner:password@host:port/database, where
# "owner" owns the database. It uses that owner to create the restricted erp_app role,
# runs migrations as the owner, and runs the app itself as erp_app so row-level
# security always applies.
set -euo pipefail

if [[ -n "${DATABASE_URL:-}" ]]; then
  if [[ ! "$DATABASE_URL" =~ ^postgres(ql)?://([^:]+):([^@]+)@([^:/]+)(:([0-9]+))?/([^?]+) ]]; then
    echo "DATABASE_URL is not in the form postgres://user:password@host:port/database" >&2
    exit 1
  fi
  owner_user="${BASH_REMATCH[2]}"
  owner_password="${BASH_REMATCH[3]}"
  host="${BASH_REMATCH[4]}"
  port="${BASH_REMATCH[6]:-5432}"
  database="${BASH_REMATCH[7]}"

  : "${APP_DB_PASSWORD:?APP_DB_PASSWORD must be set}"

  echo "Ensuring database role erp_app exists"
  PGPASSWORD="$owner_password" psql -h "$host" -p "$port" -U "$owner_user" -d "$database" \
    -v ON_ERROR_STOP=1 -v pw="$APP_DB_PASSWORD" -v db="$database" <<'SQL'
SELECT 'CREATE ROLE erp_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'erp_app')\gexec
ALTER ROLE erp_app PASSWORD :'pw';
GRANT CONNECT ON DATABASE :"db" TO erp_app;
GRANT USAGE ON SCHEMA public TO erp_app;
SQL

  export DB_URL="jdbc:postgresql://${host}:${port}/${database}"
  export DB_OWNER_USER="$owner_user"
  export DB_OWNER_PASSWORD="$owner_password"
  export DB_APP_USER="erp_app"
  export DB_APP_PASSWORD="$APP_DB_PASSWORD"
fi

exec java -XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k -jar "${APP_JAR:-/app/app.jar}"
