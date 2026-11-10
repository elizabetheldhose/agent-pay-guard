<#
.SYNOPSIS
    Loads the repository-root .env into this PowerShell session and starts the backend with the
    dev profile.

.DESCRIPTION
    Every KEY=VALUE line of .env becomes an environment variable of the current session (values
    in .env replace variables of the same name that are already set). Values are never printed;
    only the variable names are listed. Then the backend is started from backend/ with
    `mvn spring-boot:run` and the dev profile, which uses the console OTP sender.

    Start PostgreSQL and Redis first: docker compose up -d

.PARAMETER SpringArgs
    Extra Spring Boot arguments passed to the application, e.g. --server.port=8089

.EXAMPLE
    .\run-backend.ps1

.EXAMPLE
    .\run-backend.ps1 --server.port=8089 --logging.level.root=WARN
#>
[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $SpringArgs
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$envFile = Join-Path $root '.env'
$backend = Join-Path $root 'backend'

if (-not (Test-Path $envFile)) {
    Write-Error "No .env at $envFile. Copy .env.example to .env and fill in the values."
    exit 1
}

# ---- Load .env ---------------------------------------------------------------------------
# Supported: KEY=VALUE, optional "export " prefix, optional matching single or double quotes
# around the value. Lines that are blank or start with # are ignored. Everything after the
# first '=' is the value (so '#' inside a value is kept).
$loaded = New-Object System.Collections.Generic.List[string]
$lineNumber = 0
foreach ($line in Get-Content -LiteralPath $envFile -Encoding UTF8) {
    $lineNumber++
    $trimmed = $line.Trim()
    if ($trimmed -eq '' -or $trimmed.StartsWith('#')) { continue }
    if ($trimmed.StartsWith('export ')) { $trimmed = $trimmed.Substring(7).TrimStart() }

    $eq = $trimmed.IndexOf('=')
    if ($eq -lt 1) {
        Write-Warning ".env line ${lineNumber}: not KEY=VALUE, skipped."
        continue
    }
    $name = $trimmed.Substring(0, $eq).Trim()
    $value = $trimmed.Substring($eq + 1).Trim()
    if ($name -notmatch '^[A-Za-z_][A-Za-z0-9_]*$') {
        Write-Warning ".env line ${lineNumber}: invalid variable name, skipped."
        continue
    }
    if ($value.Length -ge 2 -and
        (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    Set-Item -Path "Env:$name" -Value $value
    $loaded.Add($name)
}
Write-Host "Loaded from .env: $($loaded -join ', ')"

# ---- Check what the backend needs (names only, never values) ----------------------------
$missing = @()
foreach ($required in 'POSTGRES_PASSWORD', 'REDIS_PASSWORD', 'LIMELY_OTP_SECRET') {
    if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($required))) { $missing += $required }
}
if ($missing.Count -gt 0) {
    Write-Error "Set these in .env first: $($missing -join ', ')"
    exit 1
}
if ($env:LIMELY_OTP_SECRET.Length -lt 32) {
    Write-Error 'LIMELY_OTP_SECRET must be at least 32 characters (e.g. openssl rand -base64 48).'
    exit 1
}
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Error 'mvn is not on PATH. Install Maven 3.9+ and JDK 25.'
    exit 1
}

# ---- Start the backend -------------------------------------------------------------------
# The -D arguments are quoted on purpose: Windows PowerShell 5.1 splits an unquoted
# -Dname.with.dots=value at the first dot.
$mavenArgs = @('spring-boot:run', '-Dspring-boot.run.profiles=dev')
if ($SpringArgs -and $SpringArgs.Count -gt 0) {
    $mavenArgs += "-Dspring-boot.run.arguments=$($SpringArgs -join ' ')"
}

Write-Host "Starting backend (dev profile) from $backend ..."
Push-Location $backend
try {
    & mvn @mavenArgs
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $code
