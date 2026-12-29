#Requires -Version 7.0
<#
.SYNOPSIS
Opt-in PoolReader rotation and process-death recovery check on an isolated API 35 x86_64 emulator.
Installs a separate debug package (net.exyz.app.poolrestore) without modifying app sources or net.exyz.app.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Serial,
    [ValidateSet('Guest', 'Changed', 'Eligible', 'Denied')][string]$Policy = 'Guest',
    [switch]$Offline
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($Serial -notmatch '^emulator-\d+$') {
    throw "Refusing non-emulator serial '$Serial'. Only isolated emulator-NNNN targets are allowed."
}

$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$envScript = Join-Path $repo '.tools\env.ps1'
if ((-not $env:ANDROID_HOME -or -not $env:JAVA_HOME) -and (Test-Path -LiteralPath $envScript)) {
    . $envScript
}

$pkg = 'net.exyz.app.poolrestore'
$activity = "$pkg/net.exyz.app.PoolRestoreActivity"
$tag = "PoolRestore$([guid]::NewGuid().ToString('N').Substring(0, 8))"
$adb = (Get-Command adb -ErrorAction Stop).Source
$gradlew = Join-Path $repo 'gradlew.bat'
$initScript = Join-Path $PSScriptRoot 'fixture.gradle'
$buildParent = $null
$buildDir = $null
$initialRotation = $null
$installed = $false
$taskId = $null
$leftApp = $false
$cachedNotice = 'Using cached filters from this device. Settings may be out of date.'

function Invoke-Adb {
    param(
        [Parameter(Mandatory)][string[]]$AdbArgs,
        [int[]]$OkExit = @(0)
    )
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & $adb -s $Serial @AdbArgs 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($OkExit -notcontains $code) {
        throw "adb -s $Serial $($AdbArgs -join ' ') failed (exit $code): $($out -join "`n")"
    }
    [pscustomobject]@{
        ExitCode = $code
        Text = (($out | ForEach-Object { "$_" }) -join "`n").Trim()
    }
}

function Invoke-Shell([string]$Command, [int[]]$OkExit = @(0)) {
    Invoke-Adb -AdbArgs @('shell', $Command) -OkExit $OkExit
}

function Wait-Until([scriptblock]$Condition, [int]$Seconds = 20, [string]$What = 'condition') {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $value = & $Condition
        if ($value) { return $value }
        Start-Sleep -Milliseconds 300
    }
    throw "Timed out after ${Seconds}s waiting for $What."
}

function Get-Ui {
    # exec-out streams XML directly; adb shell routes /dev/tty away from stdout.
    $raw = (Invoke-Adb -AdbArgs @('exec-out', 'uiautomator', 'dump', '/dev/tty') -OkExit @(0, 1)).Text
    $start = $raw.IndexOf('<hierarchy')
    $end = $raw.LastIndexOf('</hierarchy>')
    if ($start -lt 0 -or $end -lt $start) { return $null }
    try {
        [xml]$raw.Substring($start, ($end + '</hierarchy>'.Length) - $start)
    } catch {
        $null
    }
}

function Get-NodeLabel($Node) {
    $text = $Node.GetAttribute('text')
    if ($text) { return $text }
    $Node.GetAttribute('content-desc')
}

function Find-Node([xml]$Doc, [scriptblock]$Match) {
    foreach ($node in $Doc.SelectNodes('//node')) {
        if (& $Match $node) { return $node }
    }
    $null
}

function Tap-Bounds([string]$Bounds) {
    if ($Bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        throw "Unexpected bounds '$Bounds'."
    }
    $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
    $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    [void](Invoke-Shell "input tap $x $y")
}

function Get-ProbeLogs {
    $lines = (Invoke-Adb -AdbArgs @('logcat', '-d', '-v', 'threadtime', '-s', "${tag}:I")).Text -split "`r?`n"
    $pattern = '^\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+\s+(\d+)\s+\d+\s+I\s+' + [regex]::Escape($tag) + '\s*:\s*(.*)$'
    $entries = @()
    foreach ($line in $lines) {
        if ($line -match $pattern) {
            $entries += [pscustomobject]@{ Pid = $Matches[1]; Message = $Matches[2] }
        }
    }
    $entries
}

function Get-AppPid([int[]]$OkExit = @(0)) {
    (Invoke-Shell "pidof $pkg" -OkExit $OkExit).Text
}

