#!/usr/bin/env bash
# End-to-end test of the order/payment/inventory/report loop through the API gateway.
#
#   scripts/e2e.sh [all]   build + start an isolated stack, run the flow, tear the stack down (default)
#   scripts/e2e.sh up      only build + start the isolated stack
#   scripts/e2e.sh run     only run the flow against a running stack
#   scripts/e2e.sh down    remove the isolated stack and its volumes
#
# The stack runs under the Compose project "ragpos_e2e" (own containers and volumes, own host ports
# 18xxx), so it never touches the ragpos_local_* data. Secrets come from .env.local-db; nothing is
# printed. State (generated env file, admin password) is kept in $E2E_STATE_DIR.
#
# Run against an already running stack instead: E2E_GATEWAY_URL=http://localhost:8080 \
#   E2E_ADMIN_PASSWORD=<bootstrap admin password> scripts/e2e.sh run
set -euo pipefail
cd "$(dirname "$0")/.."

PROJECT=ragpos_e2e
STATE_DIR="${E2E_STATE_DIR:-${TMPDIR:-/tmp}/ragpos_e2e_state}"
ENV_FILE="$STATE_DIR/env"
OVERRIDE="$STATE_DIR/override.yaml"
GATEWAY_PORT=18080
SERVICES=(postgres authentication-service product-service customer-service inventory-service
          order-service payment-service report-service api-gateway)

PYTHON="${PYTHON:-}"
if [ -z "$PYTHON" ]; then
  for candidate in python3 python; do
    if "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)' >/dev/null 2>&1; then
      PYTHON="$candidate"; break
    fi
  done
fi
[ -n "$PYTHON" ] || { echo 'python 3.8+ is required' >&2; exit 2; }

compose() {
  docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f compose.local.yaml -f "$OVERRIDE" "$@"
}

prepare_state() {
  [ -f .env.local-db ] || { echo '.env.local-db is missing; run scripts/start-local.sh once to create it' >&2; exit 2; }
  mkdir -p "$STATE_DIR"
  if [ ! -f "$STATE_DIR/admin_password" ]; then
    (umask 077; od -An -N18 -tx1 /dev/urandom | tr -d ' \n' > "$STATE_DIR/admin_password")
  fi
  # Same secrets as .env.local-db; own host ports so the stack can run beside the user's one.
  (umask 077
   grep -Ev '^(POSTGRES_PORT|WEB_PORT|GATEWAY_PORT|AUTH_PORT|INVENTORY_PORT|ORDER_PORT|RAG_PORT|REPORT_PORT|NEO4J_HTTP_PORT|NEO4J_BOLT_PORT|CUSTOMER_PORT|PRODUCT_PORT|PAYMENT_PORT|PAYMENT_MOCK_ENABLED)=' .env.local-db > "$ENV_FILE"
   printf '%s\n' POSTGRES_PORT=15433 WEB_PORT=13000 GATEWAY_PORT=$GATEWAY_PORT AUTH_PORT=18081 INVENTORY_PORT=18082 \
     ORDER_PORT=18083 RAG_PORT=18084 REPORT_PORT=18085 PRODUCT_PORT=18086 CUSTOMER_PORT=18087 PAYMENT_PORT=18088 \
     NEO4J_HTTP_PORT=17474 NEO4J_BOLT_PORT=17687 PAYMENT_MOCK_ENABLED=true >> "$ENV_FILE")
  # BOOTSTRAP_ADMIN_PASSWORD makes auth create the SYSTEM_ADMIN that approves the test tenant.
  (umask 077
   cat > "$OVERRIDE" <<EOF
services:
  authentication-service:
    environment:
      BOOTSTRAP_ADMIN_PASSWORD: "$(cat "$STATE_DIR/admin_password")"
EOF
  )
}

cmd_up() {
  prepare_state
  compose up --build -d --wait --wait-timeout 900 "${SERVICES[@]}"
}

cmd_down() {
  prepare_state
  compose down -v --remove-orphans
  rm -rf "$STATE_DIR"
}

cmd_run() {
  if [ -z "${E2E_GATEWAY_URL:-}" ]; then
    [ -f "$STATE_DIR/admin_password" ] || { echo "no stack state in $STATE_DIR; run 'scripts/e2e.sh up' first" >&2; exit 2; }
    export E2E_GATEWAY_URL="http://127.0.0.1:$GATEWAY_PORT"
    export E2E_ADMIN_PASSWORD="$(cat "$STATE_DIR/admin_password")"
  fi
  [ -n "${E2E_ADMIN_PASSWORD:-}" ] || { echo 'E2E_ADMIN_PASSWORD is required with E2E_GATEWAY_URL' >&2; exit 2; }
  "$PYTHON" -I scripts/e2e_flow.py
}

case "${1:-all}" in
  up) cmd_up ;;
  run) cmd_run ;;
  down) cmd_down ;;
  all)
    trap 'status=$?; if [ -z "${E2E_KEEP:-}" ]; then cmd_down || true; fi; exit $status' EXIT
    cmd_up
    cmd_run
    ;;
  *) echo "usage: $0 [all|up|run|down]" >&2; exit 2 ;;
esac
