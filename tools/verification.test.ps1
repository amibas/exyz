#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/verification.ps1"
. "$PSScriptRoot/android-verification.ps1"

function Test-RunnerOutput([string]$Name, [string[]]$Lines, [bool]$Valid, [int]$Passed, [int]$Skipped, [int]$Failed = 0) {
    $result = Read-InstrumentationResult $Lines @('Example')
    if ((!$result.error) -ne $Valid -or $result.passed -ne $Passed -or
        $result.skipped -ne $Skipped -or $result.failed -ne $Failed) {
        throw "$Name returned $result"
    }
}

$case = @('INSTRUMENTATION_STATUS: class=Example', 'INSTRUMENTATION_STATUS: test=first')
$start = $case + 'INSTRUMENTATION_STATUS_CODE: 1'
$pass = $start + $case + 'INSTRUMENTATION_STATUS_CODE: 0'
$other = @('INSTRUMENTATION_STATUS: class=Example', 'INSTRUMENTATION_STATUS: test=second')
$skip = $other + 'INSTRUMENTATION_STATUS_CODE: 1' + $other + 'INSTRUMENTATION_STATUS_CODE: -4'
$ignored = $other + 'INSTRUMENTATION_STATUS_CODE: -3'
$end = 'INSTRUMENTATION_CODE: -1'
$ok = @('OK (1 test)', $end)
Test-RunnerOutput 'pass' ($pass + $ok) $true 1 0
Test-RunnerOutput 'assumption' ($pass + $skip + 'OK (2 tests)' + $end) $true 1 1
Test-RunnerOutput 'ignored' ($pass + $ignored + $ok) $true 1 1
Test-RunnerOutput 'only skipped' ($skip + $ok) $false 0 1
Test-RunnerOutput 'failure' ($start + $case + 'INSTRUMENTATION_STATUS_CODE: -2' + 'FAILURES!!!' + $end) $false 0 0 1
Test-RunnerOutput 'empty' @($end) $false 0 0
Test-RunnerOutput 'truncated' ($pass + 'OK (1 test)') $false 1 0
Test-RunnerOutput 'unfinished' ($pass + $start + $ok) $false 1 0
Test-RunnerOutput 'wrong total' ($pass + 'OK (2 tests)' + $end) $false 1 0
Test-RunnerOutput 'runner startup failure' @('INSTRUMENTATION_FAILED: runner', $end) $false 0 0
if (!(Read-InstrumentationResult ($pass + $ok) @('Example', 'Missing')).error) {
    throw 'A passing class hid missing coverage'
}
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
    # Exercise both two-phase runners without a device.
    function Invoke-Adb {
        $start
        "INSTRUMENTATION_STATUS: $($args[-3])Pid=123"
        'INSTRUMENTATION_STATUS_CODE: 2'
        $case
        'INSTRUMENTATION_STATUS_CODE: 0'
        $ok
    }
    $runDir = $root
    $summary = @{ classes = @('Example'); stageMs = @{}; processIds = @{}; passed = 0; failed = 0; skipped = 0 }
    Invoke-Instrumentation prepare
    Invoke-Instrumentation reopen updateProcess
    if ($summary.processIds.prepare -ne 123 -or $summary.processIds.reopen -ne 123 -or
        !(Select-String -LiteralPath "$root/prepare.txt" -Pattern 'backupProcessPid=123') -or
        !(Select-String -LiteralPath "$root/reopen.txt" -Pattern 'updateProcessPid=123')) {
        throw 'Wrong process evidence for Backup or App Update.'
    }
    Write-Host 'Verification scheduling and failure reporting passed.'
} finally {
    Exit-VerificationLock $held
    if ($job) { Remove-Job $job -Force }
    if (Test-Path $root) { Remove-Item -LiteralPath $root -Force -Recurse }
}
