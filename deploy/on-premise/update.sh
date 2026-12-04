#!/usr/bin/env bash
# Moves to a new version: takes a backup, gets the new image, restarts. The database is
# updated automatically when the new version starts.
#
#   ./update.sh 1.1.0
set -euo pipefail
cd "$(dirname "$0")"
version="${1:?Give the new version from Pollux, such as ./update.sh 1.1.0}"
image="$(grep -E '^NEXUSPRISM_IMAGE=' .env | cut -d= -f2-)"
image="${image:-ghcr.io/polluxsolutionsltd-coder/nexusprism-erp-onprem}"
old="$(grep -E '^NEXUSPRISM_VERSION=' .env | cut -d= -f2-)"

echo "Backing up before the update"
./backup.sh

if ! docker image inspect "$image:$version" >/dev/null 2>&1; then
  if [[ -f "nexusprism-erp-onprem-$version.tar.gz" ]]; then
    docker load -i "nexusprism-erp-onprem-$version.tar.gz"
  else
    docker pull "$image:$version"
  fi
fi
sed -i.bak "s|^NEXUSPRISM_VERSION=.*|NEXUSPRISM_VERSION=$version|" .env && rm -f .env.bak
docker compose up -d app

port="$(grep -E '^HTTP_PORT=' .env | cut -d= -f2)"; port="${port:-8080}"
for _ in $(seq 1 90); do
  if curl -fsS "http://localhost:$port/actuator/health" 2>/dev/null | grep -q '"UP"'; then
    echo "Updated from $old to $version."
    exit 0
  fi
  sleep 4
done
docker compose logs --tail 60 app
echo "Version $version did not start. To go back to $old: set NEXUSPRISM_VERSION=$old in .env," >&2
echo "then run ./restore.sh with the backup taken above (the database may already be updated)." >&2
exit 1
