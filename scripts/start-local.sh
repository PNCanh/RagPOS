#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [ ! -f .env.local-db ]; then
  (umask 077
   printf 'APP_ENV=test\nPOSTGRES_PORT=5433\nWEB_PORT=3000\nGATEWAY_PORT=8080\nAUTH_PORT=8081\nINVENTORY_PORT=8082\nORDER_PORT=8083\nRAG_PORT=8084\nREPORT_PORT=8085\nNEO4J_HTTP_PORT=7474\nNEO4J_BOLT_PORT=7687\n' > .env.local-db
   for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD PRODUCT_DB_PASSWORD CUSTOMER_DB_PASSWORD INVENTORY_DB_PASSWORD SALES_DB_PASSWORD PAYMENT_DB_PASSWORD REPORT_DB_PASSWORD KNOWLEDGE_DB_PASSWORD NEO4J_PASSWORD JWT_SECRET; do
     value=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
     printf '%s=%s\n' "$key" "$value" >> .env.local-db
   done)
  echo 'Created private .env.local-db. Existing cloud .env was kept.'
fi
docker compose --env-file .env.local-db -f compose.local.yaml up --build -d --wait --wait-timeout 600
bash scripts/check-database.sh
printf 'Open http://localhost:%s (default 3000); APP_ENV=test shows service readiness.\n' "$(sed -n 's/^WEB_PORT=//p' .env.local-db | tail -1)"