function Get-TopActivity {
    (Invoke-Shell 'dumpsys activity activities' -OkExit @(0, 1)).Text -split "`r?`n" |
        Where-Object { $_ -match 'topResumedActivity' } |
        Select-Object -First 1
}

function Test-TaskResumed([string]$ExpectedTask) {
    $top = Get-TopActivity
    $top -and $top -match ([regex]::Escape($activity) + "\s+t$ExpectedTask\}")
}

function Get-Rotation {
    $text = (Invoke-Shell 'dumpsys window').Text
    if ($text -match 'mCurrentRotation=(ROTATION_\d+)') { return $Matches[1] }
    ''
}

function Restore-Rotation([string]$Mode) {
    if ($Mode -notmatch '^(free|lock [0-3])$') {
        throw "Unexpected initial rotation mode '$Mode'."
    }
    [void](Invoke-Shell "wm user-rotation $Mode")
    $actual = (Invoke-Shell 'wm user-rotation').Text
    if ($actual -ne $Mode) {
        throw "Failed to restore rotation '$Mode' (got '$actual')."
    }
}

function Wait-ReaderPage([int]$Page, [switch]$Pending, [string]$ExpectedRotation, [switch]$Cached) {
    $label = if ($Pending) { 'Loading artwork' } else { "Post #$Page" }
    $counter = "$Page / 100"
    Wait-Until -Seconds 20 -What "$label at $counter" -Condition {
        $doc = Get-Ui
        if (-not $doc) { return $null }
        if ($ExpectedRotation -and $doc.DocumentElement.GetAttribute('rotation') -ne $ExpectedRotation) { return $null }
        $hasLabel = Find-Node $doc { param($n) $n.GetAttribute('text') -eq $label -or $n.GetAttribute('content-desc') -eq $label }
        $hasCounter = Find-Node $doc { param($n) $n.GetAttribute('text') -eq $counter -or $n.GetAttribute('content-desc') -eq $counter }
        if ($Cached.IsPresent -ne [bool](Find-Node $doc { param($n) (Get-NodeLabel $n) -eq $cachedNotice })) { return $null }
        if ($hasLabel -and $hasCounter) { $doc } else { $null }
    }
}

function Wait-BlockedPage([string]$Reason) {
    Wait-Until -What $Reason -Condition {
        $doc = Get-Ui
        if (!$doc) { return $null }
        if (Find-Node $doc { param($n) (Get-NodeLabel $n) -in @('Post #12', $cachedNotice) }) { return $null }
        if (Find-Node $doc { param($n) (Get-NodeLabel $n) -eq $Reason }) { $doc }
    }
}

function Get-RoomRow([string]$ProcessId) {
    $prefix = "task=$taskId Room="
    $entry = Get-ProbeLogs | Where-Object { $_.Pid -eq $ProcessId -and $_.Message.StartsWith($prefix) } | Select-Object -Last 1
    if ($entry) { $entry.Message.Substring($prefix.Length) }
}

# Trigger a fresh Room and DataStore read after each UI assertion without starting another Activity.
function Get-Snapshot([string]$ProcessId, [int]$Index, [string]$Expected) {
    [void](Invoke-Shell 'input keyevent KEYCODE_F1')
    $prefix = "snapshot=$Index task=$taskId "
    $entry = Wait-Until -Seconds 10 -What $prefix -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $ProcessId -and $_.Message.StartsWith($prefix) } | Select-Object -First 1
    }
    Write-Host "PID $ProcessId $($entry.Message)"
    if ((Get-AppPid) -ne $ProcessId -or !(Test-TaskResumed $taskId)) { throw 'PID or task changed during probe.' }
    $expectedPrefix = "${prefix}${Expected} Room="
    if (!$entry.Message.StartsWith($expectedPrefix)) { throw "Expected $expectedPrefix" }
    $entry.Message.Substring($expectedPrefix.Length)
}

