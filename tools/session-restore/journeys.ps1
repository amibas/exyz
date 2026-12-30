# Dot-sourced by pool-restore/verify.ps1 after the isolated APK is installed.
function Wait-Frame([string]$Name, [string]$XPath) {
    $frame = Wait-Until -What "$case $Name" -Condition {
        $expectedPid = if ($pidB) { $pidB } else { $pidA }
        if ($expectedPid -and (Get-AppPid -OkExit @(0,1)) -ne $expectedPid) {
            throw "Fixture process $expectedPid exited while waiting for $case $Name."
        }
        $doc = Get-Ui
        if ($doc -and $doc.SelectSingleNode($XPath) -and !$doc.SelectSingleNode("//node[not(@package='$pkg')]")) { $doc }
    }
    $frame.Save((Join-Path $caseDir "$Name.xml"))
    $frame
}

function Click-Label([string]$Label) {
    $target = Wait-Until -What "control $Label" -Condition {
        $doc = Get-Ui
        if ($doc) { $doc.SelectSingleNode("//node[@package='$pkg' and (@text='$Label' or @content-desc='$Label')]") }
    }
    Tap-Bounds $target.GetAttribute('bounds')
}

function Wait-Log([string]$ProcessId, [string]$Prefix, [int]$Skip = 0) {
    Wait-Until -What "$ProcessId $Prefix" -Condition {
        Get-ProbeLogs | Where-Object { $_.Pid -eq $ProcessId -and $_.Message.StartsWith($Prefix) } |
            Select-Object -Skip $Skip -First 1
    }
}

function Sample-Room([string]$ProcessId, [int]$Index) {
    $prefix = "snapshot=$Index task=$taskId room="
    $previous = @(Get-ProbeLogs | Where-Object { $_.Pid -eq $ProcessId -and $_.Message.StartsWith($prefix) }).Count
    [void](Invoke-Shell 'input keyevent KEYCODE_F1')
    $line = Wait-Log $ProcessId $prefix $previous
    if ((Get-AppPid) -ne $ProcessId -or !(Test-TaskResumed $taskId)) { throw 'Unexpected process or task during Room read.' }
    $line.Message.Substring($prefix.Length)
}

