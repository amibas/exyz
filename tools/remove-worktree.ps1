#Requires -Version 7.0
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory)][string]$Path,
    [Parameter(Mandatory)][string]$Branch,
    [Parameter(Mandatory)][string]$Integration
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
if ($env:GIT_DIR -or $env:GIT_WORK_TREE -or $env:GIT_COMMON_DIR -or $env:GIT_INDEX_FILE) {
    throw 'Run without Git directory or index overrides.'
}

function Invoke-TreeGit {
    # Git emits UTF-8 even when the Windows console uses a legacy code page.
    $encoding = [Console]::OutputEncoding
    try {
        [Console]::OutputEncoding = [Text.Encoding]::UTF8
        git --no-replace-objects -c core.longpaths=true -c core.quotepath=false @args
        if ($LASTEXITCODE) { throw "git $args failed (exit $LASTEXITCODE)." }
    } finally {
        [Console]::OutputEncoding = $encoding
    }
}

function Get-WorktreeRoots {
    foreach ($field in ((Invoke-TreeGit worktree list --porcelain -z) -split "`0")) {
        if ($field.StartsWith('worktree ')) { [IO.Path]::GetFullPath($field.Substring(9)) }
    }
}

$target = [IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($Path, $PWD.ProviderPath))
$roots = @(Get-WorktreeRoots)
$common, $current = Invoke-TreeGit rev-parse --path-format=absolute --git-common-dir --show-toplevel
if ($target -notin $roots -or $target -eq $roots[0] -or $target -eq [IO.Path]::GetFullPath($current)) {
    throw "Expected a registered linked worktree other than the current one: $target"
}
if ((Get-Item -Force -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw "Refusing a linked directory: $target"
}
$owner, $top, $gitDir, $head = Invoke-TreeGit -C $target rev-parse --path-format=absolute `
    --git-common-dir --show-toplevel --absolute-git-dir --symbolic-full-name HEAD
if ($owner -ne $common -or $gitDir -eq $common -or [IO.Path]::GetFullPath($top) -ne $target) {
    throw "Worktree belongs to another checkout: $target"
}

if (!$head.Equals("refs/heads/$Branch") -or $Branch -eq $Integration) {
    throw "Expected branch $Branch and a distinct integration branch."
}
$base = Invoke-TreeGit show-ref --verify --hash "refs/heads/$Integration"
Invoke-TreeGit -C $target merge-base --is-ancestor HEAD $base

# Skip-worktree and assume-unchanged flags can hide edits from git status.
if ((Invoke-TreeGit -C $target ls-files -v) -cmatch '^[Sa-z] ') {
    throw 'Cannot verify files marked skip-worktree or assume-unchanged.'
}

# Git may list files beyond a junction as ordinary build outputs.
$link = Get-ChildItem -LiteralPath $target -Force -Recurse -Attributes ReparsePoint | Select-Object -First 1
if ($link) { throw "Refusing a reparse point: $($link.FullName)" }

# Git removes ignored files too. Inspect individual files, never an opaque directory or nested repo.
$outputs = '^!! (?:app/build/(?:intermediates|generated|kotlin|kspCaches/debug|outputs|tmp|test-results|reports)/|build/reports/|' +
    '\.gradle/(?:\d[\d.]*|buildOutputCleanup|vcs-1)/|\.kotlin/sessions/|' +
    'target/(?:debug/|release/|tmp/|[\w-]+-android\w*/|CACHEDIR\.TAG$|\.rustc_info\.json$))'
$protected = '/(?:\.env(?:\..*)?|local\.properties|key\.properties|[^/]*\.(?:jks|keystore|p12|iml)|\.agents|\.cursor|\.idea|\.tools|\.git)(?:/|$)'
foreach ($entry in (Invoke-TreeGit -C $target status --porcelain=v1 --untracked-files=all `
        --ignored=traditional --ignore-submodules=none 2>&1)) {
    if ($entry -cnotmatch $outputs -or $entry.EndsWith('/') -or $entry -match $protected) {
        throw "Worktree contains changes or protected files: $entry"
    }
}

try {
    Invoke-TreeGit worktree remove -- $target
} finally {
    $registered = $target -in @(Get-WorktreeRoots)
    $exists = Test-Path -LiteralPath $target
    if ($registered -or $exists) { throw "Removal incomplete for $target (registered=$registered, on disk=$exists)." }
}
"Removed $target and kept branch $Branch."