try {
    # Validate target is an isolated, unlocked, signed-out API 35 x86_64 English emulator.
    if ((Invoke-Adb -AdbArgs @('get-state')).Text -ne 'device') {
        throw "Device '$Serial' is not in 'device' state."
    }
    $avd = ((Invoke-Adb -AdbArgs @('emu', 'avd', 'name')).Text -split "`r?`n" | Select-Object -First 1).Trim()
    if (-not $avd) { throw "Device '$Serial' did not report an AVD name." }

    $qemu = (Invoke-Shell 'getprop ro.kernel.qemu').Text
    $bootQemu = (Invoke-Shell 'getprop ro.boot.qemu').Text
    if ($qemu -ne '1' -or $bootQemu -ne '1') {
        throw "Refusing device '$Serial': not a QEMU emulator (ro.kernel.qemu=$qemu, ro.boot.qemu=$bootQemu)."
    }

    $sdk = (Invoke-Shell 'getprop ro.build.version.sdk').Text
    $abi = (Invoke-Shell 'getprop ro.product.cpu.abi').Text
    $locale = (Invoke-Shell 'getprop persist.sys.locale').Text
    if (-not $locale) { $locale = (Invoke-Shell 'getprop ro.product.locale').Text }
    if ($sdk -ne '35' -or $abi -ne 'x86_64' -or $locale -notmatch '^en([-_]|$)') {
        throw "Refusing '$Serial': expected API 35 x86_64 English AVD, got sdk=$sdk abi=$abi locale=$locale."
    }
    if ((Invoke-Shell 'getprop sys.boot_completed').Text -ne '1') {
        throw "Device '$Serial' has not finished booting."
    }

    $accounts = (Invoke-Shell 'dumpsys account').Text
    if ($accounts -notmatch '(?m)^\s*Accounts:\s*0\s*$') {
        throw "Refusing '$Serial': expected 0 signed-in accounts."
    }
    $users = @((Invoke-Shell 'pm list users').Text -split "`r?`n" | Where-Object { $_ -match 'UserInfo\{' })
    if ($users.Count -ne 1) {
        throw "Refusing '$Serial': expected 1 Android user, found $($users.Count)."
    }
    $window = (Invoke-Shell 'dumpsys window').Text
    if ($window -match 'mDreamingLockscreen=true|mShowingLockscreen=true') {
        throw "Refusing '$Serial': screen appears locked."
    }

    $existingPkg = @((Invoke-Shell "pm list packages -u --user 0 $pkg" -OkExit @(0, 1)).Text -split "`r?`n" | Where-Object { $_ -eq "package:$pkg" })
    if ($existingPkg.Count -gt 0) {
        throw "Refusing '$Serial': package '$pkg' already exists; will not overwrite it."
    }

    $initialRotation = (Invoke-Shell 'wm user-rotation').Text
    if ($initialRotation -notmatch '^(free|lock [0-3])$') {
        throw "Unrecognized initial wm user-rotation value '$initialRotation'."
    }

    $sha = (git -C $repo rev-parse HEAD).Trim()
    # Keep buildDir on the repo drive (ignored by **/build/) so KSP can relativize paths on Windows.
    $buildParent = Join-Path $PSScriptRoot 'build'
    $buildDir = Join-Path $buildParent ([guid]::NewGuid().ToString('N'))

    Write-Host "Building $pkg into $buildDir (SHA $sha)..."
    $gradleArgs = @('--console=plain', '-I', $initScript, "-PpoolRestoreBuild=$buildDir", '-PrustAbis=x86_64', '-PrustProfile=debug', ':app:assembleDebug')
    if ($Offline) { $gradleArgs = @('--offline') + $gradleArgs }
    & $gradlew @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed (exit $LASTEXITCODE)." }

    $apk = Join-Path $buildDir 'outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk)) { throw "Built APK not found at $apk." }

    [void](Invoke-Adb -AdbArgs @('install', '--no-incremental', $apk))
    $installed = $true

    [void](Invoke-Shell "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $activity --es probe $tag --es policy $($Policy.ToLowerInvariant())")
    $leftApp = $true

    # 1. Cold start on Post #11.
    $u11 = Wait-ReaderPage -Page 11
    $pidA = Get-AppPid
    $top = Get-TopActivity
    if ($top -notmatch ([regex]::Escape($activity) + '\s+t(\d+)\}')) {
        throw "Expected $activity resumed after cold start, got '$top'."
    }
    $taskId = $Matches[1]

    $create1 = Wait-Until -Seconds 10 -What 'initial create log' -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $pidA -and $_.Message -like 'create *' } | Select-Object -First 1
    }
    $expectedCreate1 = "create task=$taskId saved=false cache=absent priorRoom=null"
    if ($create1.Message -ne $expectedCreate1) {
        throw "Unexpected initial create log: '$($create1.Message)' (expected '$expectedCreate1')."
    }
    $room11 = Wait-Until -Seconds 10 -What 'initial Room write for post 11' -Condition {
        $r = Get-RoomRow $pidA
        if ($r -and $r -match 'lastPostId=11, lastPageIndex=10,') { $r } else { $null }
    }

    # 2. Advance to Post #12 and verify durable Room row.
    $nextBtn = Find-Node $u11 { param($n) $n.GetAttribute('text') -eq 'Next' -or $n.GetAttribute('content-desc') -eq 'Next' }
    if (-not $nextBtn) { throw 'Could not find Next button on Post #11.' }
    Tap-Bounds $nextBtn.GetAttribute('bounds')

    $u12 = Wait-ReaderPage -Page 12
    $room12 = Wait-Until -Seconds 10 -What 'Room write for post 12' -Condition {
        $r = Get-RoomRow $pidA
        if ($r -and $r -match 'site=E621, poolId=42, lastPostId=12, lastPageIndex=11, totalPosts=100, completed=false, updatedAt=\d+') { $r } else { $null }
    }
    if ((Get-AppPid) -ne $pidA -or -not (Test-TaskResumed $taskId)) {
        throw 'PID or task changed when advancing to Post #12.'
    }

    # 3. Rotate 90 then 0 in place, checking Post #12, task and PID.
    $dims = @(($u12.SelectNodes('/hierarchy/node') | Select-Object -First 1).GetAttribute('bounds'))
    foreach ($orient in @('1', '0')) {
        $expectedRot = if ($orient -eq '1') { 'ROTATION_90' } else { 'ROTATION_0' }
        [void](Invoke-Shell "wm user-rotation lock $orient")
        [void](Wait-Until -Seconds 10 -What $expectedRot -Condition { (Get-Rotation) -eq $expectedRot })
        $u12 = Wait-ReaderPage -Page 12 -ExpectedRotation $orient
        $dims += ($u12.SelectNodes('/hierarchy/node') | Select-Object -First 1).GetAttribute('bounds')
        if ((Get-AppPid) -ne $pidA -or -not (Test-TaskResumed $taskId)) {
            throw "PID or task changed during rotation $expectedRot."
        }
    }
    Restore-Rotation $initialRotation

    # 4. Jump to pending Post #13 and verify held batch plus unchanged Room row for Post #12.
    $nextBtn = Find-Node $u12 { param($n) $n.GetAttribute('text') -eq 'Next' -or $n.GetAttribute('content-desc') -eq 'Next' }
    if (-not $nextBtn) { throw 'Could not find Next button on Post #12.' }
    Tap-Bounds $nextBtn.GetAttribute('bounds')

    [void](Wait-ReaderPage -Page 13 -Pending)
    $hold = Wait-Until -Seconds 10 -What 'held batch id:13,' -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $pidA -and $_.Message -like 'holding id:13,*' } | Select-Object -First 1
    }
    $guest = 'origin=GUEST_LOCAL filter=true full=true loading=false cache=absent calls=0'
    $initial = if ($Policy -eq 'Guest') { $guest } else { 'origin=REMOTE_CONFIRMED filter=true full=true loading=false cache=initial calls=1' }
    $preKillRow = Get-Snapshot $pidA 1 $initial
    if ($preKillRow -ne $room12 -or $preKillRow -notmatch 'site=E621, poolId=42, lastPostId=12, lastPageIndex=11, totalPosts=100, completed=false, updatedAt=(\d+)') {
        throw "Unexpected pre-kill Room row: '$preKillRow'."
    }
    $preKillUpdatedAt = $Matches[1]
    if ((Get-AppPid) -ne $pidA -or -not (Test-TaskResumed $taskId)) {
        throw 'PID or task changed while Post #13 was pending.'
    }

    # 5. Move Home, wait for saved state while PID A is alive, then kill process.
    $priorSaves = @(Get-ProbeLogs | Where-Object { $_.Pid -eq $pidA -and $_.Message -like "saved task=$taskId Room=*" }).Count
    [void](Invoke-Shell 'input keyevent KEYCODE_HOME')
    [void](Wait-Until -Seconds 10 -What 'task leaving foreground' -Condition { -not (Test-TaskResumed $taskId) })
    $saved = Wait-Until -Seconds 10 -What "saved task=$taskId log" -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $pidA -and $_.Message -like "saved task=$taskId Room=*" } | Select-Object -Skip $priorSaves -First 1
    }
    if ($saved.Message -ne "saved task=$taskId Room=$preKillRow") {
        throw "Room changed on save: '$($saved.Message)' (expected Room=$preKillRow)."
    }
    if ((Get-AppPid) -ne $pidA) { throw 'Process died before explicit am kill.' }
    if (Get-ProbeLogs | Where-Object { $_.Message -eq 'hold expired' }) {
        throw 'Pending page 13 hold expired before kill.'
    }

    [void](Invoke-Shell "am kill $pkg")
    [void](Wait-Until -Seconds 10 -What 'process death' -Condition {
        $killed = Invoke-Shell "pidof $pkg" -OkExit @(0, 1)
        $killed.ExitCode -eq 1 -and !$killed.Text
    })

    # 6. Verify task retention in Recents and tap the task card.
    [void](Invoke-Shell 'input keyevent KEYCODE_APP_SWITCH')
    $recentsDump = (Invoke-Shell 'dumpsys activity recents').Text
    if ($recentsDump -notmatch "#$taskId\b" -or $recentsDump -notmatch [regex]::Escape($activity)) {
        throw "Task #$taskId for $activity missing from Recents after kill."
    }
    $card = Wait-Until -Seconds 10 -What 'Exyz Pool Restore card in Recents' -Condition {
        $doc = Get-Ui
        if (-not $doc) { return $null }
        Find-Node $doc { param($n)
            $l = Get-NodeLabel $n
            $l -and $l -match 'Exyz Pool Restore'
        }
    }
    $stillDead = Invoke-Adb -AdbArgs @('shell', "pidof $pkg") -OkExit @(1)
    if ($stillDead.Text) { throw "Process restarted before tapping Recents card (PID '$($stillDead.Text)')." }

    Tap-Bounds $card.GetAttribute('bounds')
    [void](Wait-Until -Seconds 15 -What "task #$taskId resumed" -Condition { Test-TaskResumed $taskId })
    $pidB = Wait-Until -Seconds 10 -What 'new PID after resume' -Condition { Get-AppPid -OkExit @(0, 1) }
    if ($pidB -eq $pidA) { throw "Expected new PID after process death, still $pidA." }

    $reader = Wait-ReaderPage -Page 12 -Cached:($Policy -ne 'Guest')
    $create2 = Wait-Until -Seconds 10 -What 'restored create log' -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $pidB -and $_.Message -like 'create *' } | Select-Object -First 1
    }
    $priorCache = if ($Policy -eq 'Guest') { 'absent' } else { 'initial' }
    $expectedCreate2 = "create task=$taskId saved=true cache=$priorCache priorRoom=$preKillRow"
    if ($create2.Message -ne $expectedCreate2) {
        throw "Restored pre-composition state mismatch:`n  actual:   $($create2.Message)`n  expected: $expectedCreate2"
    }
    if ((Get-AppPid) -ne $pidB -or -not (Test-TaskResumed $taskId)) {
        throw 'PID or task changed after restoration settled.'
    }

    $restored = if ($Policy -eq 'Guest') { $guest } else { 'origin=CONFIRMED_CACHE filter=true full=false loading=false cache=initial calls=1' }
    $postRoom = Get-Snapshot $pidB 1 $restored
    if ($postRoom -ne $preKillRow) {
        throw "Redisplay changed progress: '$postRoom' (pre-kill '$preKillRow')."
    }
    $finalPage = 'Post #12 (12 / 100)'
    $finalRoom = $postRoom
    if ($Policy -ne 'Guest') {
        # 7. Recovery must start the second request on its own. Then overlap another event and Retry.
        [void](Invoke-Shell 'input keyevent KEYCODE_F2')
        [void](Wait-Until -Seconds 10 -What 'automatic settings revalidation' -Condition {
            Get-ProbeLogs | Where-Object { $_.Pid -eq $pidB -and $_.Message -eq "holding settings task=$taskId" }
        })
        [void](Invoke-Shell 'input keyevent KEYCODE_F3')
        [void](Wait-ReaderPage -Page 12 -Cached)
        $held = Get-Snapshot $pidB 2 'origin=CONFIRMED_CACHE filter=true full=false loading=true cache=initial calls=2'
        if ($held -ne $preKillRow) { throw 'Recovery changed progress while revalidating.' }
        [void](Invoke-Shell 'input keyevent KEYCODE_F4')
        if ($Policy -ne 'Denied') {
            if ($Policy -eq 'Changed') {
                $finalPage = 'No visible artwork here. It may be hidden by safe mode or filters.'
                $reader = Wait-BlockedPage $finalPage
                if (!(Find-Node $reader { param($n) (Get-NodeLabel $n) -eq '12 / 100' })) { throw 'Reader moved off page 12.' }
            } else {
                $reader = Wait-ReaderPage -Page 12
            }
            $confirmed = 'origin=REMOTE_CONFIRMED filter=true full=true loading=false cache=changed calls=2'
            $finalRoom = Get-Snapshot $pidB 3 $confirmed
        } else {
            $denied = Wait-BlockedPage 'Access denied. Check your permissions or connection.'
            $unknown = 'origin=UNKNOWN filter=false full=false loading=false cache=absent'
            if ((Get-Snapshot $pidB 3 "$unknown calls=2") -ne $preKillRow) { throw 'Denial changed progress.' }
            $retry = Find-Node $denied { param($n) (Get-NodeLabel $n) -eq 'Retry' }
            if (!$retry) { throw 'Missing retry after denial.' }
            Tap-Bounds $retry.GetAttribute('bounds')
            $finalPage = 'Cannot reach the site. Check your connection and try again.'
            [void](Wait-BlockedPage $finalPage)
            $finalRoom = Get-Snapshot $pidB 4 "$unknown calls=3"
        }
        if ($finalRoom -ne $preKillRow) { throw 'Policy change altered pre-kill progress.' }
    }

    # 8. An explicit backward turn must still settle and replace the saved position.
    $afterTurn = $null
    if ($Policy -ne 'Denied') {
        $previous = Find-Node $reader { param($n) (Get-NodeLabel $n) -eq 'Previous' }
        if (!$previous) { throw 'Missing Previous on the restored page.' }
        Tap-Bounds $previous.GetAttribute('bounds')
        [void](Wait-ReaderPage -Page 11)
        $afterTurn = if ($Policy -eq 'Guest') { Get-Snapshot $pidB 2 $guest } else { Get-Snapshot $pidB 4 $confirmed }
        if ($afterTurn -notmatch 'site=E621, poolId=42, lastPostId=11, lastPageIndex=10, totalPosts=100, completed=false, updatedAt=(\d+)' -or
            [long]$Matches[1] -le [long]$preKillUpdatedAt) {
            throw "Expected a new settlement on Post #11, got '$afterTurn'."
        }
    }
    [pscustomobject]@{
        Status = 'PASSED'
        Commit = $sha
        Device = "API $sdk $abi $locale ($avd)"
        Package = $pkg
        TaskId = $taskId
        Pids = "$pidA -> absent(exit 1) -> $pidB"
        RotationBounds = ($dims -join ' -> ')
        RotationRestored = $initialRotation
        PendingHold = $hold.Message
        PreKillRoom = $preKillRow
        PreKillUpdatedAt = $preKillUpdatedAt
        PreCompositionCreate = $create2.Message
        Policy = $Policy
        RestoredRoom = $postRoom
        FinalRoom = $finalRoom
        FinalPage = $finalPage
        AfterPrevious = $afterTurn
    } | Format-List
} finally {
    if ($initialRotation) {
        try {
            Restore-Rotation $initialRotation
        } catch {
            Write-Warning "Failed to restore rotation '$initialRotation': $_"
        }
    }
    if ($leftApp) {
        try { [void](Invoke-Shell 'input keyevent KEYCODE_HOME' -OkExit @(0, 1)) } catch {}
    }
    if ($installed) {
        try {
            [void](Invoke-Shell "am force-stop $pkg" -OkExit @(0, 1))
            [void](Invoke-Shell "run-as $pkg rm -f files/post.png databases/pool-restore.db databases/pool-restore.db-shm databases/pool-restore.db-wal databases/pool-restore.db-journal databases/pool-restore.db.lck" -OkExit @(0, 1))
            [void](Invoke-Adb -AdbArgs @('uninstall', $pkg))
            $remPkg = @((Invoke-Shell "pm list packages -u --user 0 $pkg" -OkExit @(0, 1)).Text -split "`r?`n" | Where-Object { $_ -eq "package:$pkg" })
            $remRecents = (Invoke-Shell 'dumpsys activity recents' -OkExit @(0, 1)).Text
            if ($remPkg.Count -gt 0 -or $remRecents -match [regex]::Escape($pkg)) {
                Write-Warning "Cleanup check found remnants for $pkg."
            }
        } catch {
            Write-Warning "Failed to clean up ${pkg}: $_"
        }
    }
    if ($buildDir -and (Test-Path -LiteralPath $buildDir)) {
        Remove-Item -LiteralPath $buildDir -Recurse -Force -ErrorAction SilentlyContinue
    }
    if ($buildParent -and (Test-Path -LiteralPath $buildParent) -and -not (Get-ChildItem -LiteralPath $buildParent -Force)) {
        Remove-Item -LiteralPath $buildParent -Force -ErrorAction SilentlyContinue
    }
}
