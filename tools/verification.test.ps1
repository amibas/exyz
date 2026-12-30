#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/verification.ps1"
. "$PSScriptRoot/android-verification.ps1"

function Test-RunnerOutput(
    [string]$Name,
    [string[]]$Lines,
    [bool]$Valid,
    [int]$Passed,
    [int]$Skipped,
    [int]$Failed = 0,
    [string[]]$FailedTests = @()
) {
    $result = Read-InstrumentationResult $Lines @('Example')
    if ((!$result.error) -ne $Valid -or $result.passed -ne $Passed -or
        $result.skipped -ne $Skipped -or $result.failed -ne $Failed -or
        ($result.failedTests -join ',') -cne ($FailedTests -join ',')) {
        throw "$Name returned $result"
    }
}

$case = @('INSTRUMENTATION_STATUS: class=Example', 'INSTRUMENTATION_STATUS: test=first')
$start = $case + 'INSTRUMENTATION_STATUS_CODE: 1'
$pass = $start + $case + 'INSTRUMENTATION_STATUS_CODE: 0'
$other = @('INSTRUMENTATION_STATUS: class=Example', 'INSTRUMENTATION_STATUS: test=second')
$otherStart = $other + 'INSTRUMENTATION_STATUS_CODE: 1'
$third = @('INSTRUMENTATION_STATUS: class=Example', 'INSTRUMENTATION_STATUS: test=third')
$thirdStart = $third + 'INSTRUMENTATION_STATUS_CODE: 1'
$skip = $otherStart + $other + 'INSTRUMENTATION_STATUS_CODE: -4'
$ignored = $other + 'INSTRUMENTATION_STATUS_CODE: -3'
$end = 'INSTRUMENTATION_CODE: -1'
$ok = @('OK (1 test)', $end)
Test-RunnerOutput 'pass' ($pass + $ok) $true 1 0
Test-RunnerOutput 'assumption' ($pass + $skip + 'OK (2 tests)' + $end) $true 1 1
Test-RunnerOutput 'ignored' ($pass + $ignored + $ok) $true 1 1
Test-RunnerOutput 'only skipped' ($skip + $ok) $false 0 1
Test-RunnerOutput 'failure' (
    $start + $case + 'INSTRUMENTATION_STATUS: stack=AssertionError: secret detail' +
    'INSTRUMENTATION_STATUS_CODE: -2' + 'FAILURES!!!' + $end
) $false 0 0 1 @('Example#first')
Test-RunnerOutput 'mixed failures' (
    $pass + $ignored +
    $thirdStart + $third + 'INSTRUMENTATION_STATUS_CODE: -1' +
    $start + $case + 'INSTRUMENTATION_STATUS_CODE: -2' + 'FAILURES!!!' + $end
) $false 1 1 2 @('Example#third', 'Example#first')
Test-RunnerOutput 'empty' @($end) $false 0 0
Test-RunnerOutput 'truncated' ($pass + 'OK (1 test)') $false 1 0
Test-RunnerOutput 'unfinished' ($pass + $start + $ok) $false 1 0
Test-RunnerOutput 'wrong total' ($pass + 'OK (2 tests)' + $end) $false 1 0
Test-RunnerOutput 'runner startup failure' @('INSTRUMENTATION_FAILED: runner', $end) $false 0 0
if (!(Read-InstrumentationResult ($pass + $ok) @('Example', 'Missing')).error) {
    throw 'A passing class hid missing coverage'
}

# Verify JVM JUnit XML parsing extracts counts and class#method names only.
[xml]$jvmXml = @'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="net.exyz.ExampleTest" tests="5" skipped="1" failures="1" errors="1">
  <testcase name="firstPass" classname="net.exyz.ExampleTest" time="0.01"/>
  <testcase name="secondPass" classname="net.exyz.ExampleTest" time="0.01"/>
  <testcase name="skippedCase" classname="net.exyz.ExampleTest" time="0.00"><skipped/></testcase>
  <testcase name="badAssert" classname="net.exyz.ExampleTest" time="0.02">
    <failure message="secret failure text" type="java.lang.AssertionError">stack trace</failure>
  </testcase>
  <testcase name="badCrash[2]&#10;case" classname="net.exyz.ExampleTest" time="0.01">
    <error message="secret error text" type="java.lang.RuntimeException">stack trace</error>
  </testcase>
