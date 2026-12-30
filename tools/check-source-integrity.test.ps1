#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$check = Join-Path $PSScriptRoot 'check-source-integrity.ps1'
$root = Join-Path ([IO.Path]::GetTempPath()) "exyz integrity $([guid]::NewGuid().ToString('N'))"
$repo = Join-Path $root 'repo'
$link = $null
$pwsh = Join-Path $PSHOME $(if ($IsWindows) { 'pwsh.exe' } else { 'pwsh' })

# Keep the caller's Git overrides, working directory and console settings untouched.
function Invoke-Fixture([string]$Program, [string[]]$Arguments, [bool]$ExpectFailure = $false) {
    $start = [Diagnostics.ProcessStartInfo]::new($Program)
    $start.WorkingDirectory = $repo
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = $start.StandardErrorEncoding = [Text.Encoding]::UTF8
    foreach ($key in @($start.Environment.Keys -like 'GIT_*')) { [void]$start.Environment.Remove($key) }
    $start.Environment['GIT_CONFIG_NOSYSTEM'] = '1'
    $start.Environment['GIT_CONFIG_GLOBAL'] = "$root/empty-config"
    foreach ($arg in $Arguments) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stderr = $process.StandardError.ReadToEndAsync()
        $output = $process.StandardOutput.ReadToEnd() + $stderr.GetAwaiter().GetResult()
        $process.WaitForExit()
        if (($process.ExitCode -ne 0) -ne $ExpectFailure) {
            throw "Unexpected exit $($process.ExitCode) from $Program $Arguments`n$output"
        }
        $output
    } finally { $process.Dispose() }
}

function Invoke-TestGit {
    $null = Invoke-Fixture git (@('-c','user.name=Test','-c','user.email=test@example.invalid') + $args)
}

function Assert-Check([string]$Base, [string[]]$Errors = @(), [string[]]$Excluded = @()) {
    $options = @('-NoLogo','-NoProfile','-NonInteractive','-File',$check)
    if ($Base) { $options += '-Base', $Base }
    $output = Invoke-Fixture $pwsh $options ($Errors.Count -gt 0)
    foreach ($expected in $Errors) {
        if (!$output.Contains($expected)) { throw "Missing '$expected' in $output" }
    }
    foreach ($unexpected in $Excluded) {
        if ($output.Contains($unexpected)) { throw "Unexpected '$unexpected' in $output" }
    }
}

try {
    [void][IO.Directory]::CreateDirectory($repo)
    Invoke-TestGit init -q --template= --initial-branch=main
    $nul = [Text.Encoding]::UTF8.GetBytes("private-body`0tail")
    $invalid = [byte[]](0xe2, 0x82)
    [IO.File]::WriteAllText("$repo/.gitignore", "ignored.py`n")
    foreach ($path in 'ok.kt', 'work.rs', 'delete.xml', 'removed.sh', 'nested/file.kts', 'committed.yml') {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName("$repo/$path"))
        [IO.File]::WriteAllText("$repo/$path", "有效 UTF-8`n")
    }
    foreach ($path in 'ignored.py', 'app/build/cache.xml', 'generated/schema.json', 'icon.png', 'old.bin') {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName("$repo/$path"))
        [IO.File]::WriteAllBytes("$repo/$path", $nul)
    }
    Invoke-TestGit add -f -- .
    Invoke-TestGit commit -qm initial
    [IO.File]::WriteAllBytes("$repo/untracked.ps1", $invalid)
    Assert-Check

    [IO.File]::WriteAllBytes("$repo/unchanged.kt", $nul)
    Invoke-TestGit add -- unchanged.kt
    Invoke-TestGit commit -qm common
    Invoke-TestGit switch -qc other
    Invoke-TestGit rm -q -- unchanged.kt
    Invoke-TestGit commit -qm divergent
    Invoke-TestGit switch -q main
    Assert-Check -Errors 'unchanged.kt','NUL' -Excluded 'private-body'
    Assert-Check -Base other
    Assert-Check -Base nonexistent -Errors 'git'

    [IO.File]::WriteAllBytes("$repo/committed.yml", $invalid)
    Invoke-TestGit add -- committed.yml
    Invoke-TestGit commit -qm changed
    # Local replacements must not hide changes relative to the verified base commit.
    Invoke-TestGit replace HEAD~1 HEAD
    Assert-Check -Base HEAD~1 -Errors 'committed.yml','UTF-8'
    Invoke-TestGit replace -d HEAD~1
    $renamed = '新 文件 [1].kt'
    Invoke-TestGit mv -- old.bin $renamed
    Invoke-TestGit rm -q -- delete.xml
    [IO.File]::Delete("$repo/removed.sh")
    [IO.File]::WriteAllBytes("$repo/staged.ps1", $nul)
    Invoke-TestGit add -- staged.ps1
    [IO.File]::WriteAllBytes("$repo/work.rs", $invalid)

    [void][IO.Directory]::CreateDirectory("$root/outside")
    [IO.File]::WriteAllBytes("$root/outside/file.kts", $nul)
    [IO.Directory]::Move("$repo/nested", "$root/original")
    $kind = if ($IsWindows) { 'Junction' } else { 'SymbolicLink' }
    $link = New-Item -ItemType $kind -Path "$repo/nested" -Target "$root/outside"
    $errors = 'committed.yml', 'UTF-8', $renamed, 'NUL', 'staged.ps1', 'work.rs'
    $excluded = 'private-body', 'ok.kt', 'file.kts', 'delete.xml', 'removed.sh'
    if (!$IsWindows) {
        [IO.File]::Delete("$repo/ok.kt")
        $null = New-Item -ItemType SymbolicLink -Path "$repo/ok.kt" -Target "$root/outside/file.kts"
        $multiline = "name`nextra.yaml"
        [IO.File]::WriteAllBytes("$repo/$multiline", $nul)
        Invoke-TestGit add -- $multiline
        $errors += 'name\u000aextra.yaml'
        $excluded += $multiline
    }
    Assert-Check -Base other -Errors $errors -Excluded ($excluded + 'unchanged.kt')
    Assert-Check -Errors ($errors + 'unchanged.kt') -Excluded $excluded
    Write-Host 'PASS source integrity'
} finally {
    if ($link) { $link.Delete() }
    if (Test-Path -LiteralPath $root) { Remove-Item -LiteralPath $root -Recurse -Force }
}
