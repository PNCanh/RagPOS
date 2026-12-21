$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
$envFile = '.env.local-db'
if (-not (Test-Path $envFile)) {
    @('APP_ENV=local','POSTGRES_PORT=5433','WEB_PORT=3000','GATEWAY_PORT=8080','AUTH_PORT=8081','INVENTORY_PORT=8082','ORDER_PORT=8083','RAG_PORT=8084','REPORT_PORT=8085','NEO4J_HTTP_PORT=7474','NEO4J_BOLT_PORT=7687') |
        Set-Content -Encoding ASCII $envFile
    Write-Host 'Created private .env.local-db. Existing cloud .env was kept.'
}
# Add every secret compose.local.yaml needs that the file does not have yet; existing values are never changed.
$keys = @('POSTGRES_PASSWORD','AUTH_DB_PASSWORD','PRODUCT_DB_PASSWORD','CUSTOMER_DB_PASSWORD','INVENTORY_DB_PASSWORD','SALES_DB_PASSWORD','PAYMENT_DB_PASSWORD','REPORT_DB_PASSWORD','KNOWLEDGE_DB_PASSWORD','NEO4J_PASSWORD','JWT_SECRET','INTERNAL_AUTH_SECRET','PAYMENT_INTERNAL_TOKEN','PAYMENT_WEBHOOK_SECRET','INVENTORY_INTERNAL_SERVICE_CREDENTIAL','PRODUCT_INTERNAL_SERVICE_CREDENTIAL','ORDER_PRODUCT_CREDENTIAL','BOOTSTRAP_ADMIN_PASSWORD')
$existing = Get-Content $envFile | ForEach-Object { ($_ -split '=', 2)[0] }
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try {
    foreach ($key in $keys) {
        if ($existing -contains $key) { continue }
        $bytes = New-Object byte[] 32
        $rng.GetBytes($bytes)
        $value = -join ($bytes | ForEach-Object { $_.ToString('x2') })
        if ($key -eq 'BOOTSTRAP_ADMIN_PASSWORD') { $value = 'Admin@' + $value.Substring(0, 12) }
        Add-Content -Encoding ASCII $envFile "$key=$value"
    }
} finally { $rng.Dispose() }
# Add non-secret Auth/Gateway defaults missing from .env.local-db without overwriting existing values.
$existingPort = (Get-Content $envFile | Where-Object { $_ -match '^WEB_PORT=' } | Select-Object -Last 1) -replace '^WEB_PORT=', ''
$webPort = if ($existingPort) { $existingPort } else { '3000' }
$defaults = [ordered]@{
    'SPRING_PROFILES_ACTIVE' = 'local'
    'AUTH_COOKIE_SECURE'     = 'false'
    'AUTH_COOKIE_SAME_SITE'  = 'Lax'
    'SWAGGER_ENABLED'        = 'true'
    'CORS_ALLOWED_ORIGINS'   = "http://localhost:$webPort,http://127.0.0.1:$webPort"
}
$existing = Get-Content $envFile | ForEach-Object { ($_ -split '=', 2)[0] }
foreach ($entry in $defaults.GetEnumerator()) {
    if ($existing -contains $entry.Key) { continue }
    Add-Content -Encoding ASCII $envFile "$($entry.Key)=$($entry.Value)"
}
docker compose --env-file $envFile -f compose.local.yaml up --build -d --wait --wait-timeout 600
if ($LASTEXITCODE -ne 0) { throw 'Startup failed. Inspect docker compose --env-file .env.local-db -f compose.local.yaml logs --tail=100.' }
& (Join-Path $PSScriptRoot 'check-database.ps1')
$settings = @{}
Get-Content $envFile | ForEach-Object { $k, $v = $_ -split '=', 2; $settings[$k] = $v }
$port = if ($settings['WEB_PORT']) { $settings['WEB_PORT'] } else { '3000' }
Write-Host ''
Write-Host "RagPOS is running: http://localhost:$port"
Write-Host "Admin login: admin@ragpos.local / $($settings['BOOTSTRAP_ADMIN_PASSWORD'])"