</testsuite>
'@
$jvmResult = Read-JvmResult $jvmXml
if ($jvmResult.passed.Count -ne 2 -or ($jvmResult.passed -join ',') -cne 'net.exyz.ExampleTest,net.exyz.ExampleTest' -or
    $jvmResult.skipped -ne 1 -or $jvmResult.failed -ne 2 -or
    ($jvmResult.failedTests -join ',') -cne 'net.exyz.ExampleTest#badAssert,net.exyz.ExampleTest#badCrash[2]\u000acase') {
    throw "Unexpected JVM XML result: $jvmResult"
}
$longMethod = 'x' * 256 + 'private'
$longTest = @($case[0], "INSTRUMENTATION_STATUS: test=$longMethod")
$longCase = $longTest + 'INSTRUMENTATION_STATUS_CODE: 1' + $longTest + 'INSTRUMENTATION_STATUS_CODE: -2' + $end
Test-RunnerOutput 'bounded failure' $longCase $false 0 0 1 @("Example#$('x' * 256)…")

$root = Join-Path ([IO.Path]::GetTempPath()) "exyz-verification-$([guid]::NewGuid().ToString('N'))"
$name = Get-WorkspaceLockName $root
$held = Enter-VerificationLock $name 'owner'
$repoLock = $null
$job = $null
$lockJob = $null
$savedRequireClean = $env:EXYZ_REQUIRE_CLEAN
$savedOvnfsMount = $env:OVNFS_MOUNT
$savedPath = $env:PATH
$savedGit = @(Get-ChildItem Env:GIT_*)

