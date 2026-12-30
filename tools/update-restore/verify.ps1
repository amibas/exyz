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

Invoke-VerificationRun 'UpdateProcess' {
    $summary.device = $Serial
    $summary.classes = @('net.exyz.app.ui.about.UpdateInstallProcessTest')
    $summary.processIds = [ordered]@{}
    Install-VerificationApks
    Invoke-Instrumentation prepare updateProcess
    $old = $summary.processIds.prepare
    Invoke-Adb shell am force-stop net.exyz.app
    Invoke-Adb shell "test ! -d /proc/$old && ! pidof net.exyz.app"
    Invoke-Instrumentation reopen updateProcess
    if ($summary.processIds.reopen -eq $old) { throw 'App Update reopened under the original PID.' }
    Write-Host "Verified App Update across processes $old -> $($summary.processIds.reopen)"
}
