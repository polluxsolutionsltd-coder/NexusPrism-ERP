#!/usr/bin/env bash
# Checks how entrypoint.sh parses DATABASE_URL, using stand-ins for psql and java.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
fake="$(mktemp -d)"
trap 'rm -rf "$fake"' EXIT
printf '#!/usr/bin/env bash\ncat >/dev/null\necho "psql $* sslmode=${PGSSLMODE:-} pw=$PGPASSWORD"\n' > "$fake/psql"
printf '#!/usr/bin/env bash\necho "DB_URL=${DB_URL:-} owner=${DB_OWNER_USER:-} pw=${DB_OWNER_PASSWORD:-} args=$*"\n' > "$fake/java"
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
check 'jdbc:postgresql://ep-x-1.aws.neon.tech/neondb?user=neondb_owner&password=npg_A1&sslmode=require' \
      'DB_URL=jdbc:postgresql://ep-x-1.aws.neon.tech:5432/neondb?sslmode=require owner=neondb_owner pw=npg_A1'
check 'DATABASE_URL=postgresql://o:p@h.neon.tech/db' 'DB_URL=jdbc:postgresql://h.neon.tech:5432/db owner=o pw=p'
check 'mysql://u:secret@h/db' 'DATABASE_URL must look like'
check 'mysql://u:secret@h/db' "Received (password masked, 21 characters): 'mysql://u:****@h/db'"
check 'jdbc:postgresql://h/db?user=u&password=secret' 'pw=secret'
check 'jdbc:postgresql://h/db?ssl=true' "Received (password masked"
check 'neondb' "Received (password masked, 6 characters): 'neondb'"

# The on-premise edition always runs in on-premise mode; the hosted image never does.
echo ON_PREMISE > "$fake/EDITION"
out="$(PATH="$fake:$PATH" EDITION_FILE="$fake/EDITION" NEXUSPRISM_DEPLOYMENT_MODE=SAAS bash "$here/entrypoint.sh" 2>&1 || true)"
if [[ "$out" != *"-Dnexusprism.deployment.mode=ON_PREMISE -jar"* ]]; then
  echo "FAIL: on-premise edition"; echo "  got: $out"; failures=$((failures + 1))
fi
echo SAAS > "$fake/EDITION"
out="$(PATH="$fake:$PATH" EDITION_FILE="$fake/EDITION" bash "$here/entrypoint.sh" 2>&1 || true)"
if [[ "$out" == *"deployment.mode"* ]]; then
  echo "FAIL: hosted edition"; echo "  got: $out"; failures=$((failures + 1))
fi

if (( failures > 0 )); then exit 1; fi
echo "entrypoint DATABASE_URL parsing and edition: all checks passed"
