# Shared by the targeted runner and the Windows process-recovery fixture.
function Initialize-VerificationEnvironment([string]$Repo) {
    if ($IsWindows -and (!$env:ANDROID_HOME -or !$env:JAVA_HOME)) {
        $common = git -C $Repo rev-parse --path-format=absolute --git-common-dir
        if ($LASTEXITCODE) { throw 'Cannot locate the main checkout.' }
        $envScript = Join-Path (Split-Path $common) '.tools/env.ps1'
        if (Test-Path -LiteralPath $envScript -PathType Leaf) { . $envScript }
    }
}

function New-VerificationDirectory([string]$Root, [string]$Name) {
    if (!$Root) { $Root = Join-Path $PSScriptRoot '../build/reports/verification' }
    $stamp = [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fffffff')
    $path = Join-Path $Root "$stamp-$PID-$Name"
    $dir = New-Item -ItemType Directory -Path $path -ErrorAction Stop
    Write-Host "Verification results: $($dir.FullName)"
    $dir.FullName
}

function Get-WorkspaceLockName([string]$Repo) {
    $path = [IO.Path]::GetFullPath($Repo)
    if ($IsWindows) { $path = $path.ToLowerInvariant() }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $key = $sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($path))
        'workspace-' + [BitConverter]::ToString($key, 0, 12).Replace('-', '')
    } finally { $sha.Dispose() }
}

function Enter-VerificationLock([string]$Name, [string]$Task, [int]$Slots = 1) {
    $wait = [Diagnostics.Stopwatch]::StartNew()
    $nextNotice = 0
    while ($true) {
        for ($i = 1; $i -le $Slots; $i++) {
            $mutex = [Threading.Mutex]::new($false, "Exyz.$Name.$i")
            $held = $false
            try {
                # Scan all build slots before waiting. Named mutexes are released on process exit.
                $timeout = if ($i -eq $Slots -and $nextNotice) { 1000 } else { 0 }
                try { $held = $mutex.WaitOne($timeout) }
                catch [Threading.AbandonedMutexException] { $held = $true }
                if ($held) {
                    Write-Host "[$PID $Task] acquired $Name slot $i after $($wait.ElapsedMilliseconds) ms"
                    return $mutex
                }
            } finally {
                if (!$held) { $mutex.Dispose() }
            }
        }
        if ($wait.Elapsed.TotalSeconds -ge $nextNotice) {
            Write-Host "[$PID $Task] waiting for $Name ($([int]$wait.Elapsed.TotalSeconds) s)"
            $nextNotice += 30
        }
    }
}

function Exit-VerificationLock($Mutex) {
    if ($Mutex) {
        try { $Mutex.ReleaseMutex() } finally { $Mutex.Dispose() }
    }
}

function Invoke-VerificationBuild([string]$Task, [scriptblock]$Action, [Collections.IDictionary]$Timings,
                                  [string]$Repo = $PWD.ProviderPath) {
    $slots = 1
    if ($env:EXYZ_BUILD_SLOTS -and
        (![int]::TryParse($env:EXYZ_BUILD_SLOTS, [ref]$slots) -or $slots -lt 1)) {
        throw 'EXYZ_BUILD_SLOTS must be a positive integer.'
    }
    $wait = [Diagnostics.Stopwatch]::StartNew()
    $buildLock = Enter-VerificationLock -Name build -Task $Task -Slots $slots
    try {
        if ($null -ne $Timings) { $Timings.buildWait = $wait.ElapsedMilliseconds }
        if (($null -eq $Timings -or !$Timings.Contains('sourceIntegrity')) -and (Test-WindowsVirtualWorkingTree $Repo)) {
            $check = [Diagnostics.Stopwatch]::StartNew()
            Push-Location -LiteralPath $Repo
            try { & "$PSScriptRoot/check-source-integrity.ps1" | Out-Host } finally { Pop-Location }
            if ($null -ne $Timings) { $Timings.sourceIntegrity = $check.ElapsedMilliseconds }
        }
        & $Action
    } finally { Exit-VerificationLock $buildLock }
}

