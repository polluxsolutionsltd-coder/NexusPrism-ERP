#!/usr/bin/env bash
# First installation of NexusPrism ERP on this server.
#
#   ./install.sh [version]
#
# Makes .env with fresh secrets (once), loads or pulls the app image, starts everything, and waits
# until the app answers. Safe to run again: it never replaces secrets that are already set.
set -euo pipefail
cd "$(dirname "$0")"

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
fail() { printf '\n\033[31m%s\033[0m\n' "$*" >&2; exit 1; }

command -v docker >/dev/null || fail "Docker is not installed. See README.md, step 1."
docker compose version >/dev/null 2>&1 || fail "Docker Compose v2 is missing. See README.md, step 1."

secret() { head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
set_value() { # set_value KEY VALUE, in .env
  if grep -q "^$1=" .env; then sed -i.bak "s|^$1=.*|$1=$2|" .env && rm -f .env.bak; else echo "$1=$2" >> .env; fi
}
get_value() { grep -E "^$1=" .env | tail -1 | cut -d= -f2- || true; }

if [[ ! -f .env ]]; then
  cp .env.example .env
  chmod 600 .env
  say "Made .env with new secrets."
fi
for k in POSTGRES_PASSWORD DB_OWNER_PASSWORD APP_DB_PASSWORD JWT_SECRET PLATFORM_ADMIN_KEY; do
  [[ -n "$(get_value "$k")" ]] || set_value "$k" "$(secret)"
done
if [[ -n "${1:-}" ]]; then set_value NEXUSPRISM_VERSION "$1"; fi
version="$(get_value NEXUSPRISM_VERSION)"
[[ -n "$version" ]] || fail "Give the version from Pollux: ./install.sh 1.0.0"
image="$(get_value NEXUSPRISM_IMAGE)"
image="${image:-ghcr.io/polluxsolutionsltd-coder/nexusprism-erp-onprem}"

# The image: from a file Pollux sent (no internet needed), or from Pollux's registry.
if ! docker image inspect "$image:$version" >/dev/null 2>&1; then
  archive="$(ls nexusprism-erp-onprem-"$version".tar.gz 2>/dev/null || true)"
  if [[ -n "$archive" ]]; then
    say "Loading $archive"
    docker load -i "$archive"
  else
    say "Downloading $image:$version"
    docker pull "$image:$version" || fail "Could not download the image. Sign in to Pollux's registry first:
  docker login ghcr.io -u <user name from Pollux>
and paste the access token from Pollux as the password. Or put nexusprism-erp-onprem-$version.tar.gz
from Pollux in this folder and run ./install.sh again."
  fi
fi

say "Starting NexusPrism ERP $version"
profiles=()
[[ -n "$(get_value DOMAIN)" ]] && profiles=(--profile https)
docker compose "${profiles[@]}" up -d

port="$(get_value HTTP_PORT)"; port="${port:-8080}"
printf 'Waiting for the app to start'
for _ in $(seq 1 90); do
  if curl -fsS "http://localhost:$port/actuator/health" 2>/dev/null | grep -q '"UP"'; then
    printf '\n'
    say "NexusPrism ERP is running."
    domain="$(get_value DOMAIN)"
    url="${domain:+https://$domain}"; url="${url:-http://$(hostname -I 2>/dev/null | awk '{print $1}'):$port}"
    cat <<MSG

Next steps:
  1. Open $url/#/platform
     and enter the operator key: $(get_value PLATFORM_ADMIN_KEY)
     (it is also in .env as PLATFORM_ADMIN_KEY; keep it private)
  2. Licence tab: paste the licence key from Pollux and install it.
  3. Workspaces tab: New workspace, for your organisation and its first administrator.
  4. Sign in at $url with the workspace address and that administrator.
  5. Set up nightly backups: see README.md, "Backups".
MSG
    exit 0
  fi
  printf '.'
  sleep 4
done
printf '\n'
docker compose logs --tail 60 app
fail "The app did not start within 6 minutes. The log is above; send it to Pollux support."
