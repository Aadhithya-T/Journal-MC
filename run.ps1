param (
    [switch]$Build
)

Set-Location -Path $PSScriptRoot

$isWin = $IsWindows -or $env:OS -eq "Windows_NT"
$wrapper = if ($isWin) { ".\gradlew.bat" } else { "./gradlew" }
$gradleCmd = if (Test-Path $wrapper) { $wrapper } else { "gradle" }

if ($Build) {
    Write-Host "Building MC-Journal via Gradle..." -ForegroundColor Cyan
    & $gradleCmd clean build
    if ($LASTEXITCODE -ne 0) {
        Write-Host "Build failed!" -ForegroundColor Red
        exit $LASTEXITCODE
    }
}

Write-Host "Launching MC-Journal via Gradle..." -ForegroundColor Green
& $gradleCmd run
exit $LASTEXITCODE
