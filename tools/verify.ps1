#requires -Version 7.0
[CmdletBinding(DefaultParameterSetName='Jvm')]
param(
    [Parameter(Mandatory, ParameterSetName='Jvm')][string[]]$Jvm,
    [Parameter(Mandatory, ParameterSetName='Compile')][switch]$CompileAndroidTests,
    [Parameter(Mandatory, ParameterSetName='Android')][string[]]$Android,
    [Parameter(Mandatory, ParameterSetName='Smoke')][switch]$PoolSmoke,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='Smoke')]
    [ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='Smoke')]
    [string]$ApkDirectory
)
$ErrorActionPreference = 'Stop'

function Invoke-Gradle {
    if ($IsWindows) { & ./gradlew.bat --console=plain @args }
    else { & bash ./gradlew --console=plain @args }
    if ($LASTEXITCODE) { throw "Gradle failed ($LASTEXITCODE)" }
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

Push-Location (Split-Path $PSScriptRoot)
try {
    if ($CompileAndroidTests) {
        Invoke-Gradle :app:compileDebugAndroidTestKotlin
        return
    }
    if ($PoolSmoke) {
        $Android = 'SharedPoolSmokeTest','PoolBookmarksScreenTest','PoolDetailScreenTest',
                   'ArtworkPoolReaderOfflineNotesTest','DownloadsPoolTest'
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
    if ($Jvm) {
        $filters = foreach ($class in $classes) { '--tests'; $class }
        try {
            Invoke-Gradle :app:cleanTestDebugUnitTest :app:testDebugUnitTest --rerun @filters -x :app:buildRust
        } finally {
            $results = 'app/build/test-results/testDebugUnitTest'
            if (Test-Path $results) {
                $skipped = $failed = $errors = 0
                $passed = foreach ($file in Get-ChildItem $results -Filter 'TEST-*.xml') {
                    $report = [xml](Get-Content -LiteralPath $file -Raw)
                    $skipped += [int]$report.testsuite.skipped
                    $failed += [int]$report.testsuite.failures
                    $errors += [int]$report.testsuite.errors
                    foreach ($test in $report.SelectNodes('//testcase[not(skipped or failure or error)]')) { $test.classname }
                }
                Write-Host "JVM results at $results ($failed failed, $errors errors, $skipped skipped)"
            }
        }
        if ($failed -or $errors) { throw 'JUnit reported failures.' }
        Assert-Coverage $classes $passed
        return
    }

    if (!$Serial) {
        $devices = @(adb devices | Select-String '^(emulator-\d+)\s+device$')
        if ($devices.Count -ne 1) { throw 'Select one running test emulator with -Serial emulator-N.' }
        $Serial = $devices[0].Matches[0].Groups[1].Value
    }
    if ((Invoke-Adb shell getprop ro.kernel.qemu) -ne '1') { throw 'Use an isolated Android emulator.' }
    if (!$ApkDirectory) {
        $abi = Invoke-Adb shell getprop ro.product.cpu.abi
        Invoke-Gradle :app:assembleDebug :app:assembleDebugAndroidTest "-PrustAbis=$abi" -PrustProfile=debug
        $ApkDirectory = 'app/build/outputs/apk'
    }
    foreach ($apk in 'app-debug.apk','app-debug-androidTest.apk') {
        $files = @(Get-ChildItem -LiteralPath $ApkDirectory -Recurse -File -Filter $apk)
        if ($files.Count -ne 1) { throw "Expected one $apk under $ApkDirectory" }
        Invoke-Adb install -r -t $files[0].FullName
    }
    $log = 'app/build/reports/instrumentation.txt'
    New-Item -ItemType Directory -Force (Split-Path $log) | Out-Null
    $runner = 'net.exyz.app.test/androidx.test.runner.AndroidJUnitRunner'
    $lines = [System.Collections.Generic.List[string]]::new()
    $passed = [System.Collections.Generic.List[string]]::new()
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
                Write-Host "FAIL $currentClass#$currentTest (code $code)"
            }
            if ($code -ne '1') { $currentClass = $null; $currentTest = $null }
        }
        $line
    } | Set-Content -LiteralPath $log
    if ($lines.Count -eq 0 -or
        $lines[-1] -ne 'INSTRUMENTATION_CODE: -1' -or
        ($lines -match '^INSTRUMENTATION_STATUS_CODE: -(1|2)$|^FAILURES!!!|^INSTRUMENTATION_FAILED') -or
        !($lines -match "^OK \($($passed.Count) tests?\)$")) {
        $lines | Select-Object -Last 40 | Write-Host
        throw "Android test run failed or incomplete. See $log"
    }
    Assert-Coverage $classes $passed
}
finally { Pop-Location }
