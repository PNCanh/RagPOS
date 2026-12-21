#!/usr/bin/env bash
# Local stack. Default: fast start from existing images. --service web,order-service: rebuild only those.
# --full: rebuild every image, then seed demo data. --seed: only seed the running stack.
# The first run (no .env.local-db or a missing image) switches to --full.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
export MSYS_NO_PATHCONV=1 # Git Bash: keep container paths such as /docker-entrypoint-initdb.d as they are.
full=0 seed=0 services=()
while [ $# -gt 0 ]; do
  case "$1" in
    --full) full=1 ;;
    --seed) seed=1 ;;
    --service) shift; [ $# -gt 0 ] || { echo 'usage: --service web,order-service' >&2; exit 2; }; IFS=',' read -r -a services <<< "$1" ;;
    --service=*) IFS=',' read -r -a services <<< "${1#--service=}" ;;
    *) echo "usage: $0 [--full | --seed | --service a,b]" >&2; exit 2 ;;
  esac
  shift
done
started=$SECONDS
compose() { docker compose --env-file .env.local-db -f compose.local.yaml "$@"; }
run_seed() {
  command -v node >/dev/null || { echo 'Seeding needs Node 20+ on PATH.' >&2; exit 1; }
  node scripts/seed-demo.mjs --env-file .env.local-db
}

if [ "$seed" = 1 ] && [ "$full" = 0 ]; then
  [ -f .env.local-db ] || { echo '.env.local-db is missing: start the stack first (scripts/start-local.sh --full).' >&2; exit 1; }
  [ -n "$(compose ps --status running -q api-gateway)" ] || { echo 'The stack is not running: start it first (scripts/start-local.sh).' >&2; exit 1; }
  run_seed
  printf 'Seeded in %ss.\n' "$((SECONDS - started))"
  exit 0
fi

if [ ! -f .env.local-db ]; then
  full=1
  echo 'First run: building every image and seeding demo data.'

  printf 'APP_ENV=local\nPOSTGRES_PORT=5433\nWEB_PORT=3000\nGATEWAY_PORT=8080\nAUTH_PORT=8081\nINVENTORY_PORT=8082\nORDER_PORT=8083\nRAG_PORT=8084\nREPORT_PORT=8085\nNEO4J_HTTP_PORT=7474\nNEO4J_BOLT_PORT=7687\n' > .env.local-db
  echo 'Created private .env.local-db. Existing cloud .env was kept.'
fi
# Add every secret compose.local.yaml needs that the file does not have yet; existing values are never changed.
# A hand-edited file may lack a final newline; appending then would glue the new key onto the last value.
[ -s .env.local-db ] && [ -n "$(tail -c1 .env.local-db)" ] && echo >> .env.local-db
for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD PRODUCT_DB_PASSWORD CUSTOMER_DB_PASSWORD INVENTORY_DB_PASSWORD SALES_DB_PASSWORD PAYMENT_DB_PASSWORD REPORT_DB_PASSWORD KNOWLEDGE_DB_PASSWORD NEO4J_PASSWORD JWT_SECRET INTERNAL_AUTH_SECRET PAYMENT_INTERNAL_TOKEN PAYMENT_WEBHOOK_SECRET INVENTORY_INTERNAL_SERVICE_CREDENTIAL PRODUCT_INTERNAL_SERVICE_CREDENTIAL ORDER_PRODUCT_CREDENTIAL ORDER_INVENTORY_CREDENTIAL ORDER_INVENTORY_CLOSE_CREDENTIAL BOOTSTRAP_ADMIN_PASSWORD; do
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
if [ "$full" = 0 ]; then
  # Images built from this repository have no tag or digest; a missing one means the stack was never built here.
  missing=$(compose config --images | grep -v '[:@]' | while read -r image; do [ -n "$(docker image ls -q "$image")" ] || echo "$image"; done)
  if [ -n "$missing" ]; then
    full=1
    echo "Missing images ($(echo $missing)): building every image and seeding demo data."
  fi
fi
if [ "$full" = 1 ]; then
  compose build
elif [ ${#services[@]} -gt 0 ]; then
  compose build "${services[@]}"
fi
# Postgres first, then the versioned migrations (each one skips itself once applied), then the services, so a
# service never starts on a schema older than its code. A new volume is initialised by the same script.
compose up -d --wait --wait-timeout 300 postgres
if ! migration=$(compose exec -T postgres bash /docker-entrypoint-initdb.d/10-ragpos.sh 2>&1); then
  printf '%s\n' "$migration" >&2
  echo 'Database migration failed.' >&2
  exit 1
fi
echo 'Database migrations are up to date.'
compose up -d --wait --wait-timeout 600
bash scripts/check-database.sh
if [ "$full" = 1 ]; then run_seed; fi
port=$(sed -n 's/^WEB_PORT=//p' .env.local-db | tail -1)
printf '\nRagPOS is running: http://localhost:%s\n' "${port:-3000}"
printf 'Admin login: admin@ragpos.local / %s\n' "$(sed -n 's/^BOOTSTRAP_ADMIN_PASSWORD=//p' .env.local-db | tail -1)"
printf 'Done in %ss.\n' "$((SECONDS - started))"
