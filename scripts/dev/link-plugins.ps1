<#
.SYNOPSIS
    Links local Freerouting KiCad and Autodesk Fusion plugin folders for zero-reinstall development.
#>
param(
    [string]$KiCadVersion = "10.0",
    [string]$CliPath = ""
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$KiCadPluginSrc = Join-Path $RepoRoot "integrations\KiCad\kicad-freerouting"
$KiCadTargetDir = Join-Path $env:USERPROFILE "Documents\KiCad\$KiCadVersion\3rdparty\plugins"
$KiCadTarget = Join-Path $KiCadTargetDir "app_freerouting_kicad-plugin"

New-Item -ItemType Directory -Force -Path $KiCadTargetDir | Out-Null
if (Test-Path $KiCadTarget) {
    Remove-Item $KiCadTarget -Force -Recurse
}
New-Item -ItemType Junction -Path $KiCadTarget -Target $KiCadPluginSrc | Out-Null
Write-Host "Linked KiCad plugin: $KiCadTarget -> $KiCadPluginSrc"

if (-not $CliPath) {
    $NativeCandidate = Join-Path $RepoRoot "build\native\nativeCompile\freerouting-cli.exe"
    $JarCandidate = Join-Path $RepoRoot "build\libs\freerouting-current-executable.jar"
    if (Test-Path $NativeCandidate) {
        $CliPath = $NativeCandidate
    } elseif (Test-Path $JarCandidate) {
        $CliPath = $JarCandidate
    }
}

[Environment]::SetEnvironmentVariable("FREEROUTING__PLUGIN__DEV_MODE", "true", "User")
if ($CliPath) {
    [Environment]::SetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH", $CliPath, "User")
    Write-Host "Set user env FREEROUTING__PLUGIN__CLI_PATH=$CliPath"
}
Write-Host "Set user env FREEROUTING__PLUGIN__DEV_MODE=true"
