#!/usr/bin/env bash
set -euo pipefail
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/bootstrap.psql
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/configure-roles.psql

export LC_ALL=C
for migration in /db/migrations/*/[0-9]*.sql; do
  directory=${migration%/*}
  database=${directory##*/}
  echo "Migration: $database/${migration##*/}"
  psql --username "$POSTGRES_USER" --dbname "$database" --set ON_ERROR_STOP=1 --file "$migration"
done
