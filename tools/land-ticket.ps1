#Requires -Version 7.0
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9][a-z0-9._-]*$')][string]$Checkout,
    [Parameter(Mandatory)][string]$Branch,
    [Parameter(Mandatory)][string]$Integration,
    [Parameter(Mandatory)][string]$TicketSha,
    [Parameter(Mandatory)][string]$IntegrationSha
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. "$PSScriptRoot/verification.ps1"
if ($env:GIT_DIR -or $env:GIT_WORK_TREE -or $env:GIT_COMMON_DIR -or $env:GIT_INDEX_FILE) {
    throw 'Run without Git directory or index overrides.'
}

$utf8 = [Text.UTF8Encoding]::new($false, $true)
# Map every byte to one character so CRLF replacement preserves all other bytes, including a BOM.
$octets = [Text.Encoding]::GetEncoding(28591)
function Invoke-LandGit([string]$Tree) {
    $start = [Diagnostics.ProcessStartInfo]::new('git')
    $start.WorkingDirectory = $Tree
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    foreach ($arg in @('--no-replace-objects', '--no-optional-locks', '--literal-pathspecs',
            '-c', 'core.longpaths=true', '-c', 'core.fsmonitor=false') + $args) {
        $start.ArgumentList.Add($arg)
    }
    $buffer = [IO.MemoryStream]::new()
    $process = [Diagnostics.Process]::Start($start)
    try {
        $process.StandardOutput.BaseStream.CopyTo($buffer)
        $process.WaitForExit()
        if ($process.ExitCode) { throw "git $args failed (exit $($process.ExitCode))." }
        if ($args[0] -eq 'cat-file') { return $octets.GetString($buffer.GetBuffer(), 0, $buffer.Length) }
        $utf8.GetString($buffer.GetBuffer(), 0, $buffer.Length).TrimEnd("`r", "`n")
    } finally {
        $process.Dispose()
        $buffer.Dispose()
    }
}

function Assert-Tree([string]$Tree, [string]$Name, [string]$Sha) {
    # Git reports a UNC path for ovnfs drive letters. A root has an empty Git prefix in either form.
    $prefix, $head, $ref = (Invoke-LandGit $Tree rev-parse --show-prefix HEAD --symbolic-full-name HEAD) -split '\r?\n'
    if ($prefix -or !$ref.Equals("refs/heads/$Name") -or !$head.Equals($Sha)) {
        throw "Expected Git root $Tree on branch $Name at $Sha. Got prefix '$prefix', $ref at $head."
    }
    if ((Invoke-LandGit $Tree ls-files -v -z) -cmatch '(?:^|\x00)[Sa-z] ') {
        throw "Cannot verify skip-worktree or assume-unchanged files in $Tree."
    }
    $status = Invoke-LandGit $Tree status --porcelain=v1 --untracked-files=all --ignore-submodules=none
    if ($status) { throw "Uncommitted changes in $Tree. $status" }
}

function Get-CrlfPaths([string]$Tree, [string[]]$Paths) {
    $different = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $index = Invoke-LandGit $Tree ls-files --stage --eol -z '--' @Paths
    foreach ($entry in $index.Split("`0", [StringSplitOptions]::RemoveEmptyEntries)) {
        $stage, $eol, $path = $entry.Split("`t", 3)
        if ($stage -cnotmatch '^100(?:644|755) ([a-f0-9]+) 0$') { throw "Unsupported index entry in $Tree." }
        $blob = Invoke-LandGit $Tree cat-file blob $Matches[1]
        $file = $Tree
        foreach ($part in $path.Split('/')) {
            $file = [IO.Path]::Combine($file, $part)
            if ([IO.File]::GetAttributes($file) -band [IO.FileAttributes]::ReparsePoint) {
                throw "Refusing a linked path: $file"
            }
        }
        $work = $octets.GetString([IO.File]::ReadAllBytes($file))
        if ($work.Equals($blob)) { continue }
        if ($work.Contains("`0") -or !$work.Replace("`r`n", "`n").Equals($blob.Replace("`r`n", "`n"))) {
            throw "Found non-CRLF differences in $file."
        }
        Write-Host "CRLF only: $eol $file"
        [void]$different.Add($path)
    }
    return ,$different
}

