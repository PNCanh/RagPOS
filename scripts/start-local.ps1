$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
if (-not (Test-Path '.env.local-db')) {
    $keys = @('POSTGRES_PASSWORD','AUTH_DB_PASSWORD','PRODUCT_DB_PASSWORD','CUSTOMER_DB_PASSWORD','INVENTORY_DB_PASSWORD','SALES_DB_PASSWORD','PAYMENT_DB_PASSWORD','REPORT_DB_PASSWORD','KNOWLEDGE_DB_PASSWORD','NEO4J_PASSWORD','JWT_SECRET')
    $lines = @('APP_ENV=test','POSTGRES_PORT=5433','WEB_PORT=3000','GATEWAY_PORT=8080','AUTH_PORT=8081','INVENTORY_PORT=8082','ORDER_PORT=8083','RAG_PORT=8084','REPORT_PORT=8085','NEO4J_HTTP_PORT=7474','NEO4J_BOLT_PORT=7687')
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        foreach ($key in $keys) {
            $bytes = New-Object byte[] 32
            $rng.GetBytes($bytes)
            $value = -join ($bytes | ForEach-Object { $_.ToString('x2') })
            $lines += "$key=$value"
        }
    } finally { $rng.Dispose() }
    $lines | Set-Content -Encoding ASCII '.env.local-db'
    Write-Host 'Created private .env.local-db. Existing cloud .env was kept.'
}
docker compose --env-file .env.local-db -f compose.local.yaml up --build -d --wait --wait-timeout 600
if ($LASTEXITCODE -ne 0) { throw 'Startup failed. Inspect docker compose --env-file .env.local-db -f compose.local.yaml logs --tail=100.' }
& (Join-Path $PSScriptRoot 'check-database.ps1')
Write-Host 'Open http://localhost:3000 (or WEB_PORT from .env.local-db). APP_ENV=test shows service readiness.'
