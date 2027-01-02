# Verification

For SDK, NDK and Rust prerequisites and the full checks, see [Build locally](../README.md#build-locally). Use PowerShell 7 from the checkout under test. On Windows the verification scripts load the original checkout’s optional `.tools/env.ps1` when `ANDROID_HOME` or `JAVA_HOME` is missing. For direct Gradle or adb commands, load it in the same shell.

```powershell
$main = Split-Path (git rev-parse --path-format=absolute --git-common-dir)
. "$main/.tools/env.ps1"  # only for machines using this local toolchain
```

For unattended runs use `pwsh -NoLogo -NoProfile -NonInteractive -File ./tools/verify.ps1` followed by the same arguments shown below. Bound the caller's wait and retain the command exit code. A completed report with a still-running shell warrants checking child processes and the last output before cancelling only that run. Treat a timeout as an incomplete command.

## Before integrating a ticket

Run `./tools/check-source-integrity.ps1 -Base <integration-ref>` in the ticket checkout. This checks tracked source changes from the merge base through the working tree for NUL bytes and invalid UTF-8. Run without `-Base` for the full CI check. If the script is new on the integration branch, call its absolute path from the ticket checkout. Commit new sources before the check so Git lists them.

For ovnfs tickets, run this from the integration checkout with both full commit IDs.

```powershell
./tools/land-ticket.ps1 -Checkout <name> -Branch <ticket-branch> -Integration <integration-branch> -TicketSha <verified-full-sha> -IntegrationSha <verified-base-full-sha>
```

The command takes the workspace lock, checks source integrity, checkout ownership, clean trees, commits and ancestry, then previews `ovnfs land --dry-run`. It compares affected files with Git blobs in both trees. Only proven CRLF differences can explain a local-edits refusal. It verifies `FETCH_HEAD` and fast-forwards to the exact ticket SHA. Preserve unexplained differences and resolve them before retrying. Exercise the Windows mount with `./tools/land-ticket.test.ps1 -RealOvnfs`.

If integration advanced, merge the latest integration tip into the ticket branch first, resolve conflicts with the interface owner, verify the combined change and fetch the updated SHA. Leave global Git settings and unrelated files untouched.

## Focused checks

```powershell
./tools/verify.ps1 -Jvm PoolSessionCoordinatorTest,PoolBookmarkReadingTest
./tools/verify.ps1 -CompileAndroidTests
./tools/verify.ps1 -CompileAndroidTests -SkipRust
./tools/verify.ps1 -Lint
./tools/verify.ps1 -Android SharedPoolSmokeTest,DownloadsPoolTest
./tools/verify.ps1 -PoolSmoke
./tools/verify.ps1 -SessionSmoke
./tools/verify.ps1 -BackupSmoke
./tools/verify.ps1 -UpdateSmoke
./tools/backup-restore/verify.ps1 -Serial $serial
./tools/update-restore/verify.ps1 -Serial $serial
```

Pass exact class names. Use the full package and class when the Kotlin filename differs or is ambiguous. Each selected class must have a passing test. JVM runs regenerate JUnit XML and skip building Rust. `-CompileAndroidTests -SkipRust` checks Kotlin compilation without building native libraries. Use the full build on a native disk for JNI or packaging changes.

On Windows ovnfs checkouts, the first Gradle build through the verification scripts checks all tracked sources, including files Git reports as unchanged. `./tools/ovnfs-io.test.ps1` exercises short writes, truncation and backing file changes on a disposable mount.

Run `-Lint` once on the integrated changes before pushing. It runs Android debug lint without rebuilding Rust. For session, media eligibility, navigation or reading-record changes, run `-SessionSmoke` on the integrated revision. It exercises account preferences, filtering, redacted Downloads, destination refresh and navigation. Compare the same transitions across affected entry points using the [review guidelines](../CODING_STANDARDS.md).

## Disposable Windows emulator

Reserve one isolated, signed-out emulator per device run. Match CI with an unlocked English API 35 x86_64 image. Install Python 3.11+, PowerShell 7 and `system-images;android-35;default;x86_64`. Load `.tools/env.ps1` first when using the isolated SDK. Set `$id` to a unique run ID.

```powershell
$avd = python -B tools/avd.py launch --run-id $id | ConvertFrom-Json
if ($LASTEXITCODE) { throw 'AVD launch failed' }
try {
    python -B tools/avd.py doctor --run-id $id
    if ($LASTEXITCODE) { throw 'AVD readiness check failed' }
    ./tools/verify.ps1 -UpdateSmoke -Serial $avd.serial
    ./tools/update-restore/verify.ps1 -Serial $avd.serial
} finally {
    python -B tools/avd.py cleanup --run-id $id
    if ($LASTEXITCODE) { throw "Inspect $($avd.directory) before retrying cleanup" }
}
```

Launch chooses a free port pair unless given `--port <even-port>`. Keep the same SDK, Windows user and temporary directory for all commands. Cleanup checks process, port, AVD name and directory ownership. Preserve and report any rejected residue. Each command reserves the device while running. The Backup SAF journey holds the same reservation from creation through cleanup.

If several emulators are running, pass `-Serial` with the assigned emulator ID from `adb devices`. The device modes install the debug app and test APK, then check instrumentation results. Use `-ApkDirectory` only with a matching app and test APK from the same build. CI runs the smoke groups in parallel on separate emulators with the same APK pair and retains a report for each group.

## Parallel verification and reports

Both verification scripts serialize jobs in the same checkout and reserve the selected emulator for exclusive use. Across worktrees, one Gradle build runs at a time by default. To allow more concurrent builds, set the same positive integer `EXYZ_BUILD_SLOTS` in every worker before starting. Direct Gradle and adb calls bypass these locks. The console identifies the process, job and time waiting for a slot. Locks are released on failure or process exit.

Each invocation prints a unique directory under `build/reports/verification/`. Pass `-ResultsDirectory <path>` outside a disposable worktree. Read `summary.json` first. `commit`, `dirty` and `mergeHeads` describe the checkout after taking its workspace lock. `endCommit` and `endDirty` describe it at the end. A HEAD change fails the run. Set `EXYZ_REQUIRE_CLEAN=1` for delivery runs to reject a dirty tree or in-progress merge at either end. Keep input APKs and reports outside tracked paths.

Check `status` even when the failure count is zero. Builds and interrupted test runners can fail before reporting any tests. `failedTests` identifies failing JVM and Android tests by class and method. Use the matching Gradle log, JUnit XML or instrumentation transcript for detail. Keep device diagnostics local to the isolated run.

For verification changes run `./tools/verification.test.ps1`, `./tools/check-source-integrity.test.ps1`, `./tools/land-ticket.test.ps1`, `./tools/remove-worktree.test.ps1` with PowerShell 7 and `python3 -B tools/test_android_evidence.py` and `python3 -B tools/test_avd.py`. These checks run without an Android build. Instrumentation reports distinguish ignored tests from failed assumptions, which JUnit includes in its run total. Both count as skipped. Each requested class still needs an actual pass.

`stageMs` in targeted reports separates workspace, build and device waits from Gradle, installation and instrumentation. Where the command emits a terminal marker, `gradleExit` and `instrumentationExit` measure the tail from that marker to command return. The two Backup phases report their own times. The outer PowerShell process finishes after writing the report.

## App Update

At the first join of changes to shared update handoff state, run `-Jvm AppUpdateViewModelTest,AppUpdateDownloaderTest,ReleaseGatewayTest,SettingsRepositoryTest`, `-UpdateSmoke`, and `tools/update-restore/verify.ps1 -Serial $serial` on the integrated revision. Use one isolated, signed-out API 35 emulator and the same APK pair. CI runs both device commands alongside the existing smoke groups. The update process driver force-stops the app between `prepare` and `reopen`; check both phase transcripts and `processIds` in `summary.json`.

Compare visible state and stored records when a new Release arrives during a save failure, two ViewModels compete, a same-tag replacement restarts offline, a delayed check follows permission denial, or cleanup follows a failed installer launch. Inspect the targeted JVM results for all five cases. The device checks cover both entry points and manual recovery before and after the permission claim.

## Backup recovery

For changes to Backup, credentials or restore coordination, use `-BackupSmoke` and `tools/backup-restore/verify.ps1` on an isolated signed-out emulator. Both accept `-Serial`, `-ApkDirectory` and `-ResultsDirectory`. CI runs both on the Backup group's API 35 emulator with the same APK pair, in parallel with the other groups. The smoke group covers partial commits, guarded retry, session recovery, Activity recreation and explicit close in one process. The separate driver installs once, runs `prepare`, force-stops the debug app, verifies the old PID is gone and runs `reopen`. Check both phase transcripts and `processIds` in `summary.json`.

For the full system file picker journey on Windows, use Python 3.11+, the API 35 default x86_64 SDK image and a matching debug APK.

```powershell
pwsh -NoLogo -NoProfile -NonInteractive -File tools/backup-restore/saf.ps1 -Apk ./app/build/outputs/apk/debug/app-debug.apk
```

This creates its own offline AVD (`-Port` selects a free even port), exports an encrypted Backup, checks rotation, kills the background process and resumes from Recents. It creates a Bookmark Folder through the UI, opens the same file, unlocks again, compares Merge and Replace and verifies the folder survives cancellation. Keep evidence local. Capture UI through `tools/android_evidence.py` to redact password nodes before writing XML, block sensitive screenshots and detect synthetic secrets outside secure fields.

## Shared Pool state

At the first merge joining changes to Pool access, order, navigation or progress, run the affected JVM tests and `-PoolSmoke` on the integrated revision. Report the classes, counts and device separately from compilation.

- For out-of-order responses, cancellation and denial precedence, start at `PoolSessionCoordinatorTest` and its controllable transport.
- For detail, bookmark and Downloads handoffs, use `PoolGalleryFixture` to exercise the real `GalleryApp` route and Room progress. Check what the reader displays and persists after navigation.
- For process recovery on Windows, run `./tools/pool-restore/verify.ps1 -Serial $serial` with the assigned AVD serial. It uses a separate application ID and requires an English API 35 x86_64 image. Record the task ID, PID change and pre-composition Room comparison separately from rotation and Activity recreation. This exercises `GalleryApp` in a test Activity. Check launcher and consent routing separately if affected.

If a recovery check fails, inspect `failedStage`, `stageMs` and `lastRoom` in its summary before rerunning. After installing the isolated fixture, the runner attempts to save its UI hierarchy, screenshot, task information and logs before cleanup. `uiStage` and `screenshotStage` identify the last captured fixture frame when the launcher or Recents was in front.

### Signed-in recovery

Run each scenario separately on the same isolated emulator. The default guest check remains available without `-Policy`.

```powershell
./tools/pool-restore/verify.ps1 -Serial $serial -Policy Changed
./tools/pool-restore/verify.ps1 -Serial $serial -Policy Eligible
./tools/pool-restore/verify.ps1 -Serial $serial -Policy Denied
```

Each run installs a fresh fixture. After the reader settles on Post 12 and requests Post 13, the script backgrounds the task, kills the process and resumes the retained task from Recents. The new process reads Room and the confirmed filter before session bootstrap. The script compares every automatic redisplay, recovery and retry snapshot with `PreKillRoom`, including `updatedAt`. Where access permits, it then taps Previous and checks that `AfterPrevious` records a new settlement on Post 11.

The fixture uses a synthetic account, a local image and controlled Site responses. It fails the first settings request in the new process, checks the cached notice and withholds full preferences. A controlled network recovery event reaches the active Site session through `SiteSessionHost`. A second event and Retry overlap that request. `Changed` requires the new blacklist to hide Post 12. `Eligible` changes the same rule while Post 12 remains readable. `Denied` requires the cached filter to be removed and the reader to stay closed on an offline retry. Device connectivity stays unchanged. `-Offline` affects only Gradle.

## Linked Git worktrees

On Windows choose a short sibling path such as `E:/wt/149-157` to leave space for generated Kotlin filenames. From the integration checkout, remove only a merged ticket’s clean linked worktree with its exact branch names.

```powershell
./tools/remove-worktree.ps1 -Path E:/wt/149-157 -Branch impl/149-157 -Integration feat/149-pool-reading
```

If removal fails, check both `git worktree list` and the path on disk. Preserve unknown files and report leftovers. The cleanup command keeps branch refs.