function Get-VerificationGitState([string]$Repo, [bool]$RequireClean) {
    if ($RequireClean) {
        foreach ($key in 'GIT_DIR', 'GIT_WORK_TREE', 'GIT_COMMON_DIR', 'GIT_INDEX_FILE') {
            if (Test-Path "Env:$key") { throw "EXYZ_REQUIRE_CLEAN=1 rejected $key override." }
        }
    }
    $commit = git -C $Repo rev-parse --verify HEAD
    if ($LASTEXITCODE) { throw 'Cannot determine HEAD commit.' }
    $status = git -C $Repo status --porcelain=v1 --untracked-files=normal
    if ($LASTEXITCODE) { throw 'Cannot inspect working tree status.' }
    $mergePath = git -C $Repo rev-parse --path-format=absolute --git-path MERGE_HEAD
    if ($LASTEXITCODE) { throw 'Cannot resolve MERGE_HEAD path.' }
    $mergeHeads = @()
    if (Test-Path -LiteralPath $mergePath -PathType Leaf) {
        $mergeHeads = @(Get-Content -LiteralPath $mergePath)
    }
    $hidden = $false
    if ($RequireClean) {
        # -v prints S for skip-worktree and lowercase tags for assume-unchanged.
        $hidden = git -C $Repo ls-files -v | Select-String -CaseSensitive -Pattern '^[Sa-z] ' -Quiet
        if ($LASTEXITCODE) { throw 'Cannot inspect index flags.' }
    }
    $confirmed = git -C $Repo rev-parse --verify HEAD
    if ($LASTEXITCODE) { throw 'Cannot confirm HEAD commit.' }
    if ($confirmed -cne $commit) { throw "HEAD changed during git snapshot ($commit -> $confirmed)." }
    [pscustomobject]@{ commit = $commit; dirty = [bool]$status; mergeHeads = $mergeHeads; hidden = $hidden }
}

function New-VerificationEvidence {
    [ordered]@{
        commit = $null
        dirty = $null
        mergeHeads = @()
        endCommit = $null
        endDirty = $null
        failedTests = @()
    }
}

function Start-VerificationEvidence([string]$Repo, [Collections.IDictionary]$Summary, [bool]$RequireClean) {
    $state = Get-VerificationGitState $Repo $RequireClean
    $Summary.commit = $state.commit
    $Summary.dirty = $state.dirty
    $Summary.mergeHeads = $state.mergeHeads
    if ($RequireClean) {
        if ($state.hidden) { throw 'EXYZ_REQUIRE_CLEAN=1 rejected skip-worktree or assume-unchanged index entries.' }
        if ($state.mergeHeads.Count) { throw 'EXYZ_REQUIRE_CLEAN=1 rejected in-progress merge.' }
        if ($state.dirty) { throw 'EXYZ_REQUIRE_CLEAN=1 rejected dirty working tree.' }
    }
}

function Complete-VerificationEvidence([string]$Repo, [Collections.IDictionary]$Summary, [bool]$RequireClean) {
    $state = Get-VerificationGitState $Repo $RequireClean
    $Summary.endCommit = $state.commit
    $Summary.endDirty = $state.dirty
    if ($Summary.endCommit -cne $Summary.commit) {
        throw "HEAD changed during verification ($($Summary.commit) -> $($Summary.endCommit))."
    }
    if ($RequireClean -and ($state.dirty -or $state.mergeHeads.Count -or $state.hidden)) {
        throw 'EXYZ_REQUIRE_CLEAN=1 rejected dirty working tree, merge or hidden index entries during verification.'
    }
}

function Format-FailedTest([string]$Class, [string]$Method) {
    $parts = foreach ($value in $Class, $Method) {
        if ($value.Length -gt 256) {
            $limit = if ([char]::IsHighSurrogate($value[255])) { 255 } else { 256 }
            $value = $value.Substring(0, $limit) + '…'
        }
        $value -replace '[\p{Cc}\p{Cf}\p{Zl}\p{Zp}#]', { '\u{0:x4}' -f [int][char]$_.Value }
    }
    $parts -join '#'
}

