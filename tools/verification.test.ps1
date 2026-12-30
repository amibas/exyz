#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/verification.ps1"
$root = Join-Path ([IO.Path]::GetTempPath()) "exyz-verification-$([guid]::NewGuid().ToString('N'))"
$name = Get-WorkspaceLockName $root
$held = Enter-VerificationLock $name 'owner'
$job = $null
try {
    # A second slot is available, but a single-slot caller must wait for the owner.
    $job = Start-Job -ArgumentList $PSScriptRoot,$name -ScriptBlock {
        param($tools, $name)
        $ErrorActionPreference = 'Stop'
        . "$tools/verification.ps1"
        $second = Enter-VerificationLock $name 'second' -Slots 2
        try { 'second' } finally { Exit-VerificationLock $second }
        $first = Enter-VerificationLock $name 'first'
        try { 'first' } finally { Exit-VerificationLock $first }
    }
    $order = @(Receive-Job $job -Wait 6>&1 | ForEach-Object {
        if ($_ -is [string]) { $_ }
        elseif ("$_" -like '*waiting for*') {
            Exit-VerificationLock $held
            $held = $null
        }
    })
    if ($held -or ($order -join ',') -ne 'second,first') { throw 'Unexpected lock order' }

    # A failed run must still leave a distinct report and release the checkout lock.
    foreach ($class in 'Invalid-1','Invalid-2') {
        try {
            & "$PSScriptRoot/verify.ps1" -Jvm $class -ResultsDirectory $root
            throw 'Invalid class accepted'
        } catch {
            if ($_.Exception.Message -notlike "Expected a test class name*$class*") { throw }
        }
    }
    $reports = @(Get-ChildItem $root -Filter summary.json -Recurse)
    if ($reports.Count -ne 2) { throw 'Missing or overwritten failure report' }
    foreach ($report in $reports) {
        $result = Get-Content -LiteralPath $report.FullName -Raw | ConvertFrom-Json
        if ($result.status -ne 'failed' -or $result.passed -ne 0 -or !$result.commit -or !$result.error) {
            throw 'Failure was not recorded'
        }
    }
    Write-Host 'Verification scheduling and failure reporting passed.'
} finally {
    Exit-VerificationLock $held
    if ($job) { Remove-Job $job -Force }
    if (Test-Path $root) { Remove-Item -LiteralPath $root -Force -Recurse }
}
