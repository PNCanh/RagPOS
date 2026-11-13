$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
if ($LASTEXITCODE -ne 0) { throw 'Schema check failed.' }
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql
if ($LASTEXITCODE -ne 0) { throw 'Database smoke check failed.' }
