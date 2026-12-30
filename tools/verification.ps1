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

function Invoke-VerificationBuild([string]$Task, [scriptblock]$Action, [Collections.IDictionary]$Timings) {
    $slots = 1
    if ($env:EXYZ_BUILD_SLOTS -and
        (![int]::TryParse($env:EXYZ_BUILD_SLOTS, [ref]$slots) -or $slots -lt 1)) {
        throw 'EXYZ_BUILD_SLOTS must be a positive integer.'
    }
    $wait = [Diagnostics.Stopwatch]::StartNew()
    $buildLock = Enter-VerificationLock -Name build -Task $Task -Slots $slots
    try {
        if ($null -ne $Timings) { $Timings.buildWait = $wait.ElapsedMilliseconds }
        & $Action
    } finally { Exit-VerificationLock $buildLock }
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

function Invoke-VerificationRun([string]$Mode, [scriptblock]$Action) {
    $repo = Split-Path $PSScriptRoot
    $runDir = New-VerificationDirectory -Root $ResultsDirectory -Name $Mode
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $summary = [ordered]@{
        commit = git -C $repo rev-parse HEAD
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
    Push-Location $repo
    try {
        Initialize-VerificationEnvironment $repo
        $wait = [Diagnostics.Stopwatch]::StartNew()
        $locks.workspace = Enter-VerificationLock -Name (Get-WorkspaceLockName $repo) -Task $Mode
        $summary.stageMs.workspaceWait = $wait.ElapsedMilliseconds
        & $Action
        $summary.status = 'passed'
    } catch {
        $summary.error = $_.Exception.Message
        throw
    } finally {
        try { Exit-VerificationLock $locks.device } finally { Exit-VerificationLock $locks.workspace }
        Pop-Location
        $summary.durationMs = $timer.ElapsedMilliseconds
        $summary | ConvertTo-Json | Set-Content -LiteralPath "$runDir/summary.json"
    }
}
