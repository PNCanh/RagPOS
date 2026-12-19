#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [ ! -f .env.local-db ]; then
  printf 'APP_ENV=local\nPOSTGRES_PORT=5433\nWEB_PORT=3000\nGATEWAY_PORT=8080\nAUTH_PORT=8081\nINVENTORY_PORT=8082\nORDER_PORT=8083\nRAG_PORT=8084\nREPORT_PORT=8085\nNEO4J_HTTP_PORT=7474\nNEO4J_BOLT_PORT=7687\n' > .env.local-db
  echo 'Created private .env.local-db. Existing cloud .env was kept.'
fi
# Add every secret compose.local.yaml needs that the file does not have yet; existing values are never changed.
for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD PRODUCT_DB_PASSWORD CUSTOMER_DB_PASSWORD INVENTORY_DB_PASSWORD SALES_DB_PASSWORD PAYMENT_DB_PASSWORD REPORT_DB_PASSWORD KNOWLEDGE_DB_PASSWORD NEO4J_PASSWORD JWT_SECRET INTERNAL_AUTH_SECRET PAYMENT_INTERNAL_TOKEN PAYMENT_WEBHOOK_SECRET INVENTORY_INTERNAL_SERVICE_CREDENTIAL PRODUCT_INTERNAL_SERVICE_CREDENTIAL ORDER_PRODUCT_CREDENTIAL BOOTSTRAP_ADMIN_PASSWORD; do
  grep -q "^$key=" .env.local-db && continue
  value=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
  [ "$key" = BOOTSTRAP_ADMIN_PASSWORD ] && value="Admin@${value:0:12}"
  printf '%s=%s\n' "$key" "$value" >> .env.local-db
done
# Add non-secret Auth/Gateway defaults missing from .env.local-db without overwriting existing values.
web_port=$(sed -n 's/^WEB_PORT=//p' .env.local-db | tail -1)
web_port=${web_port:-3000}
for pair in \
  "SPRING_PROFILES_ACTIVE=local" \
  "AUTH_COOKIE_SECURE=false" \
  "AUTH_COOKIE_SAME_SITE=Lax" \
  "SWAGGER_ENABLED=true" \
  "CORS_ALLOWED_ORIGINS=http://localhost:${web_port},http://127.0.0.1:${web_port}"; do
  key=${pair%%=*}
  grep -q "^$key=" .env.local-db && continue
  printf '%s\n' "$pair" >> .env.local-db
done
docker compose --env-file .env.local-db -f compose.local.yaml up --build -d --wait --wait-timeout 600
bash scripts/check-database.sh
port=$(sed -n 's/^WEB_PORT=//p' .env.local-db | tail -1)
printf '\nRagPOS is running: http://localhost:%s\n' "${port:-3000}"
printf 'Admin login: admin@ragpos.local / %s\n' "$(sed -n 's/^BOOTSTRAP_ADMIN_PASSWORD=//p' .env.local-db | tail -1)"
