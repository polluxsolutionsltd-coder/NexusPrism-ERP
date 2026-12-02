#!/usr/bin/env bash
# Provisions a local "pollux-group" tenant with Pollux and Millenium as legal entities.
# Requires the core service running on :8080 with its default dev settings.
set -euo pipefail

CORE=${CORE_URL:-http://localhost:8080}
KEY=${PLATFORM_ADMIN_KEY:-dev-only-platform-admin-key}
EMAIL=${ADMIN_EMAIL:-admin@pollux.test}
PASSWORD=${ADMIN_PASSWORD:-change-me-dev-password}

curl -fsS -X POST "$CORE/api/v1/platform/tenants" \
  -H "X-Platform-Admin-Key: $KEY" -H 'Content-Type: application/json' \
  -d "{\"slug\":\"pollux-group\",\"name\":\"Pollux Group\",\"baseCurrency\":\"KES\",\"countryCode\":\"KE\",\"fiscalYearStartMonth\":1,
       \"legalEntity\":{\"code\":\"POLLUX\",\"name\":\"Pollux Solutions Ltd\"},
       \"admin\":{\"email\":\"$EMAIL\",\"fullName\":\"Group Admin\",\"password\":\"$PASSWORD\"}}"
echo

TOKEN=$(curl -fsS -X POST "$CORE/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"tenant\":\"pollux-group\",\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" \
  | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')

curl -fsS -X POST "$CORE/api/v1/legal-entities" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"code":"MILLENIUM","name":"Millenium Instrumentation","baseCurrency":"KES","countryCode":"KE"}'
echo
echo "Seeded. Sign in at http://localhost:5173 with organisation 'pollux-group', $EMAIL / $PASSWORD"
