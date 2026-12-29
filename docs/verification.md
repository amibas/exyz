# Verification

For SDK, NDK and Rust prerequisites and the full checks, see [Build locally](../README.md#build-locally). Use PowerShell 7 from the checkout under test. The optional Windows toolchain lives in the original checkout’s ignored `.tools` directory. In a linked worktree, load it in the same shell before running Gradle or adb.

```powershell
$main = Split-Path (git rev-parse --path-format=absolute --git-common-dir)
. "$main/.tools/env.ps1"  # only for machines using this local toolchain
```

## Focused checks

```powershell
./tools/verify.ps1 -Jvm PoolSessionCoordinatorTest,PoolBookmarkReadingTest
./tools/verify.ps1 -CompileAndroidTests
./tools/verify.ps1 -Android SharedPoolSmokeTest,DownloadsPoolTest
./tools/verify.ps1 -PoolSmoke
```

Pass exact class names. Use the full package and class when the Kotlin filename differs or is ambiguous. Each selected class must have a passing test. JVM runs regenerate JUnit XML and skip building Rust. Use the full build for JNI or packaging changes. `-CompileAndroidTests` checks compilation only.

Reserve one isolated, signed-out emulator per device run. Match CI with an unlocked English API 35 x86_64 image. If several emulators are running, pass `-Serial` with the assigned emulator ID from `adb devices`. The device modes install the debug app and test APK, then check instrumentation results. Use `-ApkDirectory` only with a matching app and test APK from the same build. See `app/build/reports/instrumentation.txt` for the latest runner output.

## Shared Pool state

At the first merge joining changes to Pool access, order, navigation or progress, run the affected JVM tests and `-PoolSmoke` on the integrated revision. Report the classes, counts and device separately from compilation.

- For out-of-order responses, cancellation and denial precedence, start at `PoolSessionCoordinatorTest` and its controllable transport.
- For detail, bookmark and Downloads handoffs, use `PoolGalleryFixture` to exercise the real `GalleryApp` route and Room progress. Check what the reader displays and persists after navigation.
- For process recovery on Windows, run `./tools/pool-restore/verify.ps1 -Serial $serial` with the assigned AVD serial. It uses a separate application ID and requires an English API 35 x86_64 image. Record the task ID, PID change and pre-composition Room comparison separately from rotation and Activity recreation. This exercises `GalleryApp` in a test Activity. Check launcher and consent routing separately if affected.

## Linked Git worktrees

On Windows choose a short sibling path such as `E:/wt/149-157` to leave space for generated Kotlin filenames. From the integration checkout, remove only a merged ticket’s clean linked worktree with its exact branch names.

```powershell
./tools/remove-worktree.ps1 -Path E:/wt/149-157 -Branch impl/149-157 -Integration feat/149-pool-reading
```

If removal fails, check both `git worktree list` and the path on disk. Preserve unknown files and report leftovers. The cleanup command keeps branch refs.
