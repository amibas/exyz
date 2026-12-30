#requires -Version 7.0
[CmdletBinding(DefaultParameterSetName='Jvm')]
param(
    [Parameter(Mandatory, ParameterSetName='Jvm')][string[]]$Jvm,
    [Parameter(Mandatory, ParameterSetName='Compile')][switch]$CompileAndroidTests,
    [Parameter(ParameterSetName='Compile')][switch]$SkipRust,
    [Parameter(Mandatory, ParameterSetName='Lint')][switch]$Lint,
    [Parameter(Mandatory, ParameterSetName='Android')][string[]]$Android,
    [Parameter(Mandatory, ParameterSetName='PoolSmoke')][switch]$PoolSmoke,
    [Parameter(Mandatory, ParameterSetName='SessionSmoke')][switch]$SessionSmoke,
    [Parameter(Mandatory, ParameterSetName='BackupSmoke')][switch]$BackupSmoke,
    [Parameter(Mandatory, ParameterSetName='UpdateSmoke')][switch]$UpdateSmoke,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='PoolSmoke')][Parameter(ParameterSetName='SessionSmoke')][Parameter(ParameterSetName='BackupSmoke')][Parameter(ParameterSetName='UpdateSmoke')]
    [ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(ParameterSetName='Android')][Parameter(ParameterSetName='PoolSmoke')][Parameter(ParameterSetName='SessionSmoke')][Parameter(ParameterSetName='BackupSmoke')][Parameter(ParameterSetName='UpdateSmoke')]
    [string]$ApkDirectory,
    [string]$ResultsDirectory
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/verification.ps1"

. "$PSScriptRoot/android-verification.ps1"

Invoke-VerificationRun $PSCmdlet.ParameterSetName {
    if ($CompileAndroidTests -or $Lint) {
        if ($Lint) { Invoke-Gradle :app:lintDebug -x :app:buildRust }
        elseif ($SkipRust) { Invoke-Gradle :app:compileDebugAndroidTestKotlin -x :app:buildRust }
        else { Invoke-Gradle :app:compileDebugAndroidTestKotlin }
        return
    }
    if ($BackupSmoke) {
        $Android = 'BackupRestoreLibraryTest','BackupRestoreSettingsTest','BackupRestoreRecreationTest',
                   'net.exyz.app.ui.account.BackupRestoreLifetimeTest','BackupRestoreProcessTest','BackupSessionRecoveryTest'
    }
    if ($UpdateSmoke) {
        $Android = 'StartupUpdateSheetTest','UpdateInstallerHandoffTest','UpdateInstallProcessTest','UpdateStatusSectionTest'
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
        $passed = @()
        try {
            Invoke-Gradle :app:cleanTestDebugUnitTest :app:testDebugUnitTest --rerun @filters -x :app:buildRust
        } finally {
            if (Test-Path $results) {
                $passed = @(foreach ($file in Get-ChildItem $results -Filter 'TEST-*.xml') {
                    if ($file.LastWriteTimeUtc -lt $started) { continue }
                    Copy-Item -LiteralPath $file.FullName -Destination $runDir
                    $report = [xml](Get-Content -LiteralPath $file.FullName -Raw)
                    $parsed = Read-JvmResult $report
                    $summary.skipped += $parsed.skipped
                    $summary.failed += $parsed.failed
                    if ($parsed.failedTests) { $summary.failedTests = @($summary.failedTests) + @($parsed.failedTests) }
                    $parsed.passed
                })
            }
            $summary.passed = $passed.Count
        }
        if ($summary.failed) { throw 'JUnit reported failures.' }
        foreach ($name in $classes) {
            if ($name -cnotin $passed) { throw "No passing tests for $name" }
        }
        Write-Host "$($passed.Count) passed across $($summary.classes.Count) requested classes."
        return
    }

    if (!$Serial) {
        $devices = @(adb devices | Select-String '^(emulator-\d+)\s+device$')
        if ($devices.Count -ne 1) { throw 'Select one running test emulator with -Serial emulator-N.' }
        $Serial = $devices[0].Matches[0].Groups[1].Value
    }
    $summary.device = $Serial
    Install-VerificationApks
    Invoke-Instrumentation
}
