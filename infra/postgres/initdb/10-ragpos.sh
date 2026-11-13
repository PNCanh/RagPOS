#!/usr/bin/env bash
set -euo pipefail
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/bootstrap.psql
psql --username "$POSTGRES_USER" --dbname postgres --set ON_ERROR_STOP=1 --file /db/configure-roles.psql
