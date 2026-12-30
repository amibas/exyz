#Requires -Version 7.0
<#
.SYNOPSIS
Run the optional offline SAF journey with a debug APK, Python 3.11+ and the API 35 default x86_64 SDK image.
.EXAMPLE
pwsh -NoLogo -NoProfile -NonInteractive -File tools/backup-restore/saf.ps1 -Apk app/build/outputs/apk/debug/app-debug.apk
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [ValidateRange(5554, 5682)][int]$Port = 5582,
    [string]$ResultsDirectory
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'This journey requires Windows.' }
if ($Port % 2) { throw 'Choose an even emulator console port.' }
$apkPath = (Resolve-Path -LiteralPath $Apk).Path
if (!(Test-Path -LiteralPath $apkPath -PathType Leaf)) { throw 'Expected a debug APK file.' }
$repo = (Resolve-Path "$PSScriptRoot/../..").Path
. "$PSScriptRoot/../verification.ps1"
$serial = "emulator-$Port"
$workspaceLock = $deviceLock = $null
try {
    $workspaceLock = Enter-VerificationLock -Name (Get-WorkspaceLockName $repo) -Task 'backup-saf'
    $deviceLock = Enter-VerificationLock -Name "device-$serial" -Task 'backup-saf'
    Initialize-VerificationEnvironment $repo
    if (!$env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
    $out = New-VerificationDirectory -Root $ResultsDirectory -Name 'backup-saf'
    python -B -u "$PSScriptRoot/saf.py" $apkPath $serial $out
    if ($LASTEXITCODE) { throw "Backup SAF journey failed. See $out" }
} finally {
    Exit-VerificationLock $deviceLock
    Exit-VerificationLock $workspaceLock
}
