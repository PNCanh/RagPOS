#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [ ! -f .env.local-db ]; then
  (umask 077
   printf 'APP_ENV=local\nPOSTGRES_PORT=5433\nWEB_PORT=3000\nGATEWAY_PORT=8080\nAUTH_PORT=8081\nINVENTORY_PORT=8082\nORDER_PORT=8083\nRAG_PORT=8084\nREPORT_PORT=8085\nPRODUCT_PORT=8086\nCUSTOMER_PORT=8087\nPAYMENT_PORT=8088\nPAYMENT_MOCK_ENABLED=true\nLLM_API_KEY=\nLLM_BASE_URL=https://api.openai.com\nLLM_CHAT_MODEL=gpt-4o-mini\nLLM_EMBEDDING_MODEL=text-embedding-3-small\n' > .env.local-db
   for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD PRODUCT_DB_PASSWORD CUSTOMER_DB_PASSWORD INVENTORY_DB_PASSWORD SALES_DB_PASSWORD PAYMENT_DB_PASSWORD REPORT_DB_PASSWORD KNOWLEDGE_DB_PASSWORD JWT_SECRET INTERNAL_AUTH_SECRET BOOTSTRAP_ADMIN_PASSWORD; do
     value=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
     printf '%s=%s\n' "$key" "$value" >> .env.local-db
   done)
  echo 'Created private .env.local-db. Existing cloud .env was kept.'
fi
docker compose --env-file .env.local-db -f compose.local.yaml up --build -d --wait --wait-timeout 900
bash scripts/check-database.sh
printf 'Open http://localhost:%s. Admin login: admin@ragpos.local with BOOTSTRAP_ADMIN_PASSWORD from .env.local-db.\n' "$(sed -n 's/^WEB_PORT=//p' .env.local-db | tail -1)"
