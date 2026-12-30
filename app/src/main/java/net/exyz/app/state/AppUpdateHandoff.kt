package net.exyz.app.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.data.AppRelease
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.ReleaseFailure
import net.exyz.app.data.ReleaseVersion
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateCheckState
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.data.decodeCachedRelease
import net.exyz.app.data.isRateLimitBackoffActive
import net.exyz.app.data.embeddedCandidateSha256
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the verified APK from finalization through persistence, permission and installer handoff. */
internal class AppUpdateHandoff(
    private val store: SettingsRepository,
    private val scope: CoroutineScope,
    installedVersion: String,
    private val verifyCachedApk: suspend (File, Long, String, String) -> Boolean,
    private val findCandidateApk: ((String?) -> File?)?,
    private val cleanupStaleFiles: suspend (String?) -> Unit,
    private val apkCache: AppUpdateDownloader?,
    private val canRequestPackageInstalls: () -> Boolean,
    private val installHost: UpdateInstallHost?,
    private val _status: MutableStateFlow<UpdateStatus>,
    private val _permissionDenied: MutableStateFlow<Boolean>,
    private val actionMutex: Mutex,
    private val fetchLatest: suspend (etag: String?, cachedReleaseJson: String?) -> ReleaseCheckResult,
    private val clock: () -> Long,
    private val onChecked: (Long) -> Unit,
    private val onRetryOffer: suspend (AppRelease, String?) -> Unit,
    private val onRateLimit: (Long?) -> Unit,
) {
    private val installed = ReleaseVersion.parse(installedVersion)
    private val apkActionInFlight = AtomicBoolean(false)
    private val hostLock = Any()
    private var attachedHost: UpdateInstallHost? = installHost
    private var hostGeneration = 0L
    private var unsavedSnapshot: Snapshot? = null
    private var recoverySave: Pair<AppRelease, File>? = null
    @Volatile private var currentRelease: AppRelease? = null
    @Volatile private var releaseEpoch = 0L
    @Volatile private var openedSettingsFor: UpdateStatus.PermissionRequired? = null

    fun observeRelease(release: AppRelease) {
        val previous = currentRelease
        if (previous != null && !previous.samePackage(release)) {
            openedSettingsFor = null
            recoverySave = null
        }
        currentRelease = release
        apkCache?.retainRelease(release.takeIf { installed != null && it.version > installed })
        releaseEpoch++
    }

    fun isCurrentRelease(release: AppRelease): Boolean =
        currentRelease?.samePackage(release) == true

    private fun matchesOpenedSettings(release: AppRelease, apkFile: File): Boolean {
        val active = openedSettingsFor ?: return false
        return active.release.samePackage(release) && active.apkFile == apkFile
    }

    val saveFailure: UpdateStatus.Failed?
        get() = (_status.value as? UpdateStatus.Failed)?.takeIf { it.reason is UpdateFailureReason.SaveFailed }

    private data class Snapshot(val json: String, val etag: String?, val checkedAt: Long)

    private sealed interface WriteOutcome {
        data class Saved(val state: UpdateCheckState) : WriteOutcome
        data object Rejected : WriteOutcome
        data object Failed : WriteOutcome
    }

    private suspend fun <T> onIo(block: () -> T): T =
        if (apkCache != null) withContext(Dispatchers.IO) { block() } else block()

    private fun launchApkAction(
        onComplete: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (!apkActionInFlight.compareAndSet(false, true)) return
        val job = scope.launch(start = CoroutineStart.LAZY) { block() }
        job.invokeOnCompletion {
            onComplete?.invoke()
            apkActionInFlight.set(false)
        }
        job.start()
    }

    fun captureHostGeneration(): Long = synchronized(hostLock) { hostGeneration }

    private fun visibleHostFor(expectedGeneration: Long): UpdateInstallHost? = synchronized(hostLock) {
        attachedHost?.takeIf { hostGeneration == expectedGeneration }
    }

    fun attachInstallHost(host: UpdateInstallHost) {
        synchronized(hostLock) {
            if (attachedHost !== host) {
                attachedHost = host
                hostGeneration++
            }
        }
    }

    fun detachInstallHost(host: UpdateInstallHost) {
        synchronized(hostLock) {
            if (attachedHost === host) {
                attachedHost = null
                hostGeneration++
            }
        }
    }

    suspend fun applyReleaseCheck(
        local: UpdateCheckState,
        release: AppRelease,
        etag: String?,
        cachedJson: String,
        checkedAtMillis: Long,
    ) {
        if (!isCurrentRelease(release) || saveFailure?.release?.samePackage(release) == true) return
        val latest = store.readUpdateCheckState()
        val latestRelease = decodeCachedRelease(latest.cachedUpdateReleaseJson)
        if (latest.cachedUpdateReleaseJson != local.cachedUpdateReleaseJson &&
            latestRelease != null && !latestRelease.samePackage(release)
        ) return
        val previous = (_status.value as? UpdateStatus.Failed)?.takeIf { it.release?.samePackage(release) == true }
        val pending = latest.pendingInstallApkPath?.takeIf {
            installed != null && release.version > installed && latest.pendingInstallTag == release.tag
        }?.let(::File)
        val rejection = pending?.let { rejectionReason(release, it) }
        val matchingPending = pending?.takeIf { rejection == null }
        if (!isCurrentRelease(release)) return
        val saveOutcome = persistSnapshot(
            release = release,
            etag = etag,
            cachedJson = cachedJson,
            checkedAtMillis = checkedAtMillis,
            pendingOverride = matchingPending,
            replacePending = true,
            expectedSnapshot = local.cachedUpdateReleaseJson,
            observedPending = latest.pendingInstallTag to latest.pendingInstallApkPath,
        )
        if (saveOutcome == WriteOutcome.Rejected || !isCurrentRelease(release)) return
        val saved = (saveOutcome as? WriteOutcome.Saved)?.state
        unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
        if (matchingPending == null) _permissionDenied.value = false
        val activeSettingsRequest = matchingPending?.let { pendingFile ->
            openedSettingsFor?.takeIf { it.release.samePackage(release) && it.apkFile == pendingFile }
        }
        _status.value = when {
            installed == null -> UpdateStatus.Failed(UpdateFailureReason.InvalidRelease, release)
            release.version <= installed -> {
                cleanupStaleFiles(null)
                if (!isCurrentRelease(release)) return
                _permissionDenied.value = false
                openedSettingsFor = null
                UpdateStatus.Current
            }
            matchingPending == null -> {
                openedSettingsFor = null
                when {
                    rejection != null && hasMatchingDurableSnapshot(latest, release) -> UpdateStatus.Failed(rejection, release)
                    previous?.reason == UpdateFailureReason.PackageMissing || previous?.reason == UpdateFailureReason.IntegrityMismatch ->
                        previous.copy(release = release)
                    else -> UpdateStatus.Available(release)
                }
            }
            saved == null -> UpdateStatus.Failed(
                UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), release, matchingPending,
            )
            activeSettingsRequest != null && latest.pendingInstallAwaitingPermission -> activeSettingsRequest
            previous?.apkFile == matchingPending -> previous.copy(release = release)
            (latest.pendingInstallAwaitingPermission || _permissionDenied.value) && !canRequestPackageInstalls() ->
                UpdateStatus.PermissionRequired(release, matchingPending)
            else -> {
                _permissionDenied.value = false
                UpdateStatus.ReadyToInstall(release, matchingPending)
            }
        }
    }

    suspend fun downloadReady(
        release: AppRelease,
        file: File,
        expectedHostGeneration: Long = captureHostGeneration(),
    ) {
        if (!isCurrentRelease(release)) return
        if (unsavedSnapshot != null || !hasMatchingDurableSnapshot(store.readUpdateCheckState(), release)) {
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot),
                release = release,
                apkFile = file,
            )
            return
        }
        persistAndContinue(release, file, expectedHostGeneration)
    }

    fun retrySave(failure: UpdateStatus.Failed) {
        val release = failure.release ?: return
        val file = failure.apkFile ?: return
        if (failure.reason == UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionClaim)) {
            continueInstallation(failure, release, file)
            return
        }
        if (recoverySave == (release to file)) {
            retryRecoverySave(failure, release, file)
            return
        }
        val expectedHostGeneration = captureHostGeneration()
        launchApkAction {
            var verifying: UpdateStatus.Verifying? = null
            var expectedEpoch = 0L
            val local = actionMutex.withLock {
                if (_status.value !== failure || !isCurrentRelease(release)) return@withLock null
                val state = store.readUpdateCheckState()
                if (isRateLimitBackoffActive(state.updateRateLimitResetAtMillis, clock())) {
                    onRateLimit(state.updateRateLimitResetAtMillis)
                    return@withLock null
                }
                expectedEpoch = releaseEpoch
                verifying = UpdateStatus.Verifying(release).also { _status.value = it }
                state
            } ?: return@launchApkAction

            val result = fetchLatest(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
            actionMutex.withLock {
                if (_status.value !== verifying || releaseEpoch != expectedEpoch || !isCurrentRelease(release)) return@withLock
                val applied = applySaveRetryResult(
                    failure, release, file, result, clock(), expectedHostGeneration, local.cachedUpdateReleaseJson,
                )
                if (applied && (result is ReleaseCheckResult.Fetched || result is ReleaseCheckResult.NotModified)) {
                    currentRelease?.let { onRetryOffer(it, store.readUpdateCheckState().skippedUpdateVersion) }
                }
            }
        }
    }

    private fun retryRecoverySave(failure: UpdateStatus.Failed, release: AppRelease, file: File) {
        launchApkAction {
            actionMutex.withLock {
                if (_status.value !== failure || !isCurrentRelease(release)) return@withLock
                if (!verifyPendingApk(release, file)) {
                    recoverySave = null
                    return@withLock
                }
                if (!isCurrentRelease(release)) {
                    recoverySave = null
                    return@withLock
                }
                val snapshot = unsavedSnapshot
                if (snapshot != null) {
                    if (persistSnapshot(release, snapshot.etag, snapshot.json, snapshot.checkedAt) !is WriteOutcome.Saved) {
                        return@withLock
                    }
                    if (!isCurrentRelease(release)) {
                        recoverySave = null
                        return@withLock
                    }
                    unsavedSnapshot = null
                }
                val saved = persistPendingInstall(
                    release.tag, file.absolutePath, awaitingPermission = false, expectedRelease = release,
                )
                if (saved !is WriteOutcome.Saved) {
                    if (!isCurrentRelease(release)) {
                        recoverySave = null
                        return@withLock
                    }
                    if (saved == WriteOutcome.Failed) {
                        _status.value = UpdateStatus.Failed(
                            UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall, requiresCheck = false), release, file,
                        )
                    }
                    return@withLock
                }
                if (!isCurrentRelease(release)) {
                    recoverySave = null
                    return@withLock
                }
                recoverySave = null
                cleanupStaleFiles(release.tag)
                if (!isCurrentRelease(release)) return@withLock
                _permissionDenied.value = false
                _status.value = UpdateStatus.ReadyToInstall(release, file)
            }
        }
    }

    private suspend fun applySaveRetryResult(
        failure: UpdateStatus.Failed,
        expectedRelease: AppRelease,
        file: File,
        result: ReleaseCheckResult,
        checkedAtMillis: Long,
        expectedHostGeneration: Long,
        expectedSnapshot: String?,
    ): Boolean {
        val (currentRelease, etag, cachedJson) = when (result) {
            is ReleaseCheckResult.Fetched -> Triple(result.release, result.etag, result.cachedReleaseJson)
            is ReleaseCheckResult.NotModified -> Triple(result.release, result.etag, result.cachedReleaseJson)
            is ReleaseCheckResult.Failed -> {
                if (result.failure is ReleaseFailure.RateLimited) {
                    updateCheckState { it.copy(updateRateLimitResetAtMillis = result.failure.retryAtMillis) }
                    onRateLimit(result.failure.retryAtMillis)
                }
                _status.value = failure
                return false
            }
            ReleaseCheckResult.NoRelease -> {
                _status.value = failure
                return false
            }
        }

        observeRelease(currentRelease)
        if (installed == null) {
            clearPendingInstall()
            _permissionDenied.value = false
            _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease, currentRelease)
            return true
        }
        if (currentRelease.version <= installed) {
            val saved = persistSnapshot(
                currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true, expectedSnapshot = expectedSnapshot,
            )
            if (saved == WriteOutcome.Rejected) return false
            cleanupStaleFiles(null)
            if (!isCurrentRelease(currentRelease)) return false
            unsavedSnapshot = if (saved !is WriteOutcome.Saved) Snapshot(cachedJson, etag, checkedAtMillis) else null
            _permissionDenied.value = false
            _status.value = UpdateStatus.Current
            return true
        }
        if (currentRelease.tag != expectedRelease.tag) {
            val saved = persistSnapshot(
                currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true, expectedSnapshot = expectedSnapshot,
            )
            if (saved == WriteOutcome.Rejected || !isCurrentRelease(currentRelease)) return false
            cleanupStaleFiles(currentRelease.tag)
            if (!isCurrentRelease(currentRelease)) return false
            if (saved == WriteOutcome.Failed) clearPendingInstall(expectedRelease, file)
            unsavedSnapshot = if (saved !is WriteOutcome.Saved) Snapshot(cachedJson, etag, checkedAtMillis) else null
            _permissionDenied.value = false
            _status.value = UpdateStatus.Available(currentRelease)
            return true
        }
        val rejection = rejectionReason(currentRelease, file)
        if (rejection != null) {
            if (!isCurrentRelease(currentRelease)) return false
            val saved = persistSnapshot(
                currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true, expectedSnapshot = expectedSnapshot,
            )
            if (saved == WriteOutcome.Rejected || !isCurrentRelease(currentRelease)) return false
            unsavedSnapshot = if (saved !is WriteOutcome.Saved) Snapshot(cachedJson, etag, checkedAtMillis) else null
            _permissionDenied.value = false
            _status.value = UpdateStatus.Failed(rejection, currentRelease)
            return true
        }
        val savedSnapshot = persistSnapshot(
            currentRelease, etag, cachedJson, checkedAtMillis, clearPending = false, expectedSnapshot = expectedSnapshot,
        )
        if (savedSnapshot == WriteOutcome.Rejected || !isCurrentRelease(currentRelease)) return false
        if (savedSnapshot !is WriteOutcome.Saved) {
            unsavedSnapshot = Snapshot(cachedJson, etag, checkedAtMillis)
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot),
                release = currentRelease,
                apkFile = file,
            )
            return true
        }
        unsavedSnapshot = null
        persistAndContinue(currentRelease, file, expectedHostGeneration)
        return true
    }

    private suspend fun persistAndContinue(
        release: AppRelease,
        file: File,
        expectedHostGeneration: Long,
    ) {
        if (!isCurrentRelease(release)) return
        val outcome = persistPendingInstall(
            release.tag, file.absolutePath, awaitingPermission = false, expectedRelease = release,
        )
        if (outcome == WriteOutcome.Rejected || !isCurrentRelease(release)) return
        if (outcome == WriteOutcome.Failed) {
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
                release = release,
                apkFile = file,
            )
            return
        }
        _permissionDenied.value = false
        if (!canRequestPackageInstalls()) {
            _status.value = UpdateStatus.PermissionRequired(release, file)
            return
        }
        _status.value = UpdateStatus.ReadyToInstall(release, file)
        launchInstaller(expectedHostGeneration, release, file)
    }

    private suspend fun persistSnapshot(
        release: AppRelease,
        etag: String?,
        cachedJson: String,
        checkedAtMillis: Long,
        clearPending: Boolean = false,
        pendingOverride: File? = null,
        replacePending: Boolean = clearPending || pendingOverride != null,
        expectedSnapshot: String? = null,
        checkSnapshot: Boolean = expectedSnapshot != null,
        observedPending: Pair<String?, String?>? = null,
    ): WriteOutcome {
        var committed = false
        var clearing: UpdateCheckState? = null
        val saved = updateCheckState {
            val durableRelease = decodeCachedRelease(it.cachedUpdateReleaseJson)
            val snapshotChanged = checkSnapshot && it.cachedUpdateReleaseJson != expectedSnapshot &&
                durableRelease != null && !durableRelease.samePackage(release)
            val pendingChanged = observedPending != null &&
                (it.pendingInstallTag != observedPending.first || it.pendingInstallApkPath != observedPending.second)
            committed = isCurrentRelease(release) && !snapshotChanged && !pendingChanged
            if (!committed) return@updateCheckState it
            if (replacePending && pendingOverride == null && it.hasPendingInstall) clearing = it
            it.copy(
                skippedUpdateVersion = it.skippedUpdateVersion?.takeUnless { tag ->
                    ReleaseVersion.parseStrictTag(tag)?.let { version -> release.version > version } == true
                },
                lastUpdateCheckAtMillis = checkedAtMillis,
                lastUpdateEtag = etag,
                cachedUpdateReleaseJson = cachedJson,
                updateRateLimitResetAtMillis = null,
                pendingInstallTag = when {
                    clearPending -> null
                    pendingOverride != null -> release.tag
                    replacePending -> null
                    else -> it.pendingInstallTag
                },
                pendingInstallApkPath = when {
                    clearPending -> null
                    pendingOverride != null -> pendingOverride.absolutePath
                    replacePending -> null
                    else -> it.pendingInstallApkPath
                },
                pendingInstallAwaitingPermission = when {
                    clearPending -> false
                    pendingOverride != null -> it.pendingInstallAwaitingPermission &&
                        matchesOpenedSettings(release, pendingOverride)
                    replacePending -> false
                    else -> it.pendingInstallAwaitingPermission
                },
            )
        }
        if (!committed) return WriteOutcome.Rejected
        val confirmed = saved ?: run {
            if (clearing == null || !isCurrentRelease(release)) return WriteOutcome.Failed
            // A failed clear may have committed. Save the fresh snapshot independently if it didn't.
            val actual = store.readUpdateCheckState()
            if (actual == clearing) {
                return persistSnapshot(
                    release, etag, cachedJson, checkedAtMillis,
                    expectedSnapshot = actual.cachedUpdateReleaseJson,
                    checkSnapshot = true,
                )
            }
            if (actual.hasPendingInstall || actual.cachedUpdateReleaseJson != cachedJson ||
                actual.lastUpdateCheckAtMillis != checkedAtMillis
            ) return WriteOutcome.Failed
            actual
        }
        onChecked(checkedAtMillis)
        onRateLimit(null)
        return WriteOutcome.Saved(confirmed)
    }

    private fun hasMatchingDurableSnapshot(local: UpdateCheckState, release: AppRelease): Boolean {
        val cached = decodeCachedRelease(local.cachedUpdateReleaseJson) ?: return false
        return cached.samePackage(release)
    }

    private fun installableTarget(status: UpdateStatus): Pair<AppRelease, File>? = when (status) {
        is UpdateStatus.ReadyToInstall -> status.release to status.apkFile
        is UpdateStatus.PermissionRequired -> status.release to status.apkFile
        is UpdateStatus.Failed -> {
            val r = status.release
            val f = status.apkFile
            if (r != null && f != null &&
                (status.reason is UpdateFailureReason.InstallerLaunchFailed ||
                    status.reason is UpdateFailureReason.InstallPermissionUnavailable)
            ) {
                r to f
            } else {
                null
            }
        }
        else -> null
    }

    fun installReady() {
        val status = _status.value
        if (status === openedSettingsFor) return
        val (release, apkFile) = installableTarget(status) ?: return

        val expectedHostGeneration = captureHostGeneration()
        launchApkAction {
            actionMutex.withLock {
                if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) {
                    return@withLock
                }
                val current = installableTarget(_status.value) ?: return@withLock
                if (current.first != release || current.second != apkFile) return@withLock
                if (!isCurrentRelease(release)) return@withLock
                _status.value = UpdateStatus.Verifying(release)
                if (!verifyPendingApk(release, apkFile)) return@withLock
                if (!isCurrentRelease(release)) return@withLock
                val saved = persistPendingInstall(
                    release.tag, apkFile.absolutePath, awaitingPermission = false,
                    expectedRelease = release, expectedFile = apkFile,
                )
                if (saved == WriteOutcome.Rejected || !isCurrentRelease(release)) return@withLock
                if (saved == WriteOutcome.Failed) {
                    val step = if (hasMatchingDurableSnapshot(store.readUpdateCheckState(), release)) {
                        UpdateSaveStep.PendingInstall
                    } else {
                        UpdateSaveStep.ReleaseSnapshot
                    }
                    _status.value = UpdateStatus.Failed(UpdateFailureReason.SaveFailed(step), release, apkFile)
                    return@withLock
                }
                _permissionDenied.value = false
                if (!canRequestPackageInstalls()) {
                    _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                    return@withLock
                }
                _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                launchInstaller(expectedHostGeneration, release, apkFile)
            }
        }
    }

    fun openInstallPermissionSettings() {
        val current = _status.value
        if (current === openedSettingsFor) return
        val (release, apkFile) = when (current) {
            is UpdateStatus.PermissionRequired -> current.release to current.apkFile
            is UpdateStatus.ReadyToInstall -> current.release to current.apkFile
            is UpdateStatus.Failed -> {
                val r = current.release
                val f = current.apkFile
                if (r != null && f != null &&
                    (current.reason is UpdateFailureReason.InstallPermissionUnavailable ||
                        current.reason == UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionMarker))
                ) {
                    r to f
                } else {
                    return
                }
            }
            else -> return
        }

        val expectedHostGeneration = captureHostGeneration()
        launchApkAction {
            actionMutex.withLock {
                if (_status.value !== current || !isCurrentRelease(release)) return@withLock
                _permissionDenied.value = false
                val verifying = UpdateStatus.Verifying(release)
                _status.value = verifying
                if (!verifyPendingApk(release, apkFile)) return@withLock
                if (_status.value !== verifying || !isCurrentRelease(release)) return@withLock
                val needsPermission = !canRequestPackageInstalls()
                val saved = persistPendingInstall(
                    release.tag, apkFile.absolutePath, needsPermission,
                    expectedRelease = release, expectedFile = apkFile,
                )
                if (!isCurrentRelease(release) || _status.value !== verifying) return@withLock
                if (saved !is WriteOutcome.Saved) {
                    val snapshotMatches = hasMatchingDurableSnapshot(store.readUpdateCheckState(), release)
                    if (saved == WriteOutcome.Rejected && snapshotMatches) return@withLock
                    val step = if (snapshotMatches) UpdateSaveStep.PermissionMarker else UpdateSaveStep.ReleaseSnapshot
                    _status.value = UpdateStatus.Failed(UpdateFailureReason.SaveFailed(step), release, apkFile)
                    return@withLock
                }
                if (!needsPermission) {
                    if (!isCurrentRelease(release)) return@withLock
                    if (!canRequestPackageInstalls()) {
                        _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                        return@withLock
                    }
                    _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                    launchInstaller(expectedHostGeneration, release, apkFile)
                    return@withLock
                }
                if (!isCurrentRelease(release)) return@withLock
                val result = visibleHostFor(expectedHostGeneration)?.openUnknownAppSourcesSettings()
                    ?: UpdateLaunchResult.Unavailable
                if (!isCurrentRelease(release)) return@withLock
                if (result == UpdateLaunchResult.Launched) {
                    val request = UpdateStatus.PermissionRequired(release, apkFile)
                    openedSettingsFor = request
                    _status.value = request
                } else {
                    persistPendingInstall(
                        release.tag, apkFile.absolutePath, awaitingPermission = false,
                        expectedRelease = release, expectedFile = apkFile,
                    )
                    if (!isCurrentRelease(release)) return@withLock
                    _status.value = UpdateStatus.Failed(
                        reason = UpdateFailureReason.InstallPermissionUnavailable,
                        release = release,
                        apkFile = apkFile,
                    )
                }
            }
        }
    }

    val verifyingSettingsReturn: Boolean
        get() = openedSettingsFor != null && _status.value is UpdateStatus.Verifying

    fun onHostResumed() {
        val request = openedSettingsFor
        if (request != null && _status.value === request) {
            continueInstallation(request, request.release, request.apkFile)
        } else {
            scope.launch {
                actionMutex.withLock { onRateLimit(store.readUpdateCheckState().updateRateLimitResetAtMillis) }
            }
        }
    }

    private fun UpdateCheckState.matchesPending(release: AppRelease, file: File): Boolean =
        pendingInstallTag == release.tag && pendingInstallApkPath == file.absolutePath &&
            hasMatchingDurableSnapshot(this, release)

    private fun continueInstallation(expected: UpdateStatus, release: AppRelease, file: File) {
        val generation = captureHostGeneration()
        val epoch = releaseEpoch
        val retry = expected is UpdateStatus.Failed
        fun stillCurrent() = isCurrentRelease(release) &&
            (if (retry) epoch == releaseEpoch else expected === openedSettingsFor)

        launchApkAction(onComplete = { if (openedSettingsFor === expected) openedSettingsFor = null }) {
            actionMutex.withLock {
                if (_status.value !== expected || !stillCurrent()) return@withLock
                val verifying = UpdateStatus.Verifying(release)
                _status.value = verifying
                var claimed = false
                val saved = updateCheckState { current ->
                    claimed = stillCurrent() && current.pendingInstallAwaitingPermission && current.matchesPending(release, file)
                    if (claimed) current.copy(pendingInstallAwaitingPermission = false) else current
                }
                if (_status.value !== verifying || !stillCurrent()) return@withLock
                if (saved == null) {
                    _status.value = UpdateStatus.Failed(
                        UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionClaim), release, file,
                    )
                    return@withLock
                }
                onRateLimit(saved.updateRateLimitResetAtMillis)
                if (!claimed && !saved.matchesPending(release, file)) {
                    _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
                    return@withLock
                }
                if (!verifyPendingApk(release, file, claimed = true)) return@withLock
                val current = store.readUpdateCheckState()
                if (_status.value !== verifying || !stillCurrent()) return@withLock
                if (current.pendingInstallAwaitingPermission || !current.matchesPending(release, file)) {
                    _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
                    return@withLock
                }
                // Only an explicit retry can continue a claim that committed before the write threw.
                val dispatch = claimed || retry
                _permissionDenied.value = dispatch && !canRequestPackageInstalls()
                if (_permissionDenied.value) {
                    _status.value = UpdateStatus.PermissionRequired(release, file)
                } else {
                    _status.value = UpdateStatus.ReadyToInstall(release, file)
                    if (dispatch && stillCurrent()) launchInstaller(generation, release, file, ::stillCurrent)
                }
            }
        }
    }

    private suspend fun rejectionReason(release: AppRelease, file: File): UpdateFailureReason? = when {
        !onIo { file.isFile } -> UpdateFailureReason.PackageMissing
        verifyCachedApk(file, release.asset.sizeBytes, release.asset.sha256, release.tag) -> null
        else -> UpdateFailureReason.IntegrityMismatch
    }

    private suspend fun verifyPendingApk(release: AppRelease, apkFile: File, claimed: Boolean = false): Boolean {
        if (!isCurrentRelease(release)) return false
        val reason = rejectionReason(release, apkFile) ?: return isCurrentRelease(release)
        if (!isCurrentRelease(release)) return false
        val cleared = clearPendingInstallOutcome(release, expectedFile = apkFile, claimed = claimed)
        if (cleared == WriteOutcome.Rejected || !isCurrentRelease(release)) return false
        _permissionDenied.value = false
        _status.value = if (claimed && (cleared as? WriteOutcome.Saved)?.state?.pendingInstallTag != null) {
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
        } else {
            UpdateStatus.Failed(reason, release)
        }
        return false
    }

    private suspend fun launchInstaller(
        expectedHostGeneration: Long,
        release: AppRelease,
        apkFile: File,
        stillValid: () -> Boolean = { isCurrentRelease(release) },
    ) {
        var hostMissing = false
        val dispatch: (File) -> UpdateLaunchResult = { file ->
            val host = if (stillValid()) visibleHostFor(expectedHostGeneration) else null
            if (host == null) {
                hostMissing = true
                UpdateLaunchResult.Unavailable
            } else {
                host.launchInstaller(file)
            }
        }
        val result = apkCache?.withInstallerFile(apkFile, dispatch) ?: dispatch(apkFile)
        if (!stillValid() || hostMissing) return
        if (result == UpdateLaunchResult.Unavailable) {
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.InstallerLaunchFailed,
                release = release,
                apkFile = apkFile,
            )
        }
    }

    private suspend fun clearObservedPending(observed: UpdateCheckState) {
        updateCheckState {
            if (it != observed) it else it.copy(
                pendingInstallTag = null, pendingInstallApkPath = null, pendingInstallAwaitingPermission = false,
            )
        }
    }

    private val UpdateCheckState.hasPendingInstall: Boolean
        get() = pendingInstallTag != null || pendingInstallApkPath != null || pendingInstallAwaitingPermission

    suspend fun restorePendingInstall(local: UpdateCheckState) {
        val pendingTag = local.pendingInstallTag
        val pendingPath = local.pendingInstallApkPath
        val pendingFile = pendingPath?.let(::File)?.takeIf { it.name.endsWith(".apk") }
        val cachedRelease = decodeCachedRelease(local.cachedUpdateReleaseJson)
        if (cachedRelease != null) observeRelease(cachedRelease)
        val hasPending = local.hasPendingInstall

        if (cachedRelease == null) {
            cleanupStaleFiles(null)
            if (hasPending) clearObservedPending(local)
            val candidate = if (findCandidateApk != null) onIo { findCandidateApk(null) } else pendingFile?.takeIf { onIo { it.isFile } }
            if (candidate != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
            } else if (pendingTag != null || pendingPath != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.PackageMissing)
            }
            return
        }

        if (installed == null) {
            cleanupStaleFiles(null)
            _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease)
            return
        }
        if (cachedRelease.version <= installed) {
            if (hasPending && isCurrentRelease(cachedRelease)) clearObservedPending(local)
            cleanupStaleFiles(null)
            if (!isCurrentRelease(cachedRelease)) return
            val otherCandidate = findCandidateApk?.let { find -> onIo { find(null) } }
            _status.value = if (otherCandidate != null) {
                UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
            } else {
                UpdateStatus.Current
            }
            return
        }

        val candidate = pendingFile?.takeIf {
            pendingTag == cachedRelease.tag && onIo { it.isFile && (apkCache?.isCandidateApk(it, cachedRelease.tag) ?: true) }
        } ?: findCandidateApk?.let { find -> onIo { find(cachedRelease.tag) } }
        if (candidate == null) {
            cleanupStaleFiles(null)
            if (hasPending && isCurrentRelease(cachedRelease)) clearObservedPending(local)
            if (!isCurrentRelease(cachedRelease)) return
            val otherCandidate = findCandidateApk?.let { find -> onIo { find(null) } }
            if (otherCandidate != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
            } else if (pendingTag != null && pendingTag != cachedRelease.tag) {
                _status.value = UpdateStatus.Available(cachedRelease)
            } else if (pendingTag == cachedRelease.tag || pendingPath != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.PackageMissing, cachedRelease)
            }
            return
        }
        val embeddedSha = embeddedCandidateSha256(candidate)
        if (embeddedSha != null && !embeddedSha.equals(cachedRelease.asset.sha256, ignoreCase = true)) {
            // An offline snapshot may lag behind a newer same-tag download; never delete it without a fresh check.
            cleanupStaleFiles(null)
            if (isCurrentRelease(cachedRelease)) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
            }
            return
        }
        if (pendingTag == cachedRelease.tag && pendingFile == candidate) {
            if (!verifyPendingApk(cachedRelease, candidate) || !isCurrentRelease(cachedRelease)) return
            cleanupStaleFiles(cachedRelease.tag)
            if (!isCurrentRelease(cachedRelease)) return
            _status.value = UpdateStatus.ReadyToInstall(cachedRelease, candidate)
            return
        }
        verifyRecoveredCandidate(cachedRelease, candidate)
    }

    /** Reconciles an unclaimed or offline-retained candidate APK after trusted metadata arrives. */
    suspend fun reconcileCandidate(release: AppRelease) {
        if (!isCurrentRelease(release) || _status.value != UpdateStatus.Available(release)) return
        val findCandidate = findCandidateApk ?: return
        val candidate = onIo { findCandidate(release.tag) }
        if (!isCurrentRelease(release)) return
        if (candidate != null) {
            verifyRecoveredCandidate(release, candidate)
        } else if (onIo { findCandidate(null) } != null) {
            if (!isCurrentRelease(release)) return
            cleanupStaleFiles(release.tag)
        }
    }

    private suspend fun verifyRecoveredCandidate(release: AppRelease, candidate: File) {
        if (!isCurrentRelease(release)) return
        val verifying = UpdateStatus.Verifying(release)
        _status.value = verifying
        val present = onIo { candidate.isFile }
        val valid = present && verifyCachedApk(candidate, release.asset.sizeBytes, release.asset.sha256, release.tag)
        if (!isCurrentRelease(release) || _status.value !== verifying) return
        if (valid) {
            if (unsavedSnapshot != null) {
                recoverySave = release to candidate
                _status.value = UpdateStatus.Failed(
                    UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot, requiresCheck = false), release, candidate,
                )
                return
            }
            val outcome = persistPendingInstall(
                release.tag, candidate.absolutePath, awaitingPermission = false, expectedRelease = release,
            )
            if (outcome == WriteOutcome.Rejected || !isCurrentRelease(release)) return
            if (outcome == WriteOutcome.Failed) {
                recoverySave = release to candidate
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall, requiresCheck = false),
                    release = release,
                    apkFile = candidate,
                )
                return
            }
            recoverySave = null
            cleanupStaleFiles(release.tag)
            if (!isCurrentRelease(release)) return
            _permissionDenied.value = false
            _status.value = UpdateStatus.ReadyToInstall(release, candidate)
        } else {
            recoverySave = null
            val cleared = clearPendingInstallOutcome(release, expectedFile = candidate)
            if (cleared == WriteOutcome.Rejected || !isCurrentRelease(release)) return
            cleanupStaleFiles(release.tag)
            if (!isCurrentRelease(release)) return
            _permissionDenied.value = false
            val failure = if (present) UpdateFailureReason.IntegrityMismatch else UpdateFailureReason.PackageMissing
            _status.value = UpdateStatus.Failed(failure, release)
        }
    }

    private fun currentReleaseForTag(tag: String): AppRelease? = currentRelease?.takeIf { it.tag == tag }

    private suspend fun persistPendingInstall(
        tag: String,
        apkPath: String,
        awaitingPermission: Boolean,
        expectedRelease: AppRelease? = null,
        expectedFile: File? = null,
    ): WriteOutcome {
        val release = expectedRelease ?: currentReleaseForTag(tag) ?: return WriteOutcome.Rejected
        var matches = true
        val saved = updateCheckState {
            val fileMatches = expectedFile == null || !it.hasPendingInstall ||
                (it.pendingInstallTag == release.tag && it.pendingInstallApkPath == expectedFile.absolutePath)
            matches = isCurrentRelease(release) &&
                (expectedRelease == null || hasMatchingDurableSnapshot(it, expectedRelease)) &&
                fileMatches
            if (!matches) return@updateCheckState it
            it.copy(
                pendingInstallTag = tag,
                pendingInstallApkPath = apkPath,
                pendingInstallAwaitingPermission = awaitingPermission,
            )
        }
        if (!matches) return WriteOutcome.Rejected
        return if (saved != null) WriteOutcome.Saved(saved) else WriteOutcome.Failed
    }

    private suspend fun clearPendingInstallOutcome(
        expectedRelease: AppRelease? = null,
        expectedFile: File? = null,
        claimed: Boolean = false,
    ): WriteOutcome {
        var matches = true
        val saved = updateCheckState {
            matches = when {
                expectedRelease == null -> true
                !isCurrentRelease(expectedRelease) -> false
                !hasMatchingDurableSnapshot(it, expectedRelease) -> false
                expectedFile != null -> {
                    val pathMatches = !it.hasPendingInstall ||
                        (it.pendingInstallTag == expectedRelease.tag && it.pendingInstallApkPath == expectedFile.absolutePath)
                    pathMatches && (!claimed || !it.pendingInstallAwaitingPermission)
                }
                else -> !it.hasPendingInstall || it.pendingInstallTag == expectedRelease.tag
            }
            if (!matches) return@updateCheckState it
            it.copy(
                pendingInstallTag = null,
                pendingInstallApkPath = null,
                pendingInstallAwaitingPermission = false,
            )
        }
        if (!matches) return WriteOutcome.Rejected
        return if (saved != null) WriteOutcome.Saved(saved) else WriteOutcome.Failed
    }

    suspend fun clearPendingInstall(
        expectedRelease: AppRelease? = null,
        expectedFile: File? = null,
        claimed: Boolean = false,
    ): UpdateCheckState? = (clearPendingInstallOutcome(expectedRelease, expectedFile, claimed) as? WriteOutcome.Saved)?.state

    suspend fun updateCheckState(
        transform: (UpdateCheckState) -> UpdateCheckState,
    ): UpdateCheckState? = try {
        store.editUpdateCheckState(transform)
    } catch (_: IOException) {
        null
    }
}
