#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
if (!$IsWindows) { throw 'This test requires a Windows ovnfs mount.' }

function Invoke-Ovnfs {
    $output = ovnfs.exe @args
    if ($LASTEXITCODE) { throw "ovnfs $args failed ($LASTEXITCODE)" }
    $output
}

function Assert-Bytes([string]$Step, [byte[]]$Expected, [byte[]]$Actual) {
    if ([Linq.Enumerable]::SequenceEqual($Expected, $Actual)) { return }
    $offset = 0
    $common = [Math]::Min($Expected.Length, $Actual.Length)
    while ($offset -lt $common -and $Expected[$offset] -eq $Actual[$offset]) { $offset++ }
    $nul = [Array]::IndexOf($Actual, [byte]0)
    throw "$Step expected $($Expected.Length) bytes, got $($Actual.Length), first difference at $offset, first NUL at $nul (-1 if absent)"
}

Invoke-Ovnfs version
$name = "exyz-io-$([guid]::NewGuid().ToString('N'))"
$root = Join-Path ([IO.Path]::GetTempPath()) $name
$checkout = $null
# A non-page-aligned pattern exposes shifted blocks. Keep separate content IDs for cold reads.
$body = '0123456789abcdef-' * 61700
$original = [Text.Encoding]::UTF8.GetBytes($body + "original`n")
$source = [Text.Encoding]::UTF8.GetBytes($body + "source`n")
$openFile = [Text.Encoding]::UTF8.GetBytes($body + "reader`n")
$short = [Text.Encoding]::UTF8.GetBytes("shorter`n")
$null = New-Item -ItemType Directory -Path $root
try {
    [IO.File]::WriteAllBytes("$root/overwrite.kt", $original)
    [IO.File]::WriteAllBytes("$root/truncate.kt", $original)
    [IO.File]::WriteAllBytes("$root/source.kt", $source)
    [IO.File]::WriteAllBytes("$root/reader.kt", $openFile)
    $checkout = (Invoke-Ovnfs new $root --name $name --rule 'source *.kt' --json | ConvertFrom-Json).checkout
    $mount = $checkout.path
    if ($checkout.name -cne $name -or !$checkout.id -or !$mount -or $checkout.source -ne $root) {
        throw "Unexpected ovnfs checkout for $name at $mount from $($checkout.source)"
    }

    [IO.File]::WriteAllBytes("$mount/overwrite.kt", $short)
    Assert-Bytes 'Shorter overwrite' $short ([IO.File]::ReadAllBytes("$mount/overwrite.kt"))
    Assert-Bytes 'Overwrite isolation' $original ([IO.File]::ReadAllBytes("$root/overwrite.kt"))
    Write-Host 'PASS shorter overwrite'

    $writer = [IO.File]::OpenWrite("$mount/truncate.kt")
    try { $writer.SetLength(4097) } finally { $writer.Dispose() }
    Assert-Bytes 'Truncated prefix' $original[0..4096] ([IO.File]::ReadAllBytes("$mount/truncate.kt"))
    [IO.File]::Open("$mount/truncate.kt", 'Truncate', 'Write').Dispose()
    Assert-Bytes 'Truncate to zero' ([byte[]]::new(0)) ([IO.File]::ReadAllBytes("$mount/truncate.kt"))
    Assert-Bytes 'Truncate isolation' $original ([IO.File]::ReadAllBytes("$root/truncate.kt"))
    Write-Host 'PASS truncate'

    # Source-class paths retain their captured bytes once the backing file changes size.
    [IO.File]::WriteAllBytes("$root/source.kt", $short)
    Assert-Bytes 'Source rewrite' $short ([IO.File]::ReadAllBytes("$root/source.kt"))
    Assert-Bytes 'Checkout after source rewrite' $source ([IO.File]::ReadAllBytes("$mount/source.kt"))
    Write-Host 'PASS source rewrite before first read'

    # docs/configuration.md#classes in ovnfs also guarantees continuity across truncation.
    $reader = [IO.File]::Open("$mount/reader.kt", 'Open', 'Read', 'ReadWrite')
    $buffer = [IO.MemoryStream]::new($openFile.Length)
    try {
        $buffer.WriteByte($reader.ReadByte())
        [IO.File]::Open("$root/reader.kt", 'Truncate', 'Write', 'ReadWrite').Dispose()
        $reader.CopyTo($buffer)
        Assert-Bytes 'Read across source truncation' $openFile $buffer.ToArray()
    } finally {
        $buffer.Dispose()
        $reader.Dispose()
    }
    Assert-Bytes 'Source truncated' ([byte[]]::new(0)) ([IO.File]::ReadAllBytes("$root/reader.kt"))
    Assert-Bytes 'Reopen after source truncation' $openFile ([IO.File]::ReadAllBytes("$mount/reader.kt"))
    Write-Host 'PASS source truncation with an open reader'
} finally {
    try {
        if ($checkout.name -ceq $name -and $checkout.id) {
            Invoke-Ovnfs rm $name --if-id $checkout.id
        }
    } finally { Remove-Item -LiteralPath $root -Recurse -Force }
}
