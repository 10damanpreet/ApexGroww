$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ProjectRoot
$JarPath = Join-Path $ProjectRoot "target\stock-market-simulator.jar"

if (-not (Test-Path $JarPath)) {
    Write-Host "Building frontend and backend package..." -ForegroundColor Cyan
    Push-Location (Join-Path $ProjectRoot "frontend")
    npm run build
    Pop-Location

    $mvn = Get-Command mvn -ErrorAction SilentlyContinue
    $mvnCmd = if ($mvn) { $mvn.Source } else { "C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.1\plugins\maven-plugin\lib\maven3\bin\mvn.cmd" }
    & $mvnCmd package -DskipTests
}

Write-Host "Launching ApexGroww Platform (press Ctrl+C to stop)..." -ForegroundColor Green
java -jar $JarPath --open @args
