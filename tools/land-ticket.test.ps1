#Requires -Version 7.0
param([switch]$RealOvnfs)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$land = Join-Path $PSScriptRoot 'land-ticket.ps1'
$root = Join-Path ([IO.Path]::GetTempPath()) "exyz land $([guid]::NewGuid().ToString('N'))"
$source = Join-Path $root 'source'
$ticket = Join-Path $root 'ticket'

function Invoke-TestGit {
    $out = git -c user.name=Test -c user.email=test@example.invalid @args
    if ($LASTEXITCODE) { throw "git $args failed (exit $LASTEXITCODE)." }
    $out
}

function Test-RealOvnfs {
    $name = 'exyz-test-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
    [IO.File]::WriteAllText("$source/.gitattributes", "*.kt text eol=crlf`n")
    [IO.File]::WriteAllText("$source/App.kt", "base`r`n")
    Invoke-TestGit add -- .
    Invoke-TestGit commit -qm base
    $base = Invoke-TestGit rev-parse HEAD
    $mount = ovnfs new --name $name
    if ($LASTEXITCODE) { throw 'Cannot create temporary ovnfs checkout.' }
    try {
        if ($IsWindows) {
            # Without global config, Git needs explicit trust for this temporary network mount.
            $env:GIT_CONFIG_COUNT = '1'
            $env:GIT_CONFIG_KEY_0 = 'safe.directory'
            $env:GIT_CONFIG_VALUE_0 = $mount.Replace('\', '/')
        }
        Invoke-TestGit -C $mount switch -qc impl/task
        [IO.File]::WriteAllText("$mount/App.kt", "landed`r`n")
        Invoke-TestGit -C $mount commit -qam ticket
        $tip = Invoke-TestGit -C $mount rev-parse HEAD
        & $land -Checkout $name -Branch impl/task -Integration main -IntegrationSha $base -TicketSha $tip
        if ((Invoke-TestGit rev-parse HEAD) -cne $tip -or [IO.File]::ReadAllText("$source/App.kt") -cne "landed`r`n") {
            throw 'Unexpected result in temporary ovnfs repository.'
        }
        Write-Host 'PASS real ovnfs land preview and pinned merge'
    } finally {
        ovnfs rm $name --force
        if ($LASTEXITCODE) { throw "Cannot remove fixture $name." }
    }
}

# Exercise native stderr and exit codes without a daemon. All Git operations are real.
function New-OvnfsFixture {
    if ($IsWindows) {
        [IO.File]::WriteAllText("$root/ovnfs.cmd", @'
@echo off
if "%1"=="ls" (type ..\registration & exit /b 0)
if not "%1 %2 %3"=="land task --dry-run" exit /b 2
if exist ..\advance git -C ..\ticket -c user.name=Test -c user.email=test@example.invalid commit --allow-empty -qm advance
if exist ..\refusal (type ..\refusal 1>&2 & exit /b 1)
exit /b 0
'@)
    } else {
        [IO.File]::WriteAllText("$root/ovnfs", @'
#!/bin/sh
if [ "$1" = ls ]; then cat ../registration; exit $?; fi
[ "$1 $2 $3" = 'land task --dry-run' ] || exit 2
if [ -f ../advance ]; then git -C ../ticket -c user.name=Test -c user.email=test@example.invalid commit --allow-empty -qm advance; fi
if [ -f ../refusal ]; then cat ../refusal >&2; exit 1; fi
exit 0
'@)
        chmod +x "$root/ovnfs"
    }
    $env:PATH = $root + [IO.Path]::PathSeparator + $env:PATH
    $command = (Get-Command ovnfs -CommandType Application -TotalCount 1).Source
    if ((Split-Path $command) -ne $root) { throw "Expected temporary ovnfs fixture but found $command." }
}

function Invoke-FixtureLand([hashtable]$Parameters) {
    [IO.File]::WriteAllText("$root/registration", (@{ checkouts = @($registration) } | ConvertTo-Json -Compress))
    if ($refusal) { [IO.File]::WriteAllText("$root/refusal", $refusal) }
    else { [IO.File]::Delete("$root/refusal") }
    & $land @Parameters
}

function Get-FixtureState {
    foreach ($tree in $args) {
        Invoke-TestGit -C $tree for-each-ref '--format=%(refname) %(objectname)'
        [Convert]::ToBase64String([IO.File]::ReadAllBytes("$tree/App.kt"))
        [IO.File]::ReadAllText("$tree/.git/config")
    }
}

function Assert-Refused([string]$Reason, [hashtable]$Parameters = $options, [switch]$TicketAdvances) {
    $trees = @($source; if (!$TicketAdvances) { $ticket })
    $before = (Get-FixtureState @trees) -join "`n"
    try {
        Invoke-FixtureLand $Parameters
        throw 'Unexpected success.'
    } catch {
        if ($_.Exception.Message -notmatch $Reason) { throw }
    }
    if (!$before.Equals(((Get-FixtureState @trees) -join "`n"))) { throw "Changed a protected file or ref during $Reason." }
    Write-Host "PASS refused $Reason"
}

$originalPath = $env:PATH
$saved = @{}
foreach ($entry in Get-ChildItem Env:GIT_*) { $saved[$entry.Name] = $entry.Value }
try {
    Remove-Item Env:GIT_*
    $env:GIT_CONFIG_NOSYSTEM = '1'
    $env:GIT_CONFIG_GLOBAL = "$root/empty-config"
    $refusal = $null
    Invoke-TestGit init -q --template= --initial-branch=main $source
    Push-Location -LiteralPath $source
    try {
        if ($RealOvnfs) { Test-RealOvnfs; return }
        New-OvnfsFixture
        Invoke-TestGit init -q --template= --initial-branch=impl/task $ticket
        $registration = @{ name = 'task'; path = $ticket; source = $source; git = $true }
        Invoke-TestGit remote add ovnfs/task $ticket
        [IO.File]::WriteAllText("$source/App.kt", "old`n")
        Invoke-TestGit add -- App.kt
        Invoke-TestGit commit -qm base
        $base = Invoke-TestGit rev-parse HEAD
        Invoke-TestGit -C $ticket fetch -q $source main
        Invoke-TestGit -C $ticket checkout -q -B impl/task FETCH_HEAD
        $prior = 'new $Id$'
        [IO.File]::WriteAllText("$ticket/App.kt", "$prior`n")
        Invoke-TestGit -C $ticket commit -qam ticket
        $tip = Invoke-TestGit -C $ticket rev-parse HEAD
        $options = @{ Checkout = 'task'; Branch = 'impl/task'; Integration = 'main'; IntegrationSha = $base; TicketSha = $tip }
        Invoke-FixtureLand $options
        if ((Invoke-TestGit rev-parse HEAD) -cne $tip -or [IO.File]::ReadAllText("$source/App.kt") -cne "$prior`n") {
            throw 'Did not land the verified commit.'
        }
        Write-Host 'PASS normal land'

        $options.IntegrationSha = $tip
        $refusal = 'conflict: checkout task has uncommitted changes in App.kt on top of the commits that change it; commit them there, then land again'
        foreach ($tree in $source, $ticket) {
            [void][IO.Directory]::CreateDirectory("$tree/.git/info")
            [IO.File]::WriteAllText("$tree/.git/info/attributes", "*.kt text eol=crlf ident`n")
        }
        [IO.File]::WriteAllText("$source/App.kt", "$prior`r`n")
        Invoke-TestGit add -- App.kt
        $body = "ready `$Id`$`r`n"
        [IO.File]::WriteAllText("$ticket/App.kt", $body)
        [IO.File]::WriteAllText("$ticket/new [1].kt", "added`r`n")
        Invoke-TestGit -C $ticket add -- .
        Invoke-TestGit -C $ticket commit -qm ready
        $options.TicketSha = Invoke-TestGit -C $ticket rev-parse HEAD

        $registration.source = $ticket
        Assert-Refused 'belonging to'
        $registration.source = $source
        foreach ($key in 'Integration', 'Branch', 'IntegrationSha', 'TicketSha') {
            $wrong = $options.Clone()
            $wrong[$key] = $base
            Assert-Refused 'Expected Git root' $wrong
        }
        [IO.File]::WriteAllText("$source/App.kt", "preserve`r`n")
        Assert-Refused 'Uncommitted changes'
        [IO.File]::WriteAllText("$source/App.kt", "$prior`r`n")
        [IO.File]::WriteAllText("$ticket/App.kt", "working edit`r`n")
        Assert-Refused 'Uncommitted changes'
        Invoke-TestGit -C $ticket update-index --assume-unchanged App.kt
        Assert-Refused 'assume-unchanged'
        Invoke-TestGit -C $ticket update-index --no-assume-unchanged App.kt
        [IO.File]::WriteAllText("$ticket/App.kt", $body)

        [IO.File]::WriteAllText("$source/.git/info/exclude", "new *.kt`n")
        [IO.File]::WriteAllText("$source/new [1].kt", 'keep')
        Assert-Refused 'ignored files overlap'
        if ([IO.File]::ReadAllText("$source/new [1].kt") -cne 'keep') { throw 'Lost ignored file.' }
        [IO.File]::Delete("$source/new [1].kt")

        $localEdits = $refusal
        $refusal = 'conflict: unrelated failure'
        Assert-Refused 'ovnfs land failed'
        $refusal = $localEdits.Replace('App.kt', 'unrelated.kt')
        Assert-Refused 'CRLF evidence'
        $refusal = $localEdits
        [IO.File]::WriteAllText("$ticket/App.kt", $body.Replace("`r", ''))
        Invoke-TestGit -C $ticket add -- App.kt
        Assert-Refused 'CRLF evidence'
        # Git's ident conversion hides edits inside an expanded ID even from clean status.
        [IO.File]::WriteAllText("$ticket/App.kt", "ready `$Id: edited `$`r`n")
        Invoke-TestGit -C $ticket add -- App.kt
        Assert-Refused 'non-CRLF'
        [IO.File]::WriteAllText("$ticket/App.kt", $body)
        Invoke-TestGit -C $ticket add -- App.kt
        $refusal = $null  # Even a successful preview must preserve Git-clean edits.
        [IO.File]::WriteAllText("$source/App.kt", "new `$Id: edited `$`r`n")
        Invoke-TestGit add -- App.kt
        Assert-Refused 'non-CRLF'
        [IO.File]::WriteAllText("$source/App.kt", "$prior`r`n")
        Invoke-TestGit add -- App.kt
        $refusal = $localEdits
        Invoke-TestGit branch impl/task $base
        Invoke-TestGit remote set-url ovnfs/task $source
        Assert-Refused 'FETCH_HEAD'
        Invoke-TestGit remote set-url ovnfs/task $ticket
        Invoke-FixtureLand $options
        if ((Invoke-TestGit rev-parse HEAD) -cne $options.TicketSha -or
            (Invoke-TestGit rev-parse impl/task) -cne $base -or
            (Invoke-TestGit for-each-ref refs/remotes/) -or
            [IO.File]::ReadAllText("$source/new [1].kt") -cne "added`r`n") {
            throw 'Incorrect CRLF fast-forward.'
        }
        Write-Host 'PASS verified CRLF fast-forward'

        $options.IntegrationSha = $options.TicketSha
        $refusal = $null
        Invoke-TestGit -C $ticket commit -q --allow-empty -m candidate
        $options.TicketSha = Invoke-TestGit -C $ticket rev-parse HEAD
        [IO.File]::WriteAllText("$root/advance", '')
        Assert-Refused 'FETCH_HEAD' -TicketAdvances
        if ((Invoke-TestGit -C $ticket rev-parse HEAD) -ceq $options.TicketSha) { throw 'Ticket did not advance.' }
        [IO.File]::Delete("$root/advance")

        [IO.File]::WriteAllText("$ticket/App.kt", "broken`0source`r`n")
        Invoke-TestGit -C $ticket commit -qam nul
        $options.TicketSha = Invoke-TestGit -C $ticket rev-parse HEAD
        Assert-Refused 'Source integrity failed'
        Invoke-TestGit commit -q --allow-empty -m divergent
        $options.IntegrationSha = Invoke-TestGit rev-parse HEAD
        Invoke-TestGit -C $ticket fetch -q $source main
        Assert-Refused 'merge-base --is-ancestor'
    } finally { Pop-Location }
} finally {
    $env:PATH = $originalPath
    Remove-Item Env:GIT_*
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key]) }
    if (Test-Path -LiteralPath $root) { Remove-Item -LiteralPath $root -Recurse -Force }
}
