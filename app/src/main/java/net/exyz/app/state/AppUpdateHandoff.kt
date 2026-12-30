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
    private val releaseFinalizedFile: (File) -> Unit,
    private val cleanupStaleFiles: suspend (String?) -> Unit,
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
    @Volatile private var currentRelease: AppRelease? = null
    @Volatile private var invalidatedPending: Pair<String, String>? = null
    @Volatile private var lastPending: Pair<String, String>? = null
    @Volatile private var openedSettingsFor: UpdateStatus.PermissionRequired? = null

    fun observeRelease(release: AppRelease) {
        val previous = currentRelease
        if (previous != null && !samePackage(previous, release)) {
            invalidatedPending = lastPending ?: invalidatedPending
            openedSettingsFor = null
        }
        currentRelease = release
    }

    fun isCurrentRelease(release: AppRelease): Boolean =
        currentRelease?.let { samePackage(it, release) } ?: false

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
        if (latest.pendingInstallTag != null && latest.pendingInstallApkPath != null && lastPending == null) {
            lastPending = latest.pendingInstallTag to latest.pendingInstallApkPath
        }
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
                clearPendingInstall()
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
            activeSettingsRequest != null && latest.pendingInstallAwaitingPermission &&
                invalidatedPending != (release.tag to matchingPending.absolutePath) -> activeSettingsRequest
            latest.pendingInstallAwaitingPermission &&
                invalidatedPending != (release.tag to matchingPending.absolutePath) &&
                !canRequestPackageInstalls() ->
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
        if (!apkActionInFlight.compareAndSet(false, true)) return
        val expectedHostGeneration = captureHostGeneration()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val local = actionMutex.withLock {
                    if (_status.value !== failure) return@withLock null
                    val state = store.readUpdateCheckState()
                    if (isRateLimitBackoffActive(state.updateRateLimitResetAtMillis, clock())) {
                        onRateLimit(state.updateRateLimitResetAtMillis)
                        return@withLock null
                    }
                    _status.value = UpdateStatus.Verifying(release)
                    state
                } ?: return@launch

                val result = fetchLatest(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
                actionMutex.withLock {
                    if (_status.value !is UpdateStatus.Verifying) return@withLock
                    applySaveRetryResult(failure, release, file, result, clock(), expectedHostGeneration)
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
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            releaseFinalizedFile(file)
            _permissionDenied.value = false
            _status.value = UpdateStatus.Current
            return
        }
        if (currentRelease.tag != expectedRelease.tag) {
            val saved = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true)
            if (saved == null) clearPendingInstall()
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            releaseFinalizedFile(file)
            _permissionDenied.value = false
            _status.value = UpdateStatus.Available(currentRelease)
            return
        }
        if (!verifyPendingApk(currentRelease, file)) {
            releaseFinalizedFile(file)
            val saved = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = true)
            unsavedSnapshot = if (saved == null) Snapshot(cachedJson, etag, checkedAtMillis) else null
            return
        }
        val savedSnapshot = persistSnapshot(currentRelease, etag, cachedJson, checkedAtMillis, clearPending = false)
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
        val saved = updateCheckState {
            if (!isCurrentRelease(release)) return@updateCheckState it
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
                        invalidatedPending != (release.tag to pendingOverride.absolutePath)
                    replacePending -> false
                    else -> it.pendingInstallAwaitingPermission
                },
            )
        }
        if (saved != null) {
            onChecked(checkedAtMillis)
            onRateLimit(null)
        }
        return saved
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
        val (release, apkFile) = installableTarget(_status.value) ?: return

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
                    invalidatedPending = null
                    if (!needsPermission) {
                        if (!canRequestPackageInstalls()) {
                            _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                            return@withLock
                        }
                        _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                        visibleHostFor(expectedHostGeneration)?.let { launchInstaller(it, release, apkFile) }
                        return@withLock
                    }
                    val result = visibleHostFor(expectedHostGeneration)?.openUnknownAppSourcesSettings()
                        ?: UpdateLaunchResult.Unavailable
                    if (result == UpdateLaunchResult.Launched) {
                        val request = UpdateStatus.PermissionRequired(release, apkFile)
                        openedSettingsFor = request
                        _status.value = request
                    } else {
                        persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false, expectedRelease = release)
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

    fun onHostResumed() {
        val request = openedSettingsFor
        val returning = lastPending
        val expected = returning?.let { currentReleaseForTag(it.first) }
        scope.launch {
            actionMutex.withLock {
                val local = store.readUpdateCheckState()
                onRateLimit(local.updateRateLimitResetAtMillis)
                // A resume queued before dispatch or following an unavailable Settings handler is unrelated.
                if (request == null || request !== openedSettingsFor || _status.value !== request) return@withLock
                if (!local.pendingInstallAwaitingPermission) return@withLock
                val pendingTag = local.pendingInstallTag ?: return@withLock
                val pendingPath = local.pendingInstallApkPath ?: return@withLock
                if (returning != (pendingTag to pendingPath) || invalidatedPending == returning) return@withLock
                val release = currentReleaseForTag(pendingTag) ?: return@withLock
                if (expected == null || !samePackage(release, expected) || !hasMatchingDurableSnapshot(local, release)) {
                    return@withLock
                }

                // Claim the one-time resume while holding the mutex.
                val claimed = updateCheckState {
                    if (it.pendingInstallTag == pendingTag && it.pendingInstallApkPath == pendingPath &&
                        it.pendingInstallAwaitingPermission && isCurrentRelease(release) &&
                        hasMatchingDurableSnapshot(it, release)
                    ) it.copy(pendingInstallAwaitingPermission = false) else it
                } ?: return@withLock
                if (!isCurrentRelease(release) || claimed.pendingInstallTag != pendingTag ||
                    claimed.pendingInstallApkPath != pendingPath || claimed.pendingInstallAwaitingPermission ||
                    !hasMatchingDurableSnapshot(claimed, release)
                ) return@withLock
                openedSettingsFor = null

                val installed = ReleaseVersion.parse(installedVersion)
                val pendingVersion = ReleaseVersion.parseStrictTag(pendingTag)
                if (installed == null || pendingVersion == null) {
                    clearPendingInstall()
                    return@withLock
                }
                if (pendingVersion <= installed) {
                    clearPendingInstall()
                    _permissionDenied.value = false
                    _status.value = UpdateStatus.Current
                    return@withLock
                }
                val apkFile = File(pendingPath)
                if (!verifyPendingApk(release, apkFile)) return@withLock
                if (canRequestPackageInstalls()) {
                    _permissionDenied.value = false
                    _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                    attachedHost?.let { launchInstaller(it, release, apkFile) }
                } else {
                    _permissionDenied.value = true
                    _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                }
            }
        }
    }

    private suspend fun verifyPendingApk(release: AppRelease, apkFile: File): Boolean {
        if (!isCurrentRelease(release)) return false
        val verified = verifyCachedApk(apkFile, release.asset.sizeBytes, release.asset.sha256, release.tag)
        if (!isCurrentRelease(release)) return false
        if (verified) return true
        clearPendingInstall()
        _permissionDenied.value = false
        _status.value = UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release = release)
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
        val cachedRelease = decodeCachedRelease(local.cachedUpdateReleaseJson)
        if (pendingTag != null && pendingPath != null) lastPending = pendingTag to pendingPath
        if (cachedRelease != null) observeRelease(cachedRelease)
        val release = cachedRelease?.takeIf { it.tag == pendingTag }
        cleanupStaleFiles(pendingTag ?: cachedRelease?.tag)
        if (pendingTag == null || pendingPath == null) {
            if (pendingTag != null || pendingPath != null || local.pendingInstallAwaitingPermission) clearPendingInstall()
            return
        }
        val installed = ReleaseVersion.parse(installedVersion)
        val pendingVersion = ReleaseVersion.parseStrictTag(pendingTag)
        if (installed == null || pendingVersion == null || release == null || pendingVersion <= installed) {
            clearPendingInstall()
            return
        }
        val apkFile = File(pendingPath)
        if (verifyCachedApk(apkFile, release.asset.sizeBytes, release.asset.sha256, release.tag)) {
            _status.value = if (local.pendingInstallAwaitingPermission) {
                UpdateStatus.PermissionRequired(release, apkFile)
            } else {
                UpdateStatus.ReadyToInstall(release, apkFile)
            }
        } else {
            clearPendingInstall()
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
        if (matches && saved != null && isCurrentRelease(release)) {
            lastPending = tag to apkPath
        }
        return if (matches) saved else null
    }

    suspend fun clearPendingInstall() {
        updateCheckState {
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
