#!/usr/bin/env bash
# Checks how entrypoint.sh parses DATABASE_URL, using stand-ins for psql and java.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
fake="$(mktemp -d)"
trap 'rm -rf "$fake"' EXIT
printf '#!/usr/bin/env bash\ncat >/dev/null\necho "psql $* sslmode=${PGSSLMODE:-} pw=$PGPASSWORD"\n' > "$fake/psql"
printf '#!/usr/bin/env bash\necho "DB_URL=$DB_URL owner=$DB_OWNER_USER pw=$DB_OWNER_PASSWORD"\n' > "$fake/java"
chmod +x "$fake/psql" "$fake/java"

failures=0
check() {
  local url="$1" expected="$2" out
  out="$(PATH="$fake:$PATH" DATABASE_URL="$url" APP_DB_PASSWORD=x bash "$here/entrypoint.sh" 2>&1 || true)"
  if [[ "$out" != *"$expected"* ]]; then
    echo "FAIL: $url"; echo "  expected: $expected"; echo "  got: $out"; failures=$((failures + 1))
  fi
}

check 'postgresql://neondb_owner:npg_A1@ep-x-1.eu-central-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require' \
      'DB_URL=jdbc:postgresql://ep-x-1.eu-central-1.aws.neon.tech:5432/neondb?sslmode=require owner=neondb_owner pw=npg_A1'
check "psql 'postgresql://o:p@ep-x-pooler.aws.neon.tech/neondb?sslmode=require'" \
      'DB_URL=jdbc:postgresql://ep-x.aws.neon.tech:5432/neondb?sslmode=require'
check '  postgres://render_owner:p%40ss%2Fw0rd@dpg-abc:5433/nexusprism  ' \
      'DB_URL=jdbc:postgresql://dpg-abc:5433/nexusprism owner=render_owner pw=p@ss/w0rd'
check 'mysql://u:p@h/db' 'DATABASE_URL must look like'

if (( failures > 0 )); then exit 1; fi
echo "entrypoint DATABASE_URL parsing: all checks passed"
