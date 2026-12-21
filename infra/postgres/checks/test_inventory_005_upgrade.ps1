# Run against a disposable loopback cluster with an empty 004 template.
param([Parameter(Mandatory)][int]$Port, [string]$Template = 'upgrade15')
$ErrorActionPreference = 'Stop'
$env:PGHOST = '127.0.0.1'
$env:PGPORT = "$Port"
$env:PGUSER = 'postgres'
$database = 'upgrade005_' + [guid]::NewGuid().ToString('N')
Push-Location $PSScriptRoot
try {
    createdb -T $Template -O ragpos_inventory_app $database
    if ($LASTEXITCODE) { throw 'Cannot clone template' }
    function Invoke-UpgradeSql([string]$Sql) {
        $answer = psql -XAtq -v ON_ERROR_STOP=1 -d $database -c $Sql
        if ($LASTEXITCODE) { throw 'SQL failed' }
        return $answer
    }
    $migration = '../migrations/inventory_db/005_sales_reconciliation.sql'
    $insert = @"
INSERT INTO stock_reservations(tenant_id,order_id,status,expires_at,committed_at,released_at)
SELECT gen_random_uuid(),gen_random_uuid(),s,now()+interval '10 minutes',
 CASE WHEN s='COMMITTED' THEN now() END,
 CASE WHEN s IN ('RELEASED','EXPIRED') THEN now() END
FROM unnest(ARRAY['ACTIVE','COMMITTED','RELEASED','EXPIRED']) s
"@
    Invoke-UpgradeSql $insert
    $snapshot = "SELECT md5(jsonb_agg(to_jsonb(r) ORDER BY reservation_id)::text) FROM stock_reservations r"
    $before = Invoke-UpgradeSql $snapshot
    $failure = psql -Xq -d $database -f $migration 2>&1
    if (!$LASTEXITCODE -or "$failure" -notmatch 'XN-DB-05 preflight blocked') { throw 'Expected preflight rejection' }
    if ((Invoke-UpgradeSql $snapshot) -ne $before) { throw 'Legacy data changed' }
    $atomic = @"
SELECT to_regclass('reservation_reconciliations') IS NULL
 AND NOT EXISTS (SELECT FROM ragpos_meta.schema_migrations WHERE version LIKE '005%')
 AND NOT EXISTS (SELECT FROM information_schema.columns WHERE table_name='stock_reservations'
     AND column_name IN ('price_verification_status','reconciliation_lock_token','reserve_operation_id'))
 AND NOT EXISTS (SELECT FROM stock_transactions)
 AND NOT EXISTS (SELECT FROM reservation_history)
"@
    if ((Invoke-UpgradeSql $atomic) -ne 't') { throw 'Partial migration' }
    'C/D PASS'
    Invoke-UpgradeSql "UPDATE stock_reservations SET status='RELEASED', released_at=now() WHERE status='ACTIVE'"
    $history = "SELECT md5(jsonb_agg(jsonb_build_array(reservation_id,tenant_id,order_id,status,created_at,expires_at,released_at,committed_at) ORDER BY reservation_id)::text) FROM stock_reservations"
    $expected = Invoke-UpgradeSql $history
    foreach ($run in 1,2) {
        psql -Xq -v ON_ERROR_STOP=1 -d $database -f $migration -f verify_inventory_005.psql
        if ($LASTEXITCODE -or (Invoke-UpgradeSql $history) -ne $expected) { throw 'Upgrade or history failed' }
        if ((Invoke-UpgradeSql 'SELECT count(price_verification_status) FROM stock_reservations') -ne '0') { throw 'Fabricated evidence' }
    }
    'B/E/F/G PASS'
    $failure = psql -Xq -d $database -c $insert 2>&1
    if (!$LASTEXITCODE -or "$failure" -notmatch 'stock_reservations_active_p15_chk') { throw 'P15 not enforced' }
    'H PASS'
} finally {
    Pop-Location
}
