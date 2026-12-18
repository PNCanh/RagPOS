# Thin wrapper: the E2E driver is the bash script (needs bash and python 3 on PATH, e.g. Git Bash).
param([ValidateSet('all', 'up', 'run', 'down')][string]$Command = 'all')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
  bash scripts/e2e.sh $Command
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
  Pop-Location
}
