# Research: Android Background Download Engines and WorkManager Transfer Constraints (API 26–37)

- **Ticket**: [Research Android background download engines and WorkManager transfer constraints on API 26–37](https://github.com/amibas/exyz/issues/85)
- **Map**: [Android Client Reliability and Structural Evolution](https://github.com/amibas/exyz/issues/83)
- **Date**: 2026-12-26
- **Exyz baseline**: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`, AGP `9.5.3`, Kotlin `2.5.0`, OkHttp already bundled (via Coil `2.7.0`, `exyzHttpClient` in `ExyzApp.kt`), `WorkManager` not yet added. Must uphold `ADR-0001` (Private Download Storage default + Public Storage option) and `ADR-0003` (Room-only offline **Notes**).

---

## 1. Current Exyz Download Architecture (Code Audit)

- **`DownloadEngine.kt` (1,023 lines)** already separates `DownloadStore`, `DownloadStorage`, and `DownloadTransfer`, and coordinates batch **Pool** queues, media-header validation (`hasValidMediaHeader`), and `_staging` → final-directory relocation for Private Storage.
- **`AndroidDownloadTransfer` (`DownloadTransfer.kt`)** delegates exclusively to `android.app.DownloadManager`:
  - Sends **only** `User-Agent: EXYZ_USER_AGENT` — **no site API credentials** and **no site API rate-limiter coupling** (e621 and Blep media files are served directly from static CDN URLs).
  - Sets `VISIBILITY_HIDDEN` when `request.showNotification == false`, yet `AndroidManifest.xml` does **not** declare `android.permission.DOWNLOAD_WITHOUT_NOTIFICATION` (which causes `SecurityException` on strict Android builds when hidden visibility is requested).
- **Zero background execution hooks**: `AndroidManifest.xml` registers no `BroadcastReceiver`, no `Service`, and no `WorkManager` worker. `GalleryApp.kt:213-227` advances queued downloads and promotes finished `_staging` files **only** inside a `LifecycleResumeEffect` polling loop (`delay(450)` → `Downloads.sync(context, activeOnly = true)`). Backgrounding the app stalls multi-**Post** / **Pool** queues and delays `_staging` finalization until the user reopens Exyz.
- **`AndroidDownloadStorage.writePublicDownload` (`DownloadStorage.kt:280-315`)** already implements atomic `MediaStore.Downloads` publishing with `IS_PENDING = 1` → `0` on API 29+ (cleaning up unfinished rows on failure) and `MediaScannerConnection.scanFile` on API 26–28.

---

## 2. Android Platform Constraints (API 26–37, `targetSdk = 37`)

### A. `WorkManager` (`androidx.work:work-runtime:2.12.0`)
- Latest stable on Google Maven: **`2.12.0`** (published 2026-09-23; KTX APIs are merged into `work-runtime` / available via `work-runtime-ktx:2.12.0`).
- **Standard `CoroutineWorker`**: Guaranteed ~10-minute execution window per run; supports `NetworkType.CONNECTED` / `UNMETERED` (`wifiOnly` preference), `requiresStorageNotLow`, exponential backoff, unique work queues (`ExistingWorkPolicy`), and `setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)` for immediate start.
- **Long-running workers (`setForeground(ForegroundInfo)`)**:
  - Backed by `androidx.work.impl.foreground.SystemForegroundService` (must declare `android:foregroundServiceType="dataSync"` + `<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>` + `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC"/>`).
  - **Android 13+ (`API 33+`)**: Showing the progress notification requires `POST_NOTIFICATIONS` permission; if denied, the foreground service still runs (notification suppressed by OS), though users won't see progress or cancel actions.
  - **Android 15+ (`targetSdk >= 35`) 6-hour `dataSync` timeout**: All `dataSync` foreground services share a **6-hour total runtime limit per 24-hour period** while backgrounded. At 6 hours, Android calls `Service.onTimeout(int, int)` and throws `RemoteServiceException` if the service does not stop within a few seconds; subsequent background starts throw `ForegroundServiceStartNotAllowedException` until the user brings the app to the foreground (which resets the 6-hour timer).
  - **Android 16+ (`API 36+`) JobScheduler quota interaction**: Official Android docs explicitly warn that starting with Android 16, `WorkManager` long-running workers (even when using `setForeground`) still run under `JobScheduler` and can exhaust the app's job quota if held open continuously for very long durations.

### B. User-Initiated Data Transfer (UIDT) Jobs (`API 34+`)
- Introduced in Android 14 (`JobInfo.Builder.setUserInitiated(true)` + `RUN_USER_INITIATED_JOBS` + `JobService.setNotification()`).
- **Advantages**: Starts immediately on user action, requires a visible notification, is **exempt from App Standby Bucket / ordinary job quotas**, and is **not subject to the 6-hour `dataSync` FGS timeout**.
- **Constraints**:
  1. **Not exposed in `WorkManager`** (official `data-transfer-options` docs explicitly confirm `setUserInitiated` is `JobScheduler`-only).
  2. **API 34+ only**: Exyz (`minSdk = 26`) still needs a `WorkManager` implementation for API 26–33.
  3. **Foreground-only scheduling**: Can only be scheduled while the app is visible (or meets strict background-activity-start exemptions); background retries after process death or network loss are rescheduled by `JobScheduler` only if the job was already accepted, and user tapping **Stop** in Task Manager kills the process immediately without calling `onStopJob()`.

### C. Retaining `android.app.DownloadManager` + `ACTION_DOWNLOAD_COMPLETE`
- Adding a manifest `BroadcastReceiver` for `DownloadManager.ACTION_DOWNLOAD_COMPLETE` + enqueuing a short `WorkManager` reconciliation worker fixes the immediate "app in background doesn't advance the queue" symptom, **but leaves structural `DownloadManager` issues intact**:
  - **Private Storage `_staging` indirection**: `DownloadManager` writes to app-external download paths managed by the system provider, forcing Exyz's `_staging` → relocate + `.nomedia` + orphan-reconciliation dance in `DownloadEngine.kt`.
  - **No resumable `.part` control or deterministic retry**: Pause/retry semantics, `429`/CDN error codes, and byte-level `Range` resume are opaque and vary across OEM ROMs (MIUI/HyperOS, ColorOS, OneUI throttle or fail hidden `DownloadManager` rows unpredictably).
  - **Progress/speed still requires cursor polling**: `DownloadManager` emits no push progress callbacks; live UI progress requires polling `DownloadManager.query()`.
  - **`VISIBILITY_HIDDEN` permission trap**: Hiding notifications requires `DOWNLOAD_WITHOUT_NOTIFICATION`, whereas Android's own `DownloadManager` docs now direct apps toward `MediaStore.Downloads` + app-managed transfers.

**Sources**:
- [Google Maven: `androidx.work:work-runtime`](https://dl.google.com/dl/android/maven2/androidx/work/work-runtime/maven-metadata.xml)
- [Android Developers: Data Transfer Background Task Options](https://developer.android.com/develop/background-work/background-tasks/data-transfer-options)
- [Android Developers: Support for Long-Running Workers](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running)
- [Android Developers: User-Initiated Data Transfer (UIDT)](https://developer.android.com/develop/background-work/background-tasks/uidt)
- [Android Developers: Foreground Service Timeouts (`dataSync` 6-hour limit)](https://developer.android.com/develop/background-work/services/fgs/timeout)
- [Android Developers: `DownloadManager` API Reference](https://developer.android.com/reference/android/app/DownloadManager)

---

## 3. Custom Transfer Kernel: Kotlin `OkHttp` vs Rust `reqwest`

| Factor | Kotlin `OkHttp` (in-process) | Rust `reqwest` (via `android-bridge`) |
| --- | --- | --- |
| **Existing footprint** | Already bundled via Coil `2.7.0`; `exyzHttpClient` in `ExyzApp.kt` already sets `EXYZ_USER_AGENT`. Zero APK growth. | `reqwest` already in `libexyz_bridge.so`, but needs new streaming/file-IO JNI endpoints and callback plumbing. |
| **Auth / rate-limiter sharing** | Media downloads hit static CDN URLs with **no site API auth** and **no API rate-limit bucket** (`DownloadTransfer.kt:71`). Sharing Rust API limiters is unnecessary. | Only beneficial if media downloads required authenticated site API cookies/rate limits or cross-platform `exyz-core` reuse (explicitly Out of Scope). |
| **Resumable `.part` (`Range` / `If-Range` / `ETag`)** | Standard HTTP headers on `OkHttp` `Request`, streaming directly to `FileOutputStream(partFile, append = true)` with `206 Partial Content` / `200 OK` handling and `416` recovery. | Equivalent in Rust, but must cross JNI to report progress and coordinate with Android `ContentResolver`/`MediaStore`. |
| **Cancellation & live progress** | `Call.cancel()` wired directly to coroutine cancellation; throttled byte counters emit directly into `MutableStateFlow` for UI speed/progress without polling or JNI callbacks. | Requires JNI callback objects or polling over JNI to stream progress/speed into Kotlin `StateFlow`. |
| **Testability** | Pure JVM unit tests with `MockWebServer` / fake transfer seam — runs in milliseconds under `:app:testDebugUnitTest`. | Requires Rust tests + JNI integration seam. |

---

## 4. Storage Commit Paths (`ADR-0001` & `ADR-0003`)

With an app-owned streaming transfer (`OkHttp`), **both** storage modes become clean and eliminate `_staging` orphans:

1. **Private Storage (`ADR-0001` default — `Download/Exyz/` + `.nomedia`)**:
   - Stream into `<final-dir>/.<name>.part` (ensuring `.nomedia` exists first).
   - Verify media magic header (`hasValidMediaHeader`) and expected `Content-Length` (when provided).
   - Atomically `renameTo` final path on the same filesystem — zero `_staging` folder, zero cross-directory copy/delete races.
2. **Public Storage (`ADR-0001` optional — `Downloads` / `Pictures` / `Movies`)**:
   - **API 29+**: Stream into app-private `.part` first (enabling clean `Range` resume across process restarts without dangling `MediaStore` rows), verify header, then commit into the target `MediaStore` collection (`MediaStore.Downloads` / `MediaStore.Images` / `MediaStore.Video` matching `DownloadLocation`) with `IS_PENDING = 1` → copy → `IS_PENDING = 0` (reusing the exact pattern already proven in `AndroidDownloadStorage.writePublicDownload`), then delete `.part`.
   - **API 26–28**: Write `.part` in target public directory (or private cache → copy/rename), verify, rename to final filename, and call `MediaScannerConnection.scanFile`.
3. **Offline Notes (`ADR-0003`)**:
   - Room-only offline **Notes** stay cleanly decoupled: the worker (or post-completion hook) persists downloaded media state first and triggers `OfflineNotesCoordinator` / `OfflineNotesRepository` to fetch & store **Notes** in Room without writing any sidecar files.

---

## 5. Comparison Matrix

| Criterion | Option 1: Keep `DownloadManager` + `ACTION_DOWNLOAD_COMPLETE` + WorkManager reconcile | Option 2: `WorkManager` (`2.12.0`) + Kotlin `OkHttp` (optional API 34+ UIDT later) | Option 3: `WorkManager` + Rust `reqwest` |
| --- | --- | --- | --- |
| **Fixes background Pool queue stalling** | Partially (depends on OEM `ACTION_DOWNLOAD_COMPLETE` delivery & `DownloadManager` wake) | **Yes** — WorkManager drains queued **Posts** reliably across background/reboots | **Yes** |
| **Eliminates `_staging` & OEM `DownloadManager` quirks** | **No** | **Yes** (direct `.part` → atomic rename / `IS_PENDING`) | **Yes** |
| **Resumable `.part` + exact pause/retry/error reporting** | **No** | **Yes** | **Yes** |
| **Android 15/16 `dataSync` 6h & job-quota safety** | Exempt (system process) | Safe when chunked per-**Post** (each short slice checkpoints `.part` + store; `setForeground(dataSync)` only while actively draining, stops immediately on `onTimeout`/idle); UIDT (`API 34+`) available as an opt-in upgrade if multi-hour unattended transfers ever exceed quota | Same OS constraints as Option 2 |
| **Implementation complexity & maintenance** | Low (band-aid) | **Medium** — reuses `OkHttp`, `DownloadEngine` seams, and existing `MediaStore` `IS_PENDING` code | High (new JNI streaming/progress bridge for zero Android-only gain) |

---

## 6. Recommendation for [Android Client Reliability and Structural Evolution](https://github.com/amibas/exyz/issues/83)

Adopt **Option 2: `WorkManager` (`androidx.work:work-runtime:2.12.0`) + Kotlin `OkHttp` streaming transfer engine** (replacing `DownloadManager` behind `DownloadEngine`'s existing `DownloadTransfer` boundary), with two explicit Android 15–17 guardrails:

1. **Chunked per-Post checkpointing + `.part` resume**: Drain the queue sequentially (or with bounded concurrency) inside a single unique `WorkManager` chain (`ExistingWorkPolicy.KEEP` / `APPEND_OR_REPLACE`) where each **Post** writes to `.part`, verifies its media header, commits atomically (`ADR-0001`), and persists state to `DownloadStore` before starting the next item. If Android stops the worker (10-minute normal slice, Android 16 job quota, or `dataSync` `onTimeout`), `WorkManager` retries seamlessly from the `.part` byte offset via `Range` + `If-Range`.
2. **Notification & FGS discipline**: Use `setForeground(ForegroundInfo(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC))` only while active transfers are running (releasing immediately when the queue drains or pauses), handle `POST_NOTIFICATIONS` gracefully on API 33+, and defer a separate `JobScheduler` UIDT (`API 34+`) path unless real-world multi-hour **Pool** batches ever hit Android 15/16 quotas.
3. **ADR**: Replacing `DownloadManager` with `WorkManager` + `OkHttp` meets all three ADR criteria (hard to reverse, non-obvious OS quota/FGS trade-offs, and revisits an option previously deferred in `ADR-0001`), so record it as `ADR-0006` once decided in [Decide background download queue and transfer engine architecture](https://github.com/amibas/exyz/issues/87).