function Read-JvmResult([xml]$Report) {
    $suite = $Report.SelectSingleNode('/testsuite')
    if (!$suite) { throw 'Invalid JUnit XML report: missing testsuite.' }
    $passed = [Collections.Generic.List[string]]::new()
    foreach ($test in $Report.SelectNodes('//testcase[not(skipped or failure or error)]')) {
        $class = $test.GetAttribute('classname')
        if ($class) { $passed.Add($class) }
    }
    $failedTests = [Collections.Generic.List[string]]::new()
    foreach ($test in $Report.SelectNodes('//testcase[failure or error]')) {
        $class = $test.GetAttribute('classname')
        if (!$class) { $class = $suite.GetAttribute('name') }
        $name = $test.GetAttribute('name')
        if ($class -and $name) { $failedTests.Add((Format-FailedTest $class $name)) }
    }
    [pscustomobject]@{
        passed = $passed.ToArray()
        skipped = [int]$suite.GetAttribute('skipped')
        failed = [int]$suite.GetAttribute('failures') + [int]$suite.GetAttribute('errors')
        failedTests = $failedTests.ToArray()
    }
}

function Test-WindowsVirtualWorkingTree([string]$Repo) {
    if (!$IsWindows) { return $false }
    $mount = $env:OVNFS_MOUNT
    if (!$mount) {
        if (!(Get-Command ovnfs -ErrorAction SilentlyContinue)) { return $false }
        $status = ovnfs status --json 2>$null
        if ($LASTEXITCODE) { return $false }
        $mount = ($status | ConvertFrom-Json).mount
    }
    if (!$mount) { return $false }
    if ($mount -match '^[A-Za-z]:$') { $mount += '\' }
    $root = [IO.Path]::GetFullPath($mount).TrimEnd('\') + '\'
    $path = [IO.Path]::GetFullPath($Repo).TrimEnd('\') + '\'
    $path.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)
}

function Invoke-Gradle {
    $gradleArgs = $args
    Invoke-VerificationBuild -Task $summary.mode -Timings $summary.stageMs -Action {
        $wrapper = if ($IsWindows) { './gradlew.bat' } else { 'bash' }
        $prefix = @(if (!$IsWindows) { './gradlew' }; '--console=plain')
        $clock = [Diagnostics.Stopwatch]::StartNew()
        $terminal = $null
        try {
            & $wrapper @prefix @gradleArgs 2>&1 | ForEach-Object {
                if ($_ -match '^BUILD (SUCCESSFUL|FAILED)') { $terminal = $clock.ElapsedMilliseconds }
                $_
            } | Tee-Object -LiteralPath "$runDir/gradle.log" | Out-Host
            if ($LASTEXITCODE) { throw "Gradle failed ($LASTEXITCODE)" }
        } finally {
            $elapsed = $clock.ElapsedMilliseconds
            $summary.stageMs.gradle = $terminal ?? $elapsed
            if ($null -ne $terminal) { $summary.stageMs.gradleExit = $elapsed - $terminal }
        }
    }
}

function Invoke-VerificationRun([string]$Mode, [scriptblock]$Action, [string]$Repo = (Split-Path $PSScriptRoot)) {
    $resultsRoot = Get-Variable -Name ResultsDirectory -ValueOnly -ErrorAction SilentlyContinue
    $runDir = New-VerificationDirectory -Root $resultsRoot -Name $Mode
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $summary = (New-VerificationEvidence) + [ordered]@{
        mode = $Mode
        status = 'failed'
        device = $null
        passed = 0
        failed = 0
        skipped = 0
        classes = @()
        stageMs = [ordered]@{}
    }
    $locks = @{ workspace = $null; device = $null }
    Push-Location -LiteralPath $Repo
    try {
        $requireClean = $env:EXYZ_REQUIRE_CLEAN -eq '1'
        $wait = [Diagnostics.Stopwatch]::StartNew()
        $locks.workspace = Enter-VerificationLock -Name (Get-WorkspaceLockName $Repo) -Task $Mode
        $summary.stageMs.workspaceWait = $wait.ElapsedMilliseconds

        Start-VerificationEvidence $Repo $summary $requireClean
        Initialize-VerificationEnvironment $Repo
        & $Action
        Complete-VerificationEvidence $Repo $summary $requireClean
        $summary.status = 'passed'
    } catch {
        $summary.error = $_.Exception.Message
        if ($summary.commit -and !$summary.endCommit) {
            try { Complete-VerificationEvidence $Repo $summary $requireClean }
            catch { Write-Warning $_.Exception.Message -WarningAction Continue }
        }
        throw
    } finally {
        try { Exit-VerificationLock $locks.device } finally { Exit-VerificationLock $locks.workspace }
        Pop-Location
        $summary.durationMs = $timer.ElapsedMilliseconds
        $summary | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath "$runDir/summary.json"
    }
}
