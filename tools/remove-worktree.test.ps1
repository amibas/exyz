#Requires -Version 7.0
# Use a disposable repository, never the caller's branches, Git hooks or ignored files.
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$remove = Join-Path $PSScriptRoot 'remove-worktree.ps1'
$tempRoot = Join-Path ([IO.Path]::GetTempPath()) "exyz-guard-$([guid]::NewGuid().ToString('N'))"
$root = $tempRoot

function Invoke-TestGit {
    $out = git -c user.name=Test -c user.email=test@example.invalid @args
    if ($LASTEXITCODE) { throw "git $args failed ($LASTEXITCODE)" }
    $out
}

function New-TestTree([string]$Name) {
    $path = Join-Path $root $Name
    Invoke-TestGit worktree add -q -b $Name $path main
    $path
}

function Assert-Refused([string]$Path, [string]$Reason, [string]$Keep) {
    $name = Split-Path $Path -Leaf
    try {
        & $remove -Path $Path -Branch $name -Integration main
        throw "Removed unsafe worktree $name"
    } catch {
        if ($_.Exception.Message -notmatch $Reason) { throw }
    }
    if (!(Test-Path -LiteralPath $Keep) -or !(Test-Path -LiteralPath "$Path/.git")) {
        throw "Lost data while rejecting $name"
    }
    Write-Host "PASS $name"
}

$keys = 'GIT_DIR','GIT_WORK_TREE','GIT_COMMON_DIR','GIT_INDEX_FILE','GIT_CONFIG_NOSYSTEM','GIT_CONFIG_GLOBAL','GIT_CONFIG_COUNT'
$saved = @{}
foreach ($key in $keys) { $saved[$key] = [Environment]::GetEnvironmentVariable($key) }
$links = @()
try {
    foreach ($key in $keys) { Remove-Item "Env:$key" -ErrorAction SilentlyContinue }
    $env:GIT_CONFIG_NOSYSTEM = '1'
    $env:GIT_CONFIG_GLOBAL = "$root/empty-config"
    Invoke-TestGit init -q --template= --initial-branch=main "$root/repo"
    Push-Location "$root/repo"
    try {
        $root = Split-Path (Invoke-TestGit rev-parse --show-toplevel)
        New-Item -ItemType Directory -Force .git/info | Out-Null
        '**/build/', '.agents/', '.cursor/' | Set-Content .git/info/exclude
        $tree = Invoke-TestGit write-tree
        $base = Invoke-TestGit commit-tree $tree -m base
        Invoke-TestGit update-ref refs/heads/main $base
        $ksp = 'app/build/kspCaches/debug'
        $ok = New-TestTree 'ksp-ok'
        foreach ($file in 'ap-classpath-entries.bin','caches.uptodate','symbolLookups/lookups.tab','backups/kotlin/AppDatabase_Impl.kt') {
            New-Item -ItemType File -Force "$ok/$ksp/$file" | Out-Null
        }
        & $remove -Path $ok -Branch ksp-ok -Integration main
        if ((Test-Path $ok) -or (Invoke-TestGit rev-parse refs/heads/ksp-ok) -ne $base) { throw 'Incorrect worktree removal' }

        $cases = 'app/build/notes.txt', 'app/build/kspCaches/release/caches.uptodate', 'scratch.txt',
                 '.agents/local', '.cursor/local', "$ksp/.agents/local", "$ksp/.cursor/local"
        foreach ($file in $cases) {
            $wt = New-TestTree ('protected-' + $cases.IndexOf($file))
            New-Item -ItemType File -Force "$wt/$file" | Out-Null
            Assert-Refused $wt 'changes or protected files' "$wt/$file"
        }

        $wt = New-TestTree 'unmerged'
        $pending = Invoke-TestGit commit-tree $tree -p $base -m pending
        Invoke-TestGit update-ref refs/heads/unmerged $pending
        Assert-Refused $wt 'merge-base --is-ancestor' "$wt/.git"

        $kind = if ($IsWindows) { 'Junction' } else { 'SymbolicLink' }
        $wt = New-TestTree 'nested-link'
        New-Item -ItemType File -Force "$root/outside/keep" | Out-Null
        New-Item -ItemType Directory -Force "$wt/$ksp" | Out-Null
        $links += New-Item -ItemType $kind -Path "$wt/$ksp/link" -Target "$root/outside"
        Assert-Refused $wt 'reparse point' "$root/outside/keep"

        $wt = New-TestTree 'root-link'
        Move-Item -LiteralPath $wt -Destination "$root/real"
        $links += New-Item -ItemType $kind -Path $wt -Target "$root/real"
        Assert-Refused $wt 'linked directory' "$root/real/.git"
    } finally { Pop-Location }
} finally {
    foreach ($key in $keys) {
        if ($null -eq $saved[$key]) { Remove-Item "Env:$key" -ErrorAction SilentlyContinue }
        else { [Environment]::SetEnvironmentVariable($key, $saved[$key]) }
    }
    foreach ($link in $links) { $link.Delete() }
    if (Test-Path -LiteralPath $tempRoot) { Remove-Item -LiteralPath $tempRoot -Recurse -Force }
}
