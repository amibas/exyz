# Verification

For SDK, NDK and Rust prerequisites and the full checks, see [Build locally](../README.md#build-locally). Use PowerShell 7 from the checkout under test. On Windows the verification scripts load the original checkout’s optional `.tools/env.ps1` when `ANDROID_HOME` or `JAVA_HOME` is missing. For direct Gradle or adb commands, load it in the same shell.

```powershell
$main = Split-Path (git rev-parse --path-format=absolute --git-common-dir)
. "$main/.tools/env.ps1"  # only for machines using this local toolchain
```

## Focused checks

```powershell
./tools/verify.ps1 -Jvm PoolSessionCoordinatorTest,PoolBookmarkReadingTest
./tools/verify.ps1 -CompileAndroidTests
./tools/verify.ps1 -Lint
./tools/verify.ps1 -Android SharedPoolSmokeTest,DownloadsPoolTest
./tools/verify.ps1 -PoolSmoke
./tools/verify.ps1 -SessionSmoke
```

Pass exact class names. Use the full package and class when the Kotlin filename differs or is ambiguous. Each selected class must have a passing test. JVM runs regenerate JUnit XML and skip building Rust. Use the full build for JNI or packaging changes. `-CompileAndroidTests` checks compilation only.

Run `-Lint` once on the integrated changes before pushing. It runs Android debug lint without rebuilding Rust. For session, media eligibility, navigation or reading-record changes, run `-SessionSmoke` on the integrated revision. It exercises account preferences, filtering, redacted Downloads, destination refresh and navigation. Compare the same transitions across affected entry points using the [review guidelines](../CODING_STANDARDS.md).

Reserve one isolated, signed-out emulator per device run. Match CI with an unlocked English API 35 x86_64 image. If several emulators are running, pass `-Serial` with the assigned emulator ID from `adb devices`. The device modes install the debug app and test APK, then check instrumentation results. Use `-ApkDirectory` only with a matching app and test APK from the same build. CI runs both smoke groups with the same APK pair and emulator and retains separate reports.

## Parallel verification and reports

Both verification scripts serialize jobs in the same checkout and reserve the selected emulator for exclusive use. Across worktrees, one Gradle build runs at a time by default. To allow more concurrent builds, set the same positive integer `EXYZ_BUILD_SLOTS` in every worker before starting. Direct Gradle and adb calls bypass these locks. The console identifies the process, job and time waiting for a slot. Locks are released on failure or process exit.

Each invocation prints a unique directory under `build/reports/verification/`. Pass `-ResultsDirectory <path>` to keep results outside a disposable worktree. Read `summary.json` first for the commit, mode, status, elapsed time and device. The test runner includes class names, passed, failed and skipped counts. A failed build or interrupted runner can have zero failed test cases, so check the status. Use the matching Gradle log, JUnit XML or `instrumentation.txt` for detail. Keep device diagnostics local to the isolated run.

For changes to verification tooling, run `./tools/verification.test.ps1` and `./tools/remove-worktree.test.ps1` with PowerShell 7. They exercise scheduling and cleanup without a device or an Android build.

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
