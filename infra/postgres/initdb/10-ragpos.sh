#!/usr/bin/env bash
set -euo pipefail
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/bootstrap.psql
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/configure-roles.psql
# Post-baseline migrations: one directory per database, applied in file order.
# Each file checks ragpos_meta.schema_migrations itself, so re-running is safe.
for dir in /db/migrations/*/; do
  db="$(basename "$dir")"
  for file in "$dir"*.sql; do
    [ -e "$file" ] || continue
    echo "Applying $(basename "$file") to $db"
    psql --username "$POSTGRES_USER" --dbname "$db" --set ON_ERROR_STOP=1 --file "$file"
  done
done
