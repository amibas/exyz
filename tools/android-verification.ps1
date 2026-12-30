# AndroidJUnitRunner counts failed assumptions in OK (N tests), but excludes ignored tests.
function Read-InstrumentationResult([string[]]$Lines, [string[]]$Classes) {
    $passed = [Collections.Generic.List[string]]::new()
    $failedTests = [Collections.Generic.List[string]]::new()
    $class = $test = $started = $null
    $failed = $ignored = $assumptions = 0
    $total = $null
    $invalid = $false
    foreach ($line in $Lines) {
        switch -Regex ($line) {
            '^INSTRUMENTATION_STATUS: class=(.+)$' { $class = $Matches[1] }
            '^INSTRUMENTATION_STATUS: test=(.+)$' { $test = $Matches[1] }
            '^INSTRUMENTATION_STATUS_CODE: (-?\d+)$' {
                $code = [int]$Matches[1]
                $name = "$class#$test"
                if ($code -eq 1) {
                    if ($started -or !$class -or !$test) { $invalid = $true }
                    $started = $name
                } elseif ($code -ne 2) {
                    if (!$class -or !$test -or ($code -ne -3 -and $started -cne $name)) { $invalid = $true }
                    switch ($code) {
                        0  { $passed.Add($class); Write-Host "PASS $(Format-FailedTest $class $test)" }
                        -3 { $ignored++ }
                        -4 { $assumptions++ }
                        default {
                            $failed++
                            if ($class -and $test) {
                                $label = Format-FailedTest $class $test
                                $failedTests.Add($label)
                                Write-Host "FAIL $label (code $code)"
                            }
                        }
                    }
                    $started = $null
                }
                $class = $test = $null
            }
            '^OK \((\d+) tests?\)$' { $total = [int]$Matches[1] }
            '^(FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_RESULT: shortMsg=)' { $invalid = $true }
        }
    }
    $missing = @($Classes | Where-Object { $_ -cnotin $passed })
    $errorMessage = if ($failed -or $invalid -or $started -or !$Lines -or
        $Lines[-1] -ne 'INSTRUMENTATION_CODE: -1' -or $total -ne ($passed.Count + $assumptions)) {
        'Android test run failed or incomplete.'
    } elseif ($missing) { "No passing tests for $($missing -join ', ')" }
    [pscustomobject]@{
        passed = $passed.Count
        failed = $failed
        skipped = $ignored + $assumptions
        failedTests = $failedTests.ToArray()
        error = $errorMessage
    }
}

function Invoke-Adb {
    & adb -s $Serial @args
    if ($LASTEXITCODE) { throw "adb failed ($LASTEXITCODE)" }
}

# The enclosing verification run owns both locks through all instrumentation phases.
function Install-VerificationApks {
    if ((Invoke-Adb shell getprop ro.kernel.qemu) -ne '1') { throw 'Use an isolated Android emulator.' }
    $directory = $ApkDirectory
    if (!$directory) {
        $abi = Invoke-Adb shell getprop ro.product.cpu.abi
        Invoke-Gradle :app:assembleDebug :app:assembleDebugAndroidTest "-PrustAbis=$abi" -PrustProfile=debug
        $directory = 'app/build/outputs/apk'
    }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $locks.device = Enter-VerificationLock -Name "device-$Serial" -Task $summary.mode
    $summary.stageMs.deviceWait = $clock.ElapsedMilliseconds
    $clock.Restart()
    foreach ($apk in 'app-debug.apk','app-debug-androidTest.apk') {
        $files = @(Get-ChildItem -LiteralPath $directory -Recurse -File -Filter $apk)
        if ($files.Count -ne 1) { throw "Expected one $apk under $directory" }
        Invoke-Adb install -r -t $files[0].FullName
    }
    $summary.stageMs.install = $clock.ElapsedMilliseconds
}

function Invoke-Instrumentation([string]$Phase, [string]$ProcessArgument = 'backupProcess') {
    $runner = 'net.exyz.app.test/androidx.test.runner.AndroidJUnitRunner'
    $options = @('-e', 'class', ($summary.classes -join ','))
    $name = 'instrumentation'
    if ($Phase) {
        $options += @('-e', $ProcessArgument, $Phase)
        $name = $Phase
    }
    $log = Join-Path $runDir "$name.txt"
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $terminal = $null
    try {
        Invoke-Adb shell am instrument -w -r @options $runner | ForEach-Object {
            if ($_ -match '^INSTRUMENTATION_CODE: ') { $terminal = $clock.ElapsedMilliseconds }
            $_
        } | Set-Content -LiteralPath $log
    } finally {
        $elapsed = $clock.ElapsedMilliseconds
        $summary.stageMs[$name] = $terminal ?? $elapsed
        if ($null -ne $terminal) { $summary.stageMs["${name}Exit"] = $elapsed - $terminal }
    }
    $lines = @(Get-Content -LiteralPath $log)
    $result = Read-InstrumentationResult $lines $summary.classes
    $summary.passed += $result.passed
    $summary.failed += $result.failed
    $summary.skipped += $result.skipped
    $summary.failedTests += $result.failedTests
    if ($result.error) { throw "$($result.error) See $log" }
    Write-Host "$name passed $($result.passed), skipped $($result.skipped)."
    if ($Phase) {
        $marker = @($lines -match "^INSTRUMENTATION_STATUS: ${ProcessArgument}Pid=[1-9]\d*$")
        if ($marker.Count -ne 1) { throw "Missing or ambiguous process ID in $log" }
        $summary.processIds[$Phase] = [int]($marker[0] -split '=')[1]
    }
}
