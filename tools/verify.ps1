#requires -Version 7.0
[CmdletBinding(DefaultParameterSetName='Jvm')]
param(
    [Parameter(Mandatory, ParameterSetName='Jvm')][string[]]$Jvm,
    [Parameter(Mandatory, ParameterSetName='Compile')][switch]$CompileAndroidTests,
    [Parameter(Mandatory, ParameterSetName='Lint')][switch]$Lint,
    [Parameter(Mandatory, ParameterSetName='Android')][string[]]$Android,
    [Parameter(Mandatory, ParameterSetName='PoolSmoke')][switch]$PoolSmoke,
    [Parameter(Mandatory, ParameterSetName='SessionSmoke')][switch]$SessionSmoke,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='PoolSmoke')][Parameter(ParameterSetName='SessionSmoke')]
    [ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='PoolSmoke')][Parameter(ParameterSetName='SessionSmoke')]
    [string]$ApkDirectory,
    [string]$ResultsDirectory
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/verification.ps1"

function Invoke-Gradle {
    $gradleArgs = $args
    Invoke-VerificationBuild -Task $mode -Action {
        $wrapper = if ($IsWindows) { './gradlew.bat' } else { 'bash' }
        $prefix = @(if (!$IsWindows) { './gradlew' }; '--console=plain')
        & $wrapper @prefix @gradleArgs 2>&1 | Tee-Object -LiteralPath "$runDir/gradle.log" | Out-Host
        if ($LASTEXITCODE) { throw "Gradle failed ($LASTEXITCODE)" }
    }
}

function Invoke-Adb {
    & adb -s $Serial @args
    if ($LASTEXITCODE) { throw "adb failed ($LASTEXITCODE)" }
}

function Assert-Coverage([string[]]$Expected, [string[]]$Passed) {
    foreach ($name in $Expected) {
        if ($name -cnotin $Passed) { throw "No passing tests for $name" }
    }
    Write-Host "$($Passed.Count) passed across $($Expected.Count) requested classes."
}

