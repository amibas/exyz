package net.exyz.app.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.data.AppRelease
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.ReleaseFailure
import net.exyz.app.data.ReleaseVersion
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateCheckState
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.data.decodeCachedRelease
import net.exyz.app.data.isRateLimitBackoffActive
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the verified APK from finalization through persistence, permission and installer handoff. */
internal class AppUpdateHandoff(
    private val store: SettingsRepository,
    private val scope: CoroutineScope,
    private val installedVersion: String,
    private val verifyCachedApk: suspend (File, Long, String, String) -> Boolean,
    private val findCandidateApk: ((String?) -> File?)?,
    private val releaseFinalizedFile: (File) -> Unit,
    private val cleanupStaleFiles: suspend (String?) -> Unit,
    private val cleanupPartFiles: suspend () -> Unit,
    private val canRequestPackageInstalls: () -> Boolean,
    private val installHost: UpdateInstallHost?,
    private val _status: MutableStateFlow<UpdateStatus>,
    private val _permissionDenied: MutableStateFlow<Boolean>,
    private val actionMutex: Mutex,
    private val fetchLatest: suspend (etag: String?, cachedReleaseJson: String?) -> ReleaseCheckResult,
    private val clock: () -> Long,
    private val onChecked: (Long) -> Unit,
    private val onRateLimit: (Long?) -> Unit,
) {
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
        if (previous != null && !samePackage(previous, release)) {
            openedSettingsFor = null
            recoverySave = null
        }
        currentRelease = release
        releaseEpoch++
    }

    fun isCurrentRelease(release: AppRelease): Boolean =
        currentRelease?.let { samePackage(it, release) } ?: false

    private fun matchesOpenedSettings(release: AppRelease, apkFile: File): Boolean {
        val active = openedSettingsFor ?: return false
        return samePackage(active.release, release) && active.apkFile == apkFile
    }

    private fun samePackage(first: AppRelease, second: AppRelease): Boolean =
        first.tag == second.tag && first.asset.sizeBytes == second.asset.sizeBytes &&
            first.asset.sha256.equals(second.asset.sha256, ignoreCase = true)
    val saveFailure: UpdateStatus.Failed?
        get() = (_status.value as? UpdateStatus.Failed)?.takeIf { it.reason is UpdateFailureReason.SaveFailed }

    private data class Snapshot(val json: String, val etag: String?, val checkedAt: Long)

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
        if (saveFailure != null || !isCurrentRelease(release)) return
        val latest = store.readUpdateCheckState()
        val matchingPending = latest.pendingInstallApkPath?.takeIf { latest.pendingInstallTag == release.tag }
            ?.let(::File)?.takeIf { verifyCachedApk(it, release.asset.sizeBytes, release.asset.sha256, release.tag) }
        if (!isCurrentRelease(release)) return
        val saved = persistSnapshot(
            release = release,
            etag = etag,
            cachedJson = cachedJson,
            checkedAtMillis = checkedAtMillis,
            pendingOverride = matchingPending,
            replacePending = true,
        )
        if (!isCurrentRelease(release)) return
        unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
        if (matchingPending == null) _permissionDenied.value = false
        val activeSettingsRequest = matchingPending?.let { pending ->
            openedSettingsFor?.takeIf { samePackage(it.release, release) && it.apkFile == pending }
        }
        val installed = ReleaseVersion.parse(installedVersion)
        _status.value = when {
            installed == null -> UpdateStatus.Failed(UpdateFailureReason.InvalidRelease, release)
            release.version <= installed -> {
                clearPendingInstall(release)
                _permissionDenied.value = false
                openedSettingsFor = null
                UpdateStatus.Current
            }
            matchingPending == null -> {
                openedSettingsFor = null
                UpdateStatus.Available(release)
            }
            saved == null -> UpdateStatus.Failed(
                UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), release, matchingPending,
            )
            activeSettingsRequest != null && latest.pendingInstallAwaitingPermission -> activeSettingsRequest
            latest.pendingInstallAwaitingPermission && !canRequestPackageInstalls() ->
                UpdateStatus.PermissionRequired(release, matchingPending)
            else -> UpdateStatus.ReadyToInstall(release, matchingPending)
        }
    }

    suspend fun downloadReady(
        release: AppRelease,
        file: File,
        expectedHostGeneration: Long = captureHostGeneration(),
    ) {
        if (!isCurrentRelease(release)) {
            releaseFinalizedFile(file)
            return
        }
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
        if (!apkActionInFlight.compareAndSet(false, true)) return
        val expectedHostGeneration = captureHostGeneration()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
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
                } ?: return@launch

                val result = fetchLatest(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
                actionMutex.withLock {
                    if (_status.value !== verifying || releaseEpoch != expectedEpoch || !isCurrentRelease(release)) {
                        releaseFinalizedFile(file)
                        return@withLock
                    }
                    applySaveRetryResult(failure, release, file, result, clock(), expectedHostGeneration)
                }
            } finally {
                apkActionInFlight.set(false)
            }
        }
        job.invokeOnCompletion { apkActionInFlight.set(false) }
        job.start()
    }

    private fun retryRecoverySave(failure: UpdateStatus.Failed, release: AppRelease, file: File) {
        if (!apkActionInFlight.compareAndSet(false, true)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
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
                        if (persistSnapshot(release, snapshot.etag, snapshot.json, snapshot.checkedAt) == null) return@withLock
                        if (!isCurrentRelease(release)) {
                            recoverySave = null
                            return@withLock
                        }
                        unsavedSnapshot = null
                    }
                    if (persistPendingInstall(release.tag, file.absolutePath, awaitingPermission = false) == null) {
                        if (!isCurrentRelease(release)) {
                            recoverySave = null
                            return@withLock
                        }
                        _status.value = UpdateStatus.Failed(
                            UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), release, file,
                        )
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
            } finally {
                apkActionInFlight.set(false)
            }
        }
        job.invokeOnCompletion { apkActionInFlight.set(false) }
        job.start()
    }

    private suspend fun applySaveRetryResult(
        failure: UpdateStatus.Failed,
        expectedRelease: AppRelease,
        file: File,
        result: ReleaseCheckResult,
        checkedAtMillis: Long,
        expectedHostGeneration: Long,
    ) {
        val (currentRelease, etag, cachedJson) = when (result) {
            is ReleaseCheckResult.Fetched -> Triple(result.release, result.etag, result.cachedReleaseJson)
            is ReleaseCheckResult.NotModified -> Triple(result.release, result.etag, result.cachedReleaseJson)
            is ReleaseCheckResult.Failed -> {
                if (result.failure is ReleaseFailure.RateLimited) {
                    updateCheckState { it.copy(updateRateLimitResetAtMillis = result.failure.retryAtMillis) }
                    onRateLimit(result.failure.retryAtMillis)
                }
                _status.value = failure
                return
            }
            ReleaseCheckResult.NoRelease -> {
                _status.value = failure
                return
            }
        }

        observeRelease(currentRelease)
        val installed = ReleaseVersion.parse(installedVersion)
        if (installed == null) {
            releaseFinalizedFile(file)
            clearPendingInstall()
            _permissionDenied.value = false
            _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease, currentRelease)
            return
        }
        if (currentRelease.version <= installed) {
            val saved = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true)
            releaseFinalizedFile(file)
            if (!isCurrentRelease(currentRelease)) return
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            _permissionDenied.value = false
            _status.value = UpdateStatus.Current
            return
        }
        if (currentRelease.tag != expectedRelease.tag) {
            val saved = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true)
            releaseFinalizedFile(file)
            if (!isCurrentRelease(currentRelease)) return
            if (saved == null) clearPendingInstall()
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            _permissionDenied.value = false
            _status.value = UpdateStatus.Available(currentRelease)
            return
        }
        if (!verifyPendingApk(currentRelease, file)) {
            releaseFinalizedFile(file)
            if (!isCurrentRelease(currentRelease)) return
            val saved = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true)
            if (!isCurrentRelease(currentRelease)) return
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            return
        }
        val savedSnapshot = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = false)
        if (!isCurrentRelease(currentRelease)) {
            releaseFinalizedFile(file)
            return
        }
        if (savedSnapshot == null) {
            unsavedSnapshot = Snapshot(cachedJson, etag, checkedAtMillis)
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot),
                release = currentRelease,
                apkFile = file,
            )
            return
        }
        unsavedSnapshot = null
        persistAndContinue(currentRelease, file, expectedHostGeneration)
    }

    private suspend fun persistAndContinue(
        release: AppRelease,
        file: File,
        expectedHostGeneration: Long,
    ) {
        if (!isCurrentRelease(release)) return
        if (persistPendingInstall(release.tag, file.absolutePath, awaitingPermission = false) == null) {
            if (!isCurrentRelease(release)) {
                releaseFinalizedFile(file)
                return
            }
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
                release = release,
                apkFile = file,
            )
            return
        }
        releaseFinalizedFile(file)
        if (!isCurrentRelease(release)) return
        _permissionDenied.value = false
        if (!canRequestPackageInstalls()) {
            _status.value = UpdateStatus.PermissionRequired(release, file)
            return
        }
        _status.value = UpdateStatus.ReadyToInstall(release, file)
        visibleHostFor(expectedHostGeneration)?.let { launchInstaller(it, release, file) }
    }

    private suspend fun persistSnapshot(
        release: AppRelease,
        etag: String?,
        cachedJson: String,
        checkedAtMillis: Long,
        clearPending: Boolean = false,
        pendingOverride: File? = null,
        replacePending: Boolean = clearPending || pendingOverride != null,
    ): UpdateCheckState? {
        var committed = false
        val saved = updateCheckState {
            committed = isCurrentRelease(release)
            if (!committed) return@updateCheckState it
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
        if (committed && saved != null) {
            onChecked(checkedAtMillis)
            onRateLimit(null)
        }
        return if (committed) saved else null
    }

    private fun hasMatchingDurableSnapshot(local: UpdateCheckState, release: AppRelease): Boolean {
        val cached = decodeCachedRelease(local.cachedUpdateReleaseJson) ?: return false
        return samePackage(cached, release)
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

        if (!apkActionInFlight.compareAndSet(false, true)) return
        val expectedHostGeneration = captureHostGeneration()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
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
                    persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false)
                    if (!isCurrentRelease(release)) return@withLock
                    _permissionDenied.value = false
                    if (!canRequestPackageInstalls()) {
                        _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                        return@withLock
                    }
                    _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                    visibleHostFor(expectedHostGeneration)?.let { launchInstaller(it, release, apkFile) }
                }
            } finally {
                apkActionInFlight.set(false)
            }
        }
        job.invokeOnCompletion { apkActionInFlight.set(false) }
        job.start()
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

        if (!apkActionInFlight.compareAndSet(false, true)) return
        val expectedHostGeneration = captureHostGeneration()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                actionMutex.withLock {
                    if (_status.value !== current || !isCurrentRelease(release)) return@withLock
                    _permissionDenied.value = false
                    val verifying = UpdateStatus.Verifying(release)
                    _status.value = verifying
                    if (!verifyPendingApk(release, apkFile)) return@withLock
                    if (_status.value !== verifying || !isCurrentRelease(release)) return@withLock
                    val needsPermission = !canRequestPackageInstalls()
                    val saved = persistPendingInstall(release.tag, apkFile.absolutePath, needsPermission, release)
                    if (!isCurrentRelease(release) || _status.value !== verifying) return@withLock
                    if (saved == null) {
                        val step = if (hasMatchingDurableSnapshot(store.readUpdateCheckState(), release)) {
                            UpdateSaveStep.PermissionMarker
                        } else {
                            UpdateSaveStep.ReleaseSnapshot
                        }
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
                        visibleHostFor(expectedHostGeneration)?.let { launchInstaller(it, release, apkFile) }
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
                        persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false, expectedRelease = release)
                        if (!isCurrentRelease(release)) return@withLock
                        _status.value = UpdateStatus.Failed(
                            reason = UpdateFailureReason.InstallPermissionUnavailable,
                            release = release,
                            apkFile = apkFile,
                        )
                    }
                }
            } finally {
                apkActionInFlight.set(false)
            }
        }
        job.invokeOnCompletion { apkActionInFlight.set(false) }
        job.start()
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
        if (!apkActionInFlight.compareAndSet(false, true)) return
        val generation = captureHostGeneration()
        val epoch = releaseEpoch
        val retry = expected is UpdateStatus.Failed
        fun stillCurrent() = isCurrentRelease(release) &&
            (if (retry) epoch == releaseEpoch else expected === openedSettingsFor)

        val job = scope.launch(start = CoroutineStart.LAZY) {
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
                    if (dispatch && stillCurrent()) visibleHostFor(generation)?.let { launchInstaller(it, release, file) }
                }
            }
        }
        job.invokeOnCompletion {
            if (openedSettingsFor === expected) openedSettingsFor = null
            apkActionInFlight.set(false)
        }
        job.start()
    }

    private suspend fun verifyPendingApk(release: AppRelease, apkFile: File, claimed: Boolean = false): Boolean {
        if (!isCurrentRelease(release)) return false
        val reason = when {
            !apkFile.isFile -> UpdateFailureReason.PackageMissing
            verifyCachedApk(apkFile, release.asset.sizeBytes, release.asset.sha256, release.tag) ->
                return isCurrentRelease(release)
            else -> UpdateFailureReason.IntegrityMismatch
        }
        if (!isCurrentRelease(release)) return false
        val cleared = clearPendingInstall(release, claimedFile = if (claimed) apkFile else null)
        if (!isCurrentRelease(release)) return false
        _permissionDenied.value = false
        _status.value = if (claimed && cleared?.pendingInstallTag != null) {
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
        } else {
            UpdateStatus.Failed(reason, release)
        }
        return false
    }

    private fun launchInstaller(host: UpdateInstallHost, release: AppRelease, apkFile: File) {
        if (host.launchInstaller(apkFile) == UpdateLaunchResult.Unavailable) {
            _status.value = UpdateStatus.Failed(
                reason = UpdateFailureReason.InstallerLaunchFailed,
                release = release,
                apkFile = apkFile,
            )
        }
    }

    suspend fun restorePendingInstall(local: UpdateCheckState) {
        val pendingTag = local.pendingInstallTag
        val pendingPath = local.pendingInstallApkPath
        val pendingFile = pendingPath?.let(::File)?.takeIf { it.name.endsWith(".apk") }
        val cachedRelease = decodeCachedRelease(local.cachedUpdateReleaseJson)
        if (cachedRelease != null) observeRelease(cachedRelease)
        val hasPending = pendingTag != null || pendingPath != null || local.pendingInstallAwaitingPermission

        if (cachedRelease == null) {
            cleanupPartFiles()
            if (hasPending) clearPendingInstall()
            val candidate = if (findCandidateApk != null) findCandidateApk(null) else pendingFile?.takeIf { it.isFile }
            if (candidate != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
            } else if (pendingTag != null || pendingPath != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.PackageMissing)
            }
            return
        }

        val installed = ReleaseVersion.parse(installedVersion)
        if (installed == null || cachedRelease.version <= installed) {
            cleanupStaleFiles(null)
            if (hasPending) clearPendingInstall()
            return
        }

        val candidate = if (findCandidateApk != null) {
            findCandidateApk(cachedRelease.tag)
        } else {
            pendingFile?.takeIf { pendingTag == cachedRelease.tag }
        }
        if (candidate == null) {
            cleanupStaleFiles(cachedRelease.tag)
            if (hasPending) clearPendingInstall()
            if (pendingTag == cachedRelease.tag || pendingPath != null) {
                _status.value = UpdateStatus.Failed(UpdateFailureReason.PackageMissing, cachedRelease)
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
        val candidate = findCandidate(release.tag)
        if (!isCurrentRelease(release)) return
        if (candidate != null) {
            verifyRecoveredCandidate(release, candidate)
        } else if (findCandidate(null) != null) {
            if (!isCurrentRelease(release)) return
            cleanupStaleFiles(release.tag)
        }
    }

    private suspend fun verifyRecoveredCandidate(release: AppRelease, candidate: File) {
        if (!isCurrentRelease(release)) return
        val verifying = UpdateStatus.Verifying(release)
        _status.value = verifying
        val present = candidate.isFile
        val valid = present && verifyCachedApk(candidate, release.asset.sizeBytes, release.asset.sha256, release.tag)
        if (!isCurrentRelease(release) || _status.value !== verifying) return
        if (valid) {
            if (unsavedSnapshot != null) {
                recoverySave = release to candidate
                _status.value = UpdateStatus.Failed(
                    UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), release, candidate,
                )
                return
            }
            if (persistPendingInstall(release.tag, candidate.absolutePath, awaitingPermission = false) == null) {
                if (!isCurrentRelease(release)) return
                recoverySave = release to candidate
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
                    release = release,
                    apkFile = candidate,
                )
                return
            }
            if (!isCurrentRelease(release)) return
            recoverySave = null
            cleanupStaleFiles(release.tag)
            if (!isCurrentRelease(release)) return
            _permissionDenied.value = false
            _status.value = UpdateStatus.ReadyToInstall(release, candidate)
        } else {
            recoverySave = null
            clearPendingInstall(release)
            if (!isCurrentRelease(release)) return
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
    ): UpdateCheckState? {
        val release = expectedRelease ?: currentReleaseForTag(tag) ?: return null
        var matches = true
        val saved = updateCheckState {
            matches = isCurrentRelease(release) &&
                (expectedRelease == null || hasMatchingDurableSnapshot(it, expectedRelease))
            if (!matches) return@updateCheckState it
            it.copy(
                pendingInstallTag = tag,
                pendingInstallApkPath = apkPath,
                pendingInstallAwaitingPermission = awaitingPermission,
            )
        }
        return if (matches) saved else null
    }

    suspend fun clearPendingInstall(expectedRelease: AppRelease? = null, claimedFile: File? = null): UpdateCheckState? {
        return updateCheckState {
            if (expectedRelease != null && !isCurrentRelease(expectedRelease)) return@updateCheckState it
            if (expectedRelease != null && claimedFile != null &&
                (it.pendingInstallAwaitingPermission || !it.matchesPending(expectedRelease, claimedFile))
            ) return@updateCheckState it
            it.copy(
                pendingInstallTag = null,
                pendingInstallApkPath = null,
                pendingInstallAwaitingPermission = false,
            )
        }
    }

    suspend fun updateCheckState(
        transform: (UpdateCheckState) -> UpdateCheckState,
    ): UpdateCheckState? = try {
        store.editUpdateCheckState(transform)
    } catch (_: IOException) {
        null
    }
}
