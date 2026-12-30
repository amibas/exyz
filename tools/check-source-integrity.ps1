#Requires -Version 7.0
[CmdletBinding(PositionalBinding = $false)]
param([ValidateNotNullOrEmpty()][string]$Base)

$ErrorActionPreference = 'Stop'
$utf8 = [Text.UTF8Encoding]::new($false, $true)
$root = $PWD.ProviderPath

function Invoke-SourceGit {
    # PowerShell native pipelines split even NUL-delimited paths at embedded newlines.
    $start = [Diagnostics.ProcessStartInfo]::new('git')
    $start.WorkingDirectory = $root
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.StandardOutputEncoding = $utf8
    $start.ArgumentList.Add('--no-replace-objects')
    foreach ($arg in $args) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $output = $process.StandardOutput.ReadToEnd()
        $process.WaitForExit()
        if ($process.ExitCode) { throw "git $($args[0]) failed (exit $($process.ExitCode))." }
        $output
    } finally { $process.Dispose() }
}

function Get-SourcePath([string]$Path) {
    # A tracked directory can be replaced by a junction or symlink in the working tree.
    $full = $root
    foreach ($part in $Path.Split('/')) {
        $full = [IO.Path]::Combine($full, $part)
        try { $attributes = [IO.File]::GetAttributes($full) }
        catch [IO.FileNotFoundException] { return }
        catch [IO.DirectoryNotFoundException] { return }
        if ($attributes -band [IO.FileAttributes]::ReparsePoint) { return }
    }
    if (!($attributes -band [IO.FileAttributes]::Directory)) { $full }
}

$root = (Invoke-SourceGit rev-parse --show-toplevel).TrimEnd("`r", "`n")
if ($Base) {
    $commit = (Invoke-SourceGit rev-parse --verify --quiet --end-of-options "${Base}^{commit}").Trim()
    $paths = Invoke-SourceGit diff --merge-base --no-renames --name-only -z --diff-filter=ACMRT $commit --
    $changed = [Collections.Generic.HashSet[string]]::new($paths.Split("`0"), [StringComparer]::Ordinal)
}
$ignoredPaths = Invoke-SourceGit ls-files -ci -z --exclude-standard
$ignored = [Collections.Generic.HashSet[string]]::new($ignoredPaths.Split("`0"), [StringComparer]::Ordinal)
$source = '\.(kt|kts|java|rs|xml|ps1|psm1|sh|bat|yml|yaml|json|py|gradle|properties|toml|md|txt|mjs|js|ts|svg|gitignore|gitattributes)\z' +
          '|(^|/)(gradlew|Cargo\.lock|LICENSE)\z'
$checked = $failed = 0
foreach ($entry in (Invoke-SourceGit ls-files --stage -z).Split("`0")) {
    # Only regular index entries, including executable scripts. Skip links and submodules.
    if (!$entry.StartsWith('100')) { continue }
    $path = $entry.Substring($entry.IndexOf("`t") + 1)
    if ($Base -and !$changed.Contains($path)) { continue }
    if ($path -notmatch $source -or $path -match '(^|/)(build|generated|target|node_modules)/' -or
        $ignored.Contains($path)) { continue }
    $file = Get-SourcePath $path
    if (!$file) { continue }
    $checked++
    $bytes = [IO.File]::ReadAllBytes($file)
    if ([Array]::IndexOf($bytes, [byte]0) -ge 0) { $problem = 'NUL byte' }
    else {
        try { [void]$utf8.GetCharCount($bytes); continue }
        catch [Text.DecoderFallbackException] { $problem = 'malformed UTF-8' }
    }
    # Report only the path and reason, never decoder excerpts or terminal control codes.
    $safe = $path -replace '[\p{Cc}\p{Cf}\p{Zl}\p{Zp}#]', { '\u{0:x4}' -f [int][char]$_.Value }
    $encoding = [Console]::OutputEncoding
    try {
        [Console]::OutputEncoding = $utf8
        [Console]::Error.WriteLine("Source integrity: $safe ($problem)")
    } finally { [Console]::OutputEncoding = $encoding }
    $failed++
}
if ($failed) { throw "Source integrity failed for $failed of $checked files." }
"Source integrity passed for $checked files."
