# Local stack. Default: fast start from existing images. -Service web,order-service: rebuild only those.
# -Full: rebuild every image, then seed demo data. -Seed: only seed the running stack.
# The first run (no .env or a missing image) switches to -Full.
param(
    [switch]$Full,
    [switch]$Seed,
    [string[]]$Service = @()
)
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
$envFile = '.env'
# Older checkouts kept local secrets in .env.local-db: move them so the same volumes keep working.
if (-not (Test-Path $envFile) -and (Test-Path '.env.local-db')) {
    Move-Item '.env.local-db' $envFile
    Write-Host 'Renamed .env.local-db to .env.'
}
$composeArgs = @('--env-file', $envFile, '-f', 'compose.local.yaml')
$started = Get-Date
$Service = @($Service | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

function Invoke-Compose {
    docker compose @composeArgs @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($args -join ' ') failed. Inspect: docker compose $($composeArgs -join ' ') logs --tail=100" }
}

function Invoke-Seed {
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) { throw 'Seeding needs Node 20+ on PATH.' }
    node scripts/seed-demo.mjs --env-file $envFile
    if ($LASTEXITCODE -ne 0) { throw 'Seeding failed.' }
}

if ($Seed -and -not $Full) {
    if (-not (Test-Path $envFile)) { throw "$envFile is missing: start the stack first (scripts/start-local.ps1 -Full)." }
    $gateway = docker compose @composeArgs ps --status running -q api-gateway
    if (-not $gateway) { throw 'The stack is not running: start it first (scripts/start-local.ps1).' }
    Invoke-Seed
    Write-Host ("Seeded in {0:n0}s." -f ((Get-Date) - $started).TotalSeconds)
    return
}

if (-not (Test-Path $envFile)) {
    $Full = $true
    Write-Host 'First run: building every image and seeding demo data.'
    @('APP_ENV=local','POSTGRES_PORT=5433','WEB_PORT=3000','GATEWAY_PORT=8080','AUTH_PORT=8081','INVENTORY_PORT=8082','ORDER_PORT=8083','RAG_PORT=8084','REPORT_PORT=8085','NEO4J_HTTP_PORT=7474','NEO4J_BOLT_PORT=7687') |
        Set-Content -Encoding ASCII $envFile
    Write-Host 'Created private .env.'
}
# Add every secret compose.local.yaml needs that the file does not have yet; existing values are never changed.
$keys = @('POSTGRES_PASSWORD','AUTH_DB_PASSWORD','PRODUCT_DB_PASSWORD','CUSTOMER_DB_PASSWORD','INVENTORY_DB_PASSWORD','SALES_DB_PASSWORD','PAYMENT_DB_PASSWORD','REPORT_DB_PASSWORD','KNOWLEDGE_DB_PASSWORD','NEO4J_PASSWORD','JWT_SECRET','INTERNAL_AUTH_SECRET','PAYMENT_INTERNAL_TOKEN','PAYMENT_WEBHOOK_SECRET','INVENTORY_INTERNAL_SERVICE_CREDENTIAL','PRODUCT_INTERNAL_SERVICE_CREDENTIAL','ORDER_PRODUCT_CREDENTIAL','ORDER_INVENTORY_CREDENTIAL','ORDER_INVENTORY_CLOSE_CREDENTIAL','BOOTSTRAP_ADMIN_PASSWORD')
$existing = Get-Content $envFile | ForEach-Object { ($_ -split '=', 2)[0] }
# A hand-edited file may lack a final newline; appending then would glue the new key onto the last value.
$raw = [System.IO.File]::ReadAllText((Resolve-Path $envFile))
if ($raw.Length -gt 0 -and -not $raw.EndsWith("`n")) { Add-Content -Encoding ASCII $envFile '' }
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
# Add non-secret Auth/Gateway defaults missing from .env without overwriting existing values.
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
if (-not $Full) {
    # Images built from this repository have no tag or digest; a missing one means the stack was never built here.
    $missing = docker compose @composeArgs config --images | Where-Object { $_ -notmatch '[:@]' } |
        Where-Object { -not (docker image ls -q $_) }
    if ($missing) {
        $Full = $true
        Write-Host "Missing images ($($missing -join ', ')): building every image and seeding demo data."
    }
}
if ($Full) {
    Invoke-Compose build
} elseif ($Service.Count) {
    Invoke-Compose build @Service
}
# Postgres first, then the versioned migrations (each one skips itself once applied), then the services, so a
# service never starts on a schema older than its code. A new volume is initialised by the same script.
Invoke-Compose up -d --wait --wait-timeout 300 postgres
# psql prints NOTICEs on stderr; Windows PowerShell would stop on the first one while stderr is redirected.
$ErrorActionPreference = 'Continue'
$migration = docker compose @composeArgs exec -T postgres bash /docker-entrypoint-initdb.d/10-ragpos.sh 2>&1 | Out-String
$migrationExit = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($migrationExit -ne 0) { Write-Host $migration; throw 'Database migration failed.' }
Write-Host 'Database migrations are up to date.'
Invoke-Compose up -d --wait --wait-timeout 600
& (Join-Path $PSScriptRoot 'check-database.ps1')
if ($Full) { Invoke-Seed }
$settings = @{}
Get-Content $envFile | ForEach-Object { $k, $v = $_ -split '=', 2; $settings[$k] = $v }
$port = if ($settings['WEB_PORT']) { $settings['WEB_PORT'] } else { '3000' }
Write-Host ''
Write-Host "RagPOS is running: http://localhost:$port"
Write-Host "Admin login: admin@ragpos.local / $($settings['BOOTSTRAP_ADMIN_PASSWORD'])"
Write-Host ("Done in {0:n0}s." -f ((Get-Date) - $started).TotalSeconds)
