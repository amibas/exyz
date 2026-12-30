#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [string]$ApkDirectory,
    [string]$ResultsDirectory
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../verification.ps1"
. "$PSScriptRoot/../android-verification.ps1"

Invoke-VerificationRun 'BackupProcess' {
    $summary.device = $Serial
    $summary.classes = @('net.exyz.app.ui.account.BackupRestoreProcessTest')
    $summary.processIds = [ordered]@{}
    Install-VerificationApks
    Invoke-Instrumentation prepare

    # The runner may already have exited. Keep the encrypted document and local edits intact.
    $old = $summary.processIds.prepare
    Invoke-Adb shell am force-stop net.exyz.app
    Invoke-Adb shell "test ! -d /proc/$old && ! pidof net.exyz.app"
    Invoke-Instrumentation reopen
    if ($summary.processIds.reopen -eq $old) { throw 'Backup reopened under the original PID.' }
    Write-Host "Verified Backup across processes $old -> $($summary.processIds.reopen)"
}