function Invoke-TestGit([string]$RepoPath) {
    $gitArgs = @('-C', $RepoPath, '-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false') + $args
    $out = & git @gitArgs 2>&1
    if ($LASTEXITCODE) { throw "git $($args -join ' ') failed: $($out -join "`n")" }
    $out
}

function Invoke-IsolatedRun([string]$RepoPath, [string]$Mode, [scriptblock]$Action, [string]$ExpectError = $null) {
    $ResultsDirectory = Join-Path $root "run-$([guid]::NewGuid().ToString('N'))"
    $caught = $null
    try {
        Invoke-VerificationRun $Mode $Action -Repo $RepoPath
    } catch {
        $caught = $_.Exception.Message
    }
    if ($ExpectError) {
        if (!$caught -or $caught -notlike $ExpectError) {
            throw "Expected error matching '$ExpectError' for $Mode, got '$caught'"
        }
    } elseif ($caught) {
        throw "Unexpected failure for ${Mode}: $caught"
    }
    $report = @(Get-ChildItem -LiteralPath $ResultsDirectory -Filter summary.json -Recurse)
    if ($report.Count -ne 1) { throw "Expected one summary.json for $Mode" }
    Get-Content -LiteralPath $report[0].FullName -Raw | ConvertFrom-Json
}

try {
    $env:EXYZ_REQUIRE_CLEAN = $null
    $env:OVNFS_MOUNT = $null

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

    # Exercise both two-phase runners and a failing instrumentation run without a device.
    $script:adbMode = 'pass'
    function Invoke-Adb {
        if ($script:adbMode -eq 'fail') {
            $start
            $case
            'INSTRUMENTATION_STATUS: stack=AssertionError: sensitive detail'
            'INSTRUMENTATION_STATUS_CODE: -2'
            'FAILURES!!!'
            $end
            return
        }
        $start
        "INSTRUMENTATION_STATUS: $($args[-3])Pid=123"
        'INSTRUMENTATION_STATUS_CODE: 2'
        $case
        'INSTRUMENTATION_STATUS_CODE: 0'
        $ok
    }
    $runDir = $root
    $summary = @{ classes = @('Example'); stageMs = @{}; processIds = @{}; passed = 0; failed = 0; skipped = 0; failedTests = @() }
    Invoke-Instrumentation prepare
    Invoke-Instrumentation reopen updateProcess
    if ($summary.processIds.prepare -ne 123 -or $summary.processIds.reopen -ne 123 -or
        !(Select-String -LiteralPath "$root/prepare.txt" -Pattern 'backupProcessPid=123') -or
        !(Select-String -LiteralPath "$root/reopen.txt" -Pattern 'updateProcessPid=123')) {
        throw 'Wrong process evidence for Backup or App Update.'
    }
    $script:adbMode = 'fail'
    $failSummary = Invoke-IsolatedRun (Split-Path $PSScriptRoot) 'FailedAndroid' {
        $summary.classes = @('Example')
        Invoke-Instrumentation
    } -ExpectError 'Android test run failed*'
    if ($failSummary.status -ne 'failed' -or $failSummary.failed -ne 1 -or
        ($failSummary.failedTests -join ',') -cne 'Example#first') {
        throw 'Failed instrumentation summary lost the test name'
    }

    # Keep Git overrides, global hooks and ignore rules out of the temporary repositories.
    foreach ($key in @(Get-ChildItem Env:GIT_* -Name)) { Remove-Item -LiteralPath "Env:$key" }
    $env:GIT_CONFIG_NOSYSTEM = '1'
    $env:GIT_CONFIG_GLOBAL = "$root/empty-config"
    $gitRepo = Join-Path $root 'git-repo'
    [void][IO.Directory]::CreateDirectory($gitRepo)
    [void](Invoke-TestGit $gitRepo init -q --template= --initial-branch=main)
    [IO.File]::WriteAllText("$gitRepo/tracked.txt", "v1`n")
    [void](Invoke-TestGit $gitRepo add -- tracked.txt)
    [void](Invoke-TestGit $gitRepo commit -qm initial)
    $sha1 = (Invoke-TestGit $gitRepo rev-parse HEAD | Select-Object -First 1).Trim()

    # Commit must be captured AFTER acquiring the workspace lock.
    $lockOut = Join-Path $root 'lock-after'
    $repoLock = Enter-VerificationLock (Get-WorkspaceLockName $gitRepo) 'holder'
    $lockJob = Start-Job -ArgumentList $PSScriptRoot,$gitRepo,$lockOut -ScriptBlock {
        param($tools, $repo, $results)
        $ErrorActionPreference = 'Stop'
        . "$tools/verification.ps1"
        $ResultsDirectory = $results
        Invoke-VerificationRun 'AfterLock' { } -Repo $repo
    }
    $sha2 = $null
    $null = Receive-Job $lockJob -Wait 6>&1 | ForEach-Object {
        if ("$_" -like '*waiting for*' -and $repoLock) {
            [IO.File]::WriteAllText("$gitRepo/tracked.txt", "v2`n")
            [void](Invoke-TestGit $gitRepo add -- tracked.txt)
            [void](Invoke-TestGit $gitRepo commit -qm second)
            $sha2 = (Invoke-TestGit $gitRepo rev-parse HEAD | Select-Object -First 1).Trim()
            Exit-VerificationLock $repoLock
            $repoLock = $null
        }
    }
    if ($lockJob.State -ne 'Completed' -or !$sha2 -or $sha2 -ceq $sha1) {
        throw 'Commit-after-lock job did not run as expected'
    }
    $afterLockReport = Get-Content -LiteralPath (Get-ChildItem -LiteralPath $lockOut -Filter summary.json -Recurse).FullName -Raw | ConvertFrom-Json
    if ($afterLockReport.status -ne 'passed' -or $afterLockReport.commit -cne $sha2 -or $afterLockReport.endCommit -cne $sha2) {
        throw "Commit was not captured after workspace lock: $($afterLockReport | ConvertTo-Json -Compress)"
    }

    if ($afterLockReport.dirty -ne $false -or $afterLockReport.endDirty -ne $false -or
        $afterLockReport.mergeHeads.Count -ne 0 -or $afterLockReport.failedTests.Count -ne 0) {
        throw 'Clean checkout evidence was incorrect'
    }
    # The same untracked file becomes staged without any unstaged changes.
    [IO.File]::WriteAllText("$gitRepo/new.txt", "new`n")
    foreach ($kind in 'Untracked', 'Staged') {
        if ($kind -eq 'Staged') { [void](Invoke-TestGit $gitRepo add -- new.txt) }
        $dirty = Invoke-IsolatedRun $gitRepo $kind { }
        if ($dirty.status -ne 'passed' -or !$dirty.dirty -or !$dirty.endDirty) { throw "$kind change missed" }
        $env:EXYZ_REQUIRE_CLEAN = '1'
        $null = Invoke-IsolatedRun $gitRepo "Strict$kind" { throw 'Action ran' } -ExpectError '*EXYZ_REQUIRE_CLEAN=1*dirty*'
        $env:EXYZ_REQUIRE_CLEAN = $null
    }
    [void](Invoke-TestGit $gitRepo rm -q --cached -- new.txt)
    [IO.File]::Delete("$gitRepo/new.txt")
    # In-progress merge (MERGE_HEAD populated) in normal TDD mode
    [void](Invoke-TestGit $gitRepo checkout -qb side)
    [IO.File]::WriteAllText("$gitRepo/side.txt", "side`n")
    [void](Invoke-TestGit $gitRepo add -- side.txt)
    [void](Invoke-TestGit $gitRepo commit -qm side)
    $sideSha = (Invoke-TestGit $gitRepo rev-parse HEAD | Select-Object -First 1).Trim()
    [void](Invoke-TestGit $gitRepo checkout -q main)
    [void](Invoke-TestGit $gitRepo merge --no-commit --no-ff side)
    $mergeRun = Invoke-IsolatedRun $gitRepo 'MergeTdd' { }
    if ($mergeRun.status -ne 'passed' -or $mergeRun.dirty -ne $true -or (@($mergeRun.mergeHeads) -join ',') -cne $sideSha) {
        throw "In-progress merge not recorded: $($mergeRun | ConvertTo-Json -Compress)"
    }
    $env:EXYZ_REQUIRE_CLEAN = '1'
    $null = Invoke-IsolatedRun $gitRepo 'StrictMerge' { throw 'Action ran' } -ExpectError '*EXYZ_REQUIRE_CLEAN=1*merge*'
    [void](Invoke-TestGit $gitRepo merge --abort)
    $env:EXYZ_REQUIRE_CLEAN = $null

    # Mid-run HEAD change must fail even in normal TDD mode.
    $headChanged = Invoke-IsolatedRun $gitRepo 'HeadChange' {
        [IO.File]::WriteAllText("$gitRepo/tracked.txt", "v3`n")
        [void](Invoke-TestGit $gitRepo add -- tracked.txt)
        [void](Invoke-TestGit $gitRepo commit -qm third)
    } -ExpectError '*HEAD changed during verification*'
    $sha3 = (Invoke-TestGit $gitRepo rev-parse HEAD | Select-Object -First 1).Trim()
    if ($headChanged.status -ne 'failed' -or $headChanged.commit -cne $sha2 -or $headChanged.endCommit -cne $sha3) {
        throw "Mid-run HEAD change summary wrong: $($headChanged | ConvertTo-Json -Compress)"
    }

    # Opt-in clean delivery mode (EXYZ_REQUIRE_CLEAN=1).
    $env:EXYZ_REQUIRE_CLEAN = '1'
    $cleanStrict = Invoke-IsolatedRun $gitRepo 'StrictClean' { }
    if ($cleanStrict.status -ne 'passed' -or $cleanStrict.dirty -ne $false -or $cleanStrict.endDirty -ne $false) {
        throw 'Clean delivery mode rejected clean repo'
    }

    foreach ($key in 'GIT_DIR', 'GIT_WORK_TREE', 'GIT_COMMON_DIR', 'GIT_INDEX_FILE') {
        Set-Item -LiteralPath "Env:$key" -Value "$root/alternate"
        $null = Invoke-IsolatedRun $gitRepo 'Override' { throw 'Action ran' } -ExpectError "*EXYZ_REQUIRE_CLEAN=1*$key*"
        Remove-Item -LiteralPath "Env:$key"
    }
    foreach ($flag in 'skip-worktree', 'assume-unchanged') {
        [void](Invoke-TestGit $gitRepo update-index "--$flag" -- tracked.txt)
        $null = Invoke-IsolatedRun $gitRepo 'Hidden' { throw 'Action ran' } -ExpectError "*EXYZ_REQUIRE_CLEAN=1*$flag*"
        [void](Invoke-TestGit $gitRepo update-index "--no-$flag" -- tracked.txt)
    }
    $null = Invoke-IsolatedRun $gitRepo 'HiddenAtEnd' {
        [void](Invoke-TestGit $gitRepo update-index --assume-unchanged -- tracked.txt)
    } -ExpectError '*EXYZ_REQUIRE_CLEAN=1*hidden index entries*during verification*'
    [void](Invoke-TestGit $gitRepo update-index --no-assume-unchanged -- tracked.txt)

    # Reject working-tree dirtied during verification.
    $strictMidDirty = Invoke-IsolatedRun $gitRepo 'StrictMidDirty' {
        [IO.File]::WriteAllText("$gitRepo/mid.txt", "mid`n")
    } -ExpectError '*EXYZ_REQUIRE_CLEAN=1*during verification*'
    if ($strictMidDirty.status -ne 'failed' -or $strictMidDirty.dirty -ne $false -or $strictMidDirty.endDirty -ne $true) {
        throw 'Clean delivery mode failed to reject mid-run dirtying'
    }
    [IO.File]::Delete("$gitRepo/mid.txt")

    $env:EXYZ_REQUIRE_CLEAN = $null

    # Move HEAD deterministically after status, while the first snapshot is still in progress.
    & {
        $gitExe = (Get-Command git -CommandType Application -TotalCount 1).Source
        function git {
            & $gitExe @args
            if ($args[2] -eq 'status') { & $gitExe -C $gitRepo update-ref HEAD $sha2 $sha3 }
        }
        $null = Invoke-IsolatedRun $gitRepo 'SnapshotRace' { throw 'Action ran' } -ExpectError '*HEAD changed during git snapshot*'
    }

    # The pool runner must reject a dirty checkout before touching any emulator.
    $poolTools = "$gitRepo/tools"
    [void][IO.Directory]::CreateDirectory("$poolTools/pool-restore")
    Copy-Item "$PSScriptRoot/verification.ps1" $poolTools
    Copy-Item "$PSScriptRoot/pool-restore/verify.ps1" "$poolTools/pool-restore"
    $env:EXYZ_REQUIRE_CLEAN = '1'
    try {
        & "$poolTools/pool-restore/verify.ps1" -Serial 'invalid' -ResultsDirectory "$root/pool"
        throw 'Pool accepted dirty checkout'
    } catch {
        if ($_.Exception.Message -notlike '*EXYZ_REQUIRE_CLEAN=1*dirty*') { throw }
    }
    $poolReport = Get-Content -LiteralPath (Get-ChildItem "$root/pool" -Filter summary.json -Recurse).FullName -Raw | ConvertFrom-Json
    if ($poolReport.status -ne 'failed' -or !$poolReport.dirty -or !$poolReport.endDirty -or
        $poolReport.commit -cne $sha2 -or $poolReport.endCommit -cne $sha2 -or !$poolReport.failedStage) {
        throw 'Pool failure lost revision or diagnostic evidence'
    }
    $env:EXYZ_REQUIRE_CLEAN = $null

    # Windows virtual working tree preflight tests: silent NUL must block compile before Gradle runs.
    if ($IsWindows) {
        $mountRoot = Join-Path $root 'virtual-mount'
        $mountedRepo = Join-Path $mountRoot 'checkout'
        [void][IO.Directory]::CreateDirectory($mountedRepo)
        [void](Invoke-TestGit $mountedRepo init -q --template= --initial-branch=main)
        [IO.File]::WriteAllText("$mountedRepo/gradlew.bat", "@echo off`r`necho ran>>gradle-runs.log`r`necho BUILD SUCCESSFUL`r`n")
        [IO.File]::WriteAllText("$mountedRepo/.gitignore", "gradle-runs.log`n")
        [IO.File]::WriteAllBytes("$mountedRepo/Example.kt", [Text.Encoding]::UTF8.GetBytes("class Example`0tail"))
        [void](Invoke-TestGit $mountedRepo add -- .gitignore gradlew.bat Example.kt)
        [void](Invoke-TestGit $mountedRepo commit -qm 'with nul')

        # Mounted checkout via OVNFS_MOUNT: silent NUL must prevent Gradle from running.
        $env:OVNFS_MOUNT = $mountRoot
        $nulBlocked = Invoke-IsolatedRun $mountedRepo 'MountedCompileNul' {
            Invoke-Gradle :app:compileDebugAndroidTestKotlin
        } -ExpectError '*Source integrity failed*'
        if ($nulBlocked.status -ne 'failed' -or (Test-Path -LiteralPath "$mountedRepo/gradle-runs.log")) {
            throw "Silent NUL did not prevent compile on mounted checkout: $($nulBlocked | ConvertTo-Json -Compress)"
        }

        # Valid sources pass preflight once per invocation across multiple Invoke-Gradle calls.
        [IO.File]::WriteAllText("$mountedRepo/Example.kt", "class Example`n")
        $onceRun = Invoke-IsolatedRun $mountedRepo 'MountedCompileOnce' {
            Invoke-Gradle :app:firstTask
            # Inject NUL after first Gradle call; same invocation must not re-run preflight.
            [IO.File]::WriteAllBytes("$mountedRepo/Example.kt", [Text.Encoding]::UTF8.GetBytes("class Example`0after"))
            Invoke-Gradle :app:secondTask
        }
        $gradleCalls = @(Get-Content -LiteralPath "$mountedRepo/gradle-runs.log")
        if ($onceRun.status -ne 'passed' -or $gradleCalls.Count -ne 2) {
            throw "Expected one preflight across two Invoke-Gradle calls (runs=$($gradleCalls.Count))"
        }

        # Pool uses the shared build helper directly and may start from a different directory.
        $null = Invoke-IsolatedRun $mountedRepo 'MountedCompileFreshNul' {
            Push-Location $root
            try {
                Invoke-VerificationBuild -Task 'restore-Guest' -Repo $mountedRepo -Timings $summary.stageMs -Action {
                    throw 'Build ran with silent NUL'
                }
            } finally { Pop-Location }
        } -ExpectError '*Source integrity failed*'
        if (@(Get-Content -LiteralPath "$mountedRepo/gradle-runs.log").Count -ne 2) {
            throw 'Fresh invocation did not re-run virtual-tree preflight before compile'
        }
        $env:OVNFS_MOUNT = $null

        # Simulate the daemon's configured mount with no environment override.
        $fakeBin = Join-Path $root 'fake-ovnfs-bin'
        [void][IO.Directory]::CreateDirectory($fakeBin)
        $json = @{ mount = $mountRoot } | ConvertTo-Json -Compress
        [IO.File]::WriteAllText("$fakeBin/ovnfs.cmd", "@echo off`r`necho $json`r`n")
        $env:PATH = "$fakeBin;$savedPath"
        if (!(Test-WindowsVirtualWorkingTree $mountedRepo) -or (Test-WindowsVirtualWorkingTree "${mountRoot}-other")) {
            throw 'ovnfs status mount root detection failed'
        }
    }

    Write-Host 'Verification scheduling, git evidence, clean mode and preflight passed.'
} finally {
    $env:EXYZ_REQUIRE_CLEAN = $savedRequireClean
    $env:OVNFS_MOUNT = $savedOvnfsMount
    $env:PATH = $savedPath
    $env:GIT_CONFIG_NOSYSTEM = $env:GIT_CONFIG_GLOBAL = $null
    foreach ($item in $savedGit) { Set-Item -LiteralPath "Env:$($item.Name)" -Value $item.Value }
    Exit-VerificationLock $held
    Exit-VerificationLock $repoLock
    if ($job) { Remove-Job $job -Force }
    if ($lockJob) { Remove-Job $lockJob -Force }
    if (Test-Path $root) { Remove-Item -LiteralPath $root -Force -Recurse }
}