$mode = $PSCmdlet.ParameterSetName
$repo = Split-Path $PSScriptRoot
$runDir = New-VerificationDirectory -Root $ResultsDirectory -Name $mode
$timer = [Diagnostics.Stopwatch]::StartNew()
$summary = [ordered]@{
    commit = git -C $repo rev-parse HEAD
    mode = $mode
    status = 'failed'
    device = $null
    passed = 0
    failed = 0
    skipped = 0
    classes = @()
}
$workspaceLock = $deviceLock = $null
$passed = @()
Push-Location $repo
try {
    Initialize-VerificationEnvironment $repo
    $workspaceLock = Enter-VerificationLock -Name (Get-WorkspaceLockName $repo) -Task $mode
    if ($CompileAndroidTests -or $Lint) {
        if ($Lint) { Invoke-Gradle :app:lintDebug -x :app:buildRust }
        else { Invoke-Gradle :app:compileDebugAndroidTestKotlin }
        $summary.status = 'passed'
        return
    }
    if ($PoolSmoke) {
        $Android = 'SharedPoolSmokeTest','PoolBookmarksScreenTest','PoolDetailScreenTest',
                   'ArtworkPoolReaderOfflineNotesTest','DownloadsPoolTest'
    }
    if ($SessionSmoke) {
        $Android = 'PreferenceReadinessUiTest','PolicyVisibilityTest','RedactedDownloadsTest',
                   'DestinationRefreshTest','CommunityNavigationTest','PoolNavigationTest'
    }
    $source = if ($Jvm) { 'test' } else { 'androidTest' }
    $names = if ($Jvm) { $Jvm } else { $Android }
    $classes = foreach ($name in ($names -split ',' | Sort-Object -Unique)) {
        if ($name -cnotmatch '^(?:\w+\.)*[A-Z]\w*$') { throw "Expected a test class name, got '$name'" }
        if ($name.Contains('.')) { $name; continue }
        $files = @(Get-ChildItem "app/src/$source" -Recurse -File -Filter "$name.kt")
        if ($files.Count -ne 1) { throw "Expected one $name.kt in $source. Supply the qualified class name." }
        $package = Select-String -LiteralPath $files[0] -Pattern '^package\s+([\w.]+)' | Select-Object -First 1
        "$($package.Matches[0].Groups[1].Value).$name"
    }
    if (!$classes) { throw 'Select at least one test class.' }
    $summary.classes = @($classes)
    if ($Jvm) {
        $filters = foreach ($class in $classes) { '--tests'; $class }
        $results = 'app/build/test-results/testDebugUnitTest'
        $started = [DateTime]::UtcNow
        try {
            Invoke-Gradle :app:cleanTestDebugUnitTest :app:testDebugUnitTest --rerun @filters -x :app:buildRust
        } finally {
            if (Test-Path $results) {
                $passed = @(foreach ($file in Get-ChildItem $results -Filter 'TEST-*.xml') {
                    if ($file.LastWriteTimeUtc -lt $started) { continue }
                    Copy-Item -LiteralPath $file.FullName -Destination $runDir
                    $report = [xml](Get-Content -LiteralPath $file.FullName -Raw)
                    $summary.skipped += [int]$report.testsuite.skipped
                    $summary.failed += [int]$report.testsuite.failures + [int]$report.testsuite.errors
                    foreach ($test in $report.SelectNodes('//testcase[not(skipped or failure or error)]')) { $test.classname }
                })
            }
        }
        if ($summary.failed) { throw 'JUnit reported failures.' }
        Assert-Coverage $classes $passed
        $summary.status = 'passed'
        return
    }

    if (!$Serial) {
        $devices = @(adb devices | Select-String '^(emulator-\d+)\s+device$')
        if ($devices.Count -ne 1) { throw 'Select one running test emulator with -Serial emulator-N.' }
        $Serial = $devices[0].Matches[0].Groups[1].Value
    }
    $summary.device = $Serial
    if ((Invoke-Adb shell getprop ro.kernel.qemu) -ne '1') { throw 'Use an isolated Android emulator.' }
    if (!$ApkDirectory) {
        $abi = Invoke-Adb shell getprop ro.product.cpu.abi
        Invoke-Gradle :app:assembleDebug :app:assembleDebugAndroidTest "-PrustAbis=$abi" -PrustProfile=debug
        $ApkDirectory = 'app/build/outputs/apk'
    }
    $deviceLock = Enter-VerificationLock -Name "device-$Serial" -Task $mode
    foreach ($apk in 'app-debug.apk','app-debug-androidTest.apk') {
        $files = @(Get-ChildItem -LiteralPath $ApkDirectory -Recurse -File -Filter $apk)
        if ($files.Count -ne 1) { throw "Expected one $apk under $ApkDirectory" }
        Invoke-Adb install -r -t $files[0].FullName
    }
    $log = "$runDir/instrumentation.txt"
    $runner = 'net.exyz.app.test/androidx.test.runner.AndroidJUnitRunner'
    $lines = [System.Collections.Generic.List[string]]::new()
    $passed = [System.Collections.Generic.List[string]]::new()
    $assumptionFailures = 0
    $currentClass = $null
    $currentTest = $null
    Invoke-Adb shell am instrument -w -r -e class ($classes -join ',') $runner | ForEach-Object {
        $line = "$_"
        $lines.Add($line)
        if ($line -match '^INSTRUMENTATION_STATUS: class=(.+)$') { $currentClass = $Matches[1] }
        elseif ($line -match '^INSTRUMENTATION_STATUS: test=(.+)$') { $currentTest = $Matches[1] }
        elseif ($line -match '^INSTRUMENTATION_STATUS_CODE: (-?\d+)$') {
            $code = $Matches[1]
            if ($code -eq '0' -and $currentClass) {
                $passed.Add($currentClass)
                Write-Host "PASS $currentClass#$currentTest"
            } elseif ($code -in '-1','-2') {
                $summary.failed++
                Write-Host "FAIL $currentClass#$currentTest (code $code)"
            } elseif ($code -in '-3','-4') {
                $summary.skipped++
                # JUnit counts started tests that fail an assumption, but excludes ignored tests.
                if ($code -eq '-4') { $assumptionFailures++ }
            }
            if ($code -ne '1') { $currentClass = $null; $currentTest = $null }
        }
        $line
    } | Set-Content -LiteralPath $log
    if ($lines.Count -eq 0 -or
        $lines[-1] -ne 'INSTRUMENTATION_CODE: -1' -or
        ($lines -match '^INSTRUMENTATION_STATUS_CODE: -(1|2)$|^FAILURES!!!|^INSTRUMENTATION_FAILED') -or
        !($lines -match "^OK \($($passed.Count + $assumptionFailures) tests?\)$")) {
        $lines | Select-Object -Last 40 | Write-Host
        throw "Android test run failed or incomplete. See $log"
    }
    Assert-Coverage $classes $passed
    $summary.status = 'passed'
} catch {
    $summary.error = $_.Exception.Message
    throw
} finally {
    try { Exit-VerificationLock $deviceLock } finally { Exit-VerificationLock $workspaceLock }
    Pop-Location
    $summary.durationMs = $timer.ElapsedMilliseconds
    $summary.passed = $passed.Count
    $summary | ConvertTo-Json | Set-Content -LiteralPath "$runDir/summary.json"
}