function Test-OvnfsLand {
    # Capture native stderr directly, including in PowerShell 7.0 and 7.1.
    $start = [Diagnostics.ProcessStartInfo]::new((Get-Command ovnfs -CommandType Application -TotalCount 1).Source)
    $start.WorkingDirectory = $source
    $start.UseShellExecute = $false
    $start.RedirectStandardError = $true
    $start.StandardErrorEncoding = $utf8
    foreach ($arg in 'land', $Checkout, '--dry-run', '--color', 'never') { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $reply = $process.StandardError.ReadToEnd().TrimEnd("`r", "`n")
        $process.WaitForExit()
        if (!$process.ExitCode) { return }
        if ($process.ExitCode -ne 1) { throw "ovnfs land failed (exit $($process.ExitCode)): $reply" }
    } finally { $process.Dispose() }
    $pattern = '^conflict: checkout ' + [regex]::Escape($Checkout) + ' has uncommitted changes in (.+?)(?: and (\d+) more)?' +
               ' on top of the commits that change it; commit them there, then land again\z'
    if ($Reply -cnotmatch $pattern) { throw "ovnfs land failed: $Reply" }
    # ovnfs abbreviates long lists after five names. Check the entire diff on both sides.
    $reported = $Matches[1] -split ', '
    [pscustomobject]@{ paths = $reported; total = $reported.Count + [int]$Matches[2]; reason = $reply }
}

function Merge-VerifiedTicket {
    $remote = "ovnfs/$Checkout"
    $null = Invoke-LandGit $source remote get-url $remote
    $null = Invoke-LandGit $source -c protocol.allow=never -c protocol.file.allow=always fetch --no-tags --no-prune `
        --no-recurse-submodules --refmap= $remote "refs/heads/$Branch"
    if ((Invoke-LandGit $source rev-parse --verify FETCH_HEAD) -cne $TicketSha) {
        throw "FETCH_HEAD differs from verified ticket $TicketSha."
    }
    Assert-Tree $ticket $Branch $TicketSha
    Assert-Tree $source $Integration $IntegrationSha
    # Use the verified object even if another fetch subsequently replaces FETCH_HEAD.
    $null = Invoke-LandGit $source merge --ff-only --no-autostash --no-overwrite-ignore $TicketSha
}

$source = $PWD.ProviderPath
$encoding = [Console]::OutputEncoding
$lock = Enter-VerificationLock -Name (Get-WorkspaceLockName $source) -Task 'land-ticket'
try {
    [Console]::OutputEncoding = [Text.Encoding]::UTF8
    $json = ovnfs ls . --json
    if ($LASTEXITCODE) { throw 'Cannot list ovnfs checkouts.' }
    $entries = @(($json | ConvertFrom-Json).checkouts | Where-Object { $_.name -ceq $Checkout })
    if ($entries.Count -ne 1 -or !$entries[0].git -or [IO.Path]::GetFullPath($entries[0].source) -cne $source) {
        throw "Expected one ovnfs checkout $Checkout belonging to $source."
    }
    $ticket = [IO.Path]::GetFullPath($entries[0].path)
    if ($ticket -ceq $source) { throw 'Expected a distinct ticket checkout.' }
    Assert-Tree $source $Integration $IntegrationSha
    Assert-Tree $ticket $Branch $TicketSha
    $null = Invoke-LandGit $ticket merge-base --is-ancestor $IntegrationSha $TicketSha
    $diff = Invoke-LandGit $ticket diff --no-renames --name-only -z $IntegrationSha $TicketSha --
    $paths = $diff.Split("`0", [StringSplitOptions]::RemoveEmptyEntries)
    # git status omits ignored files that a newly tracked path could overwrite.
    if ($paths.Count -and (Invoke-LandGit $source ls-files --others -z '--' @paths)) {
        throw 'Untracked or ignored files overlap the ticket.'
    }
    Push-Location -LiteralPath $ticket
    try { & "$PSScriptRoot/check-source-integrity.ps1" -Base $IntegrationSha }
    finally { Pop-Location }

    # ovnfs land cannot pin a commit. Only use it to preview conflicts, even on clean LF trees.
    $refusal = Test-OvnfsLand
    if ($paths.Count) {
        $null = Get-CrlfPaths $source $paths
        $confirmed = Get-CrlfPaths $ticket $paths
    }
    if ($refusal -and (!$paths.Count -or $refusal.total -gt $confirmed.Count -or
        @($refusal.paths.Where({ !$confirmed.Contains($_) })).Count)) {
        throw "Missing CRLF evidence for ovnfs refusal: $($refusal.reason)"
    }
    Merge-VerifiedTicket
    Assert-Tree $source $Integration $TicketSha
    "Landed $Checkout on $Integration at $TicketSha."
} finally {
    Exit-VerificationLock $lock
    [Console]::OutputEncoding = $encoding
}
