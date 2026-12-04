#!/usr/bin/env bash
# Container entrypoint for hosted deployments (e.g. Render).
#
# Expects DATABASE_URL in the form postgresql://owner:password@host[:port]/database, where
# "owner" owns the database. It uses that owner to create the restricted erp_app role,
# runs migrations as the owner, and runs the app itself as erp_app so row-level
# security always applies.
set -euo pipefail

if [[ -n "${DATABASE_URL:-}" ]]; then
  # Accept the URL as copied from a provider's dashboard: postgres:// or postgresql://,
  # optional port, optional ?query, and tolerate surrounding spaces, quotes or a
  # leading "psql" (Neon's "Connect" dialog offers the string in that form).
  url_pattern="postgres(ql)?://([^:/@[:space:]'\"]+):([^@[:space:]'\"]+)@([^:/?[:space:]'\"]+)(:([0-9]+))?/([^?[:space:]'\"]+)(\\?([^[:space:]'\"]*))?"
  # Also accept the JDBC form (Neon's "Java" option):
  # jdbc:postgresql://host[:port]/database?user=...&password=...&sslmode=require
  jdbc_pattern="jdbc:postgresql://([^:/?[:space:]'\"]+)(:([0-9]+))?/([^?[:space:]'\"]+)\\?([^[:space:]'\"]*)"
  urldecode() { local s="${1//+/ }"; printf '%b' "${s//%/\\x}"; }
  query_param() { # query_param <name> <query>
    local name="$1" q="&$2&"
    [[ "$q" =~ \&${name}=([^\&]*)\& ]] && printf '%s' "${BASH_REMATCH[1]}"
  }

  if [[ "$DATABASE_URL" =~ $url_pattern ]]; then
    owner_user="$(urldecode "${BASH_REMATCH[2]}")"
    owner_password="$(urldecode "${BASH_REMATCH[3]}")"
    host="${BASH_REMATCH[4]}"
    port="${BASH_REMATCH[6]:-5432}"
    database="${BASH_REMATCH[7]}"
    query="${BASH_REMATCH[9]:-}"
  elif [[ "$DATABASE_URL" =~ $jdbc_pattern ]]; then
    host="${BASH_REMATCH[1]}"
    port="${BASH_REMATCH[3]:-5432}"
    database="${BASH_REMATCH[4]}"
    query="${BASH_REMATCH[5]}"
    owner_user="$(urldecode "$(query_param user "$query")")"
    owner_password="$(urldecode "$(query_param password "$query")")"
  fi

  if [[ -z "${host:-}" || -z "${owner_user:-}" || -z "${owner_password:-}" ]]; then
    # Show what was received, with anything that could be a password masked.
    masked="$(printf '%s' "$DATABASE_URL" | sed -E 's#(://[^:/@]+:)[^@]*@#\1****@#; s#(password=)[^&]*#\1****#g' | cut -c1-120)"
    echo "DATABASE_URL must look like postgresql://user:password@host[:port]/database[?sslmode=require]" >&2
    echo "Received (password masked, ${#DATABASE_URL} characters): '${masked}'" >&2
    exit 1
  fi

  # Keep the provider's TLS requirement for both psql and JDBC.
  sslmode=""
  if [[ "$query" =~ (^|&)sslmode=([a-z-]+) ]]; then
    sslmode="${BASH_REMATCH[2]}"
    export PGSSLMODE="$sslmode"
  fi

  # The app keeps the tenant in a per-connection setting, which a transaction-mode
  # pooler (such as Neon's "-pooler" endpoint) would share between clients. Use the
  # provider's direct endpoint instead.
  if [[ "$host" == *-pooler.* ]]; then
    host="${host/-pooler./.}"
    echo "DATABASE_URL points at a connection pooler; using the direct endpoint $host instead"
  fi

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

  export DB_URL="jdbc:postgresql://${host}:${port}/${database}${sslmode:+?sslmode=${sslmode}}"
  export DB_OWNER_USER="$owner_user"
  export DB_OWNER_PASSWORD="$owner_password"
  export DB_APP_USER="erp_app"
  export DB_APP_PASSWORD="$APP_DB_PASSWORD"
fi

# Tuned for small instances (Render free: 512 MB, a fraction of one CPU). C1-only JIT
# roughly halves start-up time on a slow CPU; heap and metaspace are capped so the
# whole process stays well under 512 MB. Override with JAVA_OPTS if needed.
: "${DB_POOL_SIZE:=5}"
export DB_POOL_SIZE
# The on-premise image is built with EDITION=ON_PREMISE. Passed as a system property, it
# outranks any environment setting, so the installation always runs under its licence.
edition_opts=""
if [[ -f "${EDITION_FILE:-/app/EDITION}" ]] && [[ "$(cat "${EDITION_FILE:-/app/EDITION}")" == "ON_PREMISE" ]]; then
  edition_opts="-Dnexusprism.deployment.mode=ON_PREMISE"
fi

echo "Starting NexusPrism core${edition_opts:+ (on-premise edition)}"
# shellcheck disable=SC2086
exec java ${JAVA_OPTS:--Xmx220m -XX:MaxMetaspaceSize=150m -XX:ReservedCodeCacheSize=48m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss256k} \
  ${edition_opts} -jar "${APP_JAR:-/app/app.jar}"