function Swipe-Frame([xml]$Frame, [switch]$Horizontal) {
    $node = if ($Horizontal) { $Frame.SelectSingleNode("//node[@text='Select']") } else { $Frame.SelectSingleNode('/hierarchy/node') }
    if ($node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Missing swipe bounds.' }
    $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    $width = [int]$Matches[3]; $bottom = [int]$Matches[4]
    if ($Horizontal) {
        [void](Invoke-Shell "input swipe $width $y 30 $y 400")
    } else {
        $x = [int]($width * 0.5); $start = [int]($bottom * 0.78); $end = [int]($bottom * 0.36)
        [void](Invoke-Shell "input swipe $x $start $x $end 460")
    }
}

function Visible-Posts([xml]$Frame) {
    foreach ($node in $Frame.SelectNodes("//node[starts-with(@content-desc,'Post #')]")) {
        "$($node.GetAttribute('content-desc')) $($node.GetAttribute('bounds'))"
    }
}

$cases = if ($GalleryScenario -eq 'All') {
    'Completed','Pending','Search','Draft','SearchPage','MissingPage','MissingAnchor','Continuous','Folder','DeletedFolder','Artist','DeletedArtist','Temporary','DeleteDialog','SearchDetail'
} else { $GalleryScenario }
$failed = @()
foreach ($case in $cases) {
    $caseDir = New-Item -ItemType Directory -Path (Join-Path $runDir $case)
    $tag = "Journey$([guid]::NewGuid().ToString('N').Substring(0, 8))"
    $pidA = $pidB = $taskId = $lastUi = $lastRoom = $null
    $result = [ordered]@{ scenario = $case; status = 'failed' }
    try {
        Start-Stage "$case.start"
        if ((Invoke-Shell "pm clear $pkg").Text -ne 'Success') { throw 'Unable to reset isolated fixture.' }
        [void](Invoke-Shell "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $activity --es probe $tag --es scenario $($case.ToLowerInvariant())")
        $leftApp = $true
        $pidA = Get-AppPid
        $top = Get-TopActivity
        if ($top -notmatch ([regex]::Escape($activity) + '\s+t(\d+)\}')) { throw "Missing task for $activity" }
        $taskId = $Matches[1]
        $result.taskId = $taskId
        $result.pidBefore = $pidA
        [void](Wait-Log $pidA "create task=$taskId saved=false room=")
        $grid = "//node[@content-desc='Post #103']"
        $detail = "//node[@text='#103']"
        $frame = Wait-Frame initial $grid
        $afterSelector = $detail
        $dialog = $case -in 'Temporary','DeleteDialog'
        Start-Stage "$case.prepare"
        switch ($case) {
            'Pending' {
                [void](Invoke-Shell 'input keyevent KEYCODE_F3')
                [void](Wait-Log $pidA 'holding post=999')
                $afterSelector = "//node[@text='#999']"
            }
            'SearchDetail' {
                Click-Label 'Post #103'
                $opened = Wait-Frame opened $detail
                if (!$opened.SelectSingleNode("//node[@text='Next artwork']")) { Swipe-Frame $opened }
                $navigation = Wait-Frame neighborsBefore "//node[@text='Next artwork']"
                $next = $navigation.SelectSingleNode("//node[@text='Next artwork']")
                if ($next.SelectSingleNode("ancestor-or-self::node[@enabled='false']")) { throw 'Search opening did not retain its next Post.' }
            }
            'Completed' {
                Click-Label 'Post #103'
                [void](Wait-Frame opened $detail)
                $result.opened = Sample-Room $pidA 1
                if ($result.opened -notmatch 'history=\[\(103,') { throw 'Deliberate opening did not record Post 103.' }
                [void](Invoke-Shell 'input keyevent KEYCODE_F2')
                [void](Wait-Log $pidA "create task=$taskId saved=true room=")
                [void](Wait-Frame recreated $detail)
            }
            { $_ -in 'Search','Continuous' } {
                Swipe-Frame $frame
                $afterSelector = "//node[starts-with(@content-desc,'Post #')]"
                $scrolled = Wait-Frame scrolled $afterSelector
                $result.anchorBefore = @(Visible-Posts $scrolled)
                if (!$result.anchorBefore.Count -or $result.anchorBefore[0] -eq @(Visible-Posts $frame)[0]) { throw 'No change of anchor after scroll.' }
            }
            { $_ -in 'SearchPage','MissingPage','MissingAnchor' } {
                Click-Label 'Next'
                $page = Wait-Frame page2 "//node[@content-desc='Post #203']"
                Swipe-Frame $page
                $scrolled = Wait-Frame scrolled "//node[starts-with(@content-desc,'Post #')]"
                $result.anchorBefore = @(Visible-Posts $scrolled)
                if (!$result.anchorBefore.Count -or $result.anchorBefore[0] -eq @(Visible-Posts $page)[0]) { throw 'No change of page-two anchor after scroll.' }
                if ($case -eq 'MissingAnchor' -and $result.anchorBefore[0] -notmatch 'Post #20[3-9]|Post #21[0-9]|Post #22[0-2]') { throw 'Fixture did not remove the saved anchor.' }
                $afterSelector = "//node[starts-with(@content-desc,'Post #')]"
            }
            'Draft' {
                $afterSelector = "//node[@class='android.widget.EditText']"
                $field = $frame.SelectSingleNode($afterSelector)
                Tap-Bounds $field.GetAttribute('bounds')
                [void](Invoke-Shell 'input keyevent KEYCODE_MOVE_END; input text draft')
                $draft = Wait-Frame edited "//node[contains(@text,'fixturedraft')]"
                $result.draftBefore = $draft.SelectSingleNode($afterSelector).GetAttribute('text')
            }
            { $_ -in 'Folder','DeletedFolder','Artist','DeletedArtist' } {
                $chip = if ($case -like '*Folder') { 'Ink' } else { 'alpha' }
                Click-Label $chip
                [void](Wait-Frame selected "//node[@content-desc='Post #103' and not(//node[@content-desc='Post #105'])]")
                Click-Label 'Post #103'
                [void](Wait-Frame opened $detail)
            }
            'Temporary' {
                Click-Label 'Ink'
                Click-Label 'Select'
                Click-Label 'Select all'
                Click-Label 'Move'
                [void](Wait-Frame move "//node[@text='Move to folder']")
                $afterSelector = $grid
            }
            'DeleteDialog' {
                Click-Label 'Ink'
                $actions = Wait-Frame actions "//node[@text='Rename']"
                Swipe-Frame $actions -Horizontal
                Click-Label 'Delete'
                [void](Wait-Frame confirm "//node[@text='Delete Bookmark Folder']")
                $afterSelector = $grid
            }
        }
        if ($case -in 'Search','Draft','SearchPage','MissingPage','MissingAnchor','Continuous') {
            [void](Invoke-Shell 'input keyevent KEYCODE_F4')
            [void](Wait-Log $pidA 'seeded recent=[sentinel, fixture]')
        }
        # Modal windows receive hardware keys. onSaveInstanceState also samples Room for them.
        if (!$dialog) { $result.preKillRoom = Sample-Room $pidA 1 }
        Start-Stage "$case.background"
        $prefix = "saved task=$taskId room="
        $alreadySaved = @(Get-ProbeLogs | Where-Object { $_.Pid -eq $pidA -and $_.Message.StartsWith($prefix) }).Count
        [void](Invoke-Shell 'input keyevent KEYCODE_HOME')
        [void](Wait-Until -What 'background task' -Condition { !(Test-TaskResumed $taskId) })
        $result.savedRoom = (Wait-Log $pidA $prefix $alreadySaved).Message.Substring($prefix.Length)
        if ($case -in 'Search','Draft','SearchPage','MissingPage','MissingAnchor','Continuous') {
            $result.savedStateBytes = [int](Wait-Log $pidA 'savedStateBytes=').Message.Substring('savedStateBytes='.Length)
            if ($result.savedStateBytes -le 0) { throw 'Missing saved-state size.' }
        }
        if ($dialog) { $result.preKillRoom = $result.savedRoom }
        if ((Get-AppPid) -ne $pidA) { throw 'Process died before explicit kill.' }
        Start-Stage "$case.kill"
        [void](Invoke-Shell "am kill $pkg")
        [void](Wait-Until -What 'absent process' -Condition {
            $process = Invoke-Shell "pidof $pkg" -OkExit @(0,1)
            $process.ExitCode -eq 1 -and !$process.Text
        })
        Start-Stage "$case.recents"
        [void](Invoke-Shell 'input keyevent KEYCODE_APP_SWITCH')
        $recents = (Invoke-Shell 'dumpsys activity recents').Text
        if ($recents -notmatch "#$taskId\b" -or $recents -notmatch [regex]::Escape($activity)) { throw 'Task missing from Recents.' }
        $card = Wait-Until -What 'fixture Recents card' -Condition {
            $doc = Get-Ui
            if ($doc) { Find-Node $doc { param($n) (Get-NodeLabel $n) -match 'Exyz Session Restore' } }
        }
        [void](Invoke-Shell "pidof $pkg" -OkExit @(1))
        Tap-Bounds $card.GetAttribute('bounds')
        Start-Stage "$case.restore"
        [void](Wait-Until -What 'same retained task' -Condition { Test-TaskResumed $taskId })
        $pidB = Get-AppPid
        if (!$pidB -or $pidB -eq $pidA) { throw 'PID did not change.' }
        $result.pidAfter = $pidB
        $prefix = "create task=$taskId saved=true room="
        $result.preCompositionRoom = (Wait-Log $pidB $prefix).Message.Substring($prefix.Length)
        if ($result.savedRoom -ne $result.preCompositionRoom) { throw 'Room changed between state save and process startup.' }
        if ($case -in 'DeletedFolder','DeletedArtist') {
            $expired = 'expired before composition room='
            $result.afterDeletion = (Wait-Log $pidB $expired).Message.Substring($expired.Length)
        }
        $afterFrame = Wait-Frame restored $afterSelector
        $result.afterRoom = Sample-Room $pidB 1
        $result.sameAfterRedisplay = ($result['afterDeletion'] ?? $result.preCompositionRoom) -eq $result.afterRoom
        if ($case -in 'Search','Draft','SearchPage','MissingPage','MissingAnchor','Continuous') {
            $expectedPage = if ($case -in 'SearchPage','MissingPage','MissingAnchor') { 2 } else { 1 }
            $result.coldRequest = (Wait-Log $pidB "request kind=search tags=fixture rating:s page=$expectedPage ").Message
            if (!$result.sameAfterRedisplay -or $result.afterRoom -notmatch 'recent=\[sentinel, fixture\]') { throw 'Restoration changed recent searches or Room.' }
            $requests = @(Get-ProbeLogs | Where-Object { $_.Pid -eq $pidB -and $_.Message.StartsWith('request kind=search tags=fixture') })
            if ($case -eq 'MissingPage') {
                [void](Wait-Log $pidB 'request kind=search tags=fixture rating:s page=1 ')
                $afterFrame = Wait-Frame fallback "//node[@content-desc='Post #103']"
            } elseif ($case -eq 'MissingAnchor') {
                $afterFrame = Wait-Frame fallback "//node[@content-desc='Post #223']"
            } elseif ($case -ne 'Draft') {
                $before = ($result.anchorBefore[0] -split ' \[')[0]
                $afterFrame = Wait-Frame anchored "//node[@content-desc='$before']"
            }
            if ($case -eq 'Continuous' -and $requests.Count -ne 1) { throw 'Continuous restoration chased another page.' }
            if ($case -ne 'Draft') {
                $result.anchorAfter = @(Visible-Posts $afterFrame)
                $expected = if ($case -eq 'MissingPage') { 'Post #103' } elseif ($case -eq 'MissingAnchor') { 'Post #223' } else { ($result.anchorBefore[0] -split ' \[')[0] }
                if (!$result.anchorAfter.Count -or !$result.anchorAfter[0].StartsWith("$expected ")) { throw "Expected anchor $expected; found $($result.anchorAfter[0])." }
            } else {
                $result.draftAfter = $afterFrame.SelectSingleNode($afterSelector).GetAttribute('text')
                if ($result.draftAfter -ne $result.draftBefore) { throw 'Draft changed on process recovery.' }
            }
        }
        if ($case -in 'Temporary','DeleteDialog') {
            $result.temporaryActions = @($afterFrame.SelectNodes("//node[@text='Select all' or @text='Move to folder' or @text='Delete Bookmark Folder']") | ForEach-Object { $_.GetAttribute('text') })
        }
        if ($case -eq 'SearchDetail') {
            if (!$result.sameAfterRedisplay) { throw 'Cold detail restoration changed Room.' }
            $result.coldRequest = (Wait-Log $pidB 'request kind=post tags= page=1 id=103').Message
            if (!$afterFrame.SelectSingleNode("//node[@text='Next artwork']")) { Swipe-Frame $afterFrame }
            $navigation = Wait-Frame neighborsAfter "//node[@text='Next artwork']"
            foreach ($direction in 'Previous','Next') {
                $button = $navigation.SelectSingleNode("//node[@text='$direction artwork']")
                $result["${direction}Enabled"] = !$button.SelectSingleNode("ancestor-or-self::node[@enabled='false']")
                if ($result["${direction}Enabled"]) { throw 'Cold Search detail borrowed an unrecoverable sequence.' }
            }
        }
        if ($case -in 'Completed','Pending') {
            $id = if ($case -eq 'Completed') { 103 } else { 999 }
            $result.coldRequest = (Wait-Log $pidB "request kind=post tags= page=1 id=$id").Message
            [void](Invoke-Shell 'input keyevent KEYCODE_BACK')
            [void](Wait-Frame returned $grid)
            Click-Label 'Post #103'
            [void](Wait-Frame reopened $detail)
            $result.deliberateRoom = Sample-Room $pidB 2
            if ($result.deliberateRoom -eq $result.afterRoom) { throw 'Deliberate reopen did not change history.' }
        }
        if ($case -in 'Folder','DeletedFolder','Artist','DeletedArtist') {
            if (!$afterFrame.SelectSingleNode("//node[@text='Next artwork']")) { Swipe-Frame $afterFrame }
            $navigation = Wait-Frame neighbors "//node[@text='Next artwork']"
            foreach ($direction in 'Previous','Next') {
                $button = $navigation.SelectSingleNode("//node[@text='$direction artwork']")
                $result["${direction}Enabled"] = !$button.SelectSingleNode("ancestor-or-self::node[@enabled='false']")
            }
            [void](Invoke-Shell 'input keyevent KEYCODE_BACK')
            $returned = Wait-Frame returned $(if ($case -eq 'DeletedArtist') { "//node[@content-desc='Post #105']" } else { $grid })
            $result.returned = @(Visible-Posts $returned)
            $result.afterBack = Sample-Room $pidB 2
        }
        $result.status = 'observed'
    } catch {
        $result.failedStage = $stage
        $result.error = $_.Exception.Message
        $failed += $case
        if ($lastUi) { $lastUi.Save((Join-Path $caseDir 'last.xml')) }
        Write-Warning "$case failed in $stage : $_"
    } finally {
        Get-ProbeLogs | ForEach-Object { $_.Line } | Set-Content -LiteralPath (Join-Path $caseDir 'probe.log')
        $result | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $caseDir 'observations.json')
    }
}
if ($failed.Count) { throw "Incomplete process observations: $($failed -join ', ')" }
