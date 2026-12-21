#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash: keep container paths such as /db/checks as they are.
cd "$(dirname "$0")/.."
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql
