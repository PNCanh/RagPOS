#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql
