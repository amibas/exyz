package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import net.exyz.app.BuildConfig
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppRelease
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.ReleaseFailure
import net.exyz.app.data.ReleaseGateway
import net.exyz.app.data.ReleaseVersion
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateInstaller
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.data.isRateLimitBackoffActive
import net.exyz.app.data.isStartupCooldownActive
import java.io.File
import java.io.IOException

internal enum class UpdateSaveStep { ReleaseSnapshot, PendingInstall, PermissionMarker, PermissionClaim }

internal sealed interface UpdateFailureReason {
    data class SaveFailed(
        val step: UpdateSaveStep,
        val requiresCheck: Boolean = step == UpdateSaveStep.ReleaseSnapshot || step == UpdateSaveStep.PendingInstall,
    ) : UpdateFailureReason
    data object Network : UpdateFailureReason
    data class RateLimited(val retryAtMillis: Long) : UpdateFailureReason
    data object InvalidRelease : UpdateFailureReason
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : UpdateFailureReason
    data object PackageMissing : UpdateFailureReason
    data object MetadataRequired : UpdateFailureReason
    data object IntegrityMismatch : UpdateFailureReason
    data object InstallPermissionUnavailable : UpdateFailureReason
    data object InstallerLaunchFailed : UpdateFailureReason
}

internal sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object Current : UpdateStatus
    data object NoRelease : UpdateStatus
    data class Available(val release: AppRelease) : UpdateStatus
    data class Downloading(
        val release: AppRelease,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : UpdateStatus
    data class Verifying(val release: AppRelease) : UpdateStatus
    data class PermissionRequired(val release: AppRelease, val apkFile: File) : UpdateStatus
    data class ReadyToInstall(val release: AppRelease, val apkFile: File) : UpdateStatus
    data class Failed(
        val reason: UpdateFailureReason,
        val release: AppRelease? = null,
        val apkFile: File? = null,
    ) : UpdateStatus
}

internal interface UpdateInstallHost {
    fun openUnknownAppSourcesSettings(): UpdateLaunchResult
    fun launchInstaller(apkFile: File): UpdateLaunchResult
}

internal class AppUpdateViewModel(
    private val store: SettingsRepository,
    private val gateway: suspend (etag: String?, cachedReleaseJson: String?) -> ReleaseCheckResult,
    private val downloadApk: suspend (
        release: AppRelease,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
        onVerifying: () -> Unit,
    ) -> UpdateDownloadResult = { _, _, _ ->
        UpdateDownloadResult.Failed("Downloader not configured")
    },
    verifyCachedApk: suspend (File, Long, String, String) -> Boolean = { _, _, _, _ -> false },
    findCandidateApk: ((String?) -> File?)? = null,
    private val cancelActiveDownload: () -> Unit = {},
    private val releaseFinalizedFile: (File) -> Unit = {},
    cleanupStaleFiles: suspend (String?) -> Unit = {},
    apkCache: AppUpdateDownloader? = null,
    canRequestPackageInstalls: () -> Boolean = { false },
    installHost: UpdateInstallHost? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    installedVersion: String = BuildConfig.VERSION_NAME,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {

    constructor(
        store: SettingsRepository,
        releaseGateway: ReleaseGateway,
        downloader: AppUpdateDownloader,
        inspector: ApkInspector,
        installer: UpdateInstaller,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        store = store,
        gateway = { etag, cached -> releaseGateway.fetchLatest(etag, cached) },
        downloadApk = { release, onProgress, onVerifying ->
            kotlinx.coroutines.coroutineScope {
                val progressJob = launch {
                    downloader.progress.collect { progress ->
                        if (progress.totalBytes > 0L) {
                            onProgress(progress.bytesRead, progress.totalBytes)
                        }
                    }
                }
                try {
                    downloader.download(
                        downloadUrl = release.asset.downloadUrl,
                        expectedBytes = release.asset.sizeBytes,
                        expectedSha256 = release.asset.sha256,
                        tagName = release.tag,
                        onVerifying = onVerifying,
                    )
                } finally {
                    progressJob.cancel()
                }
            }
        },
        cancelActiveDownload = downloader::cancel,
        verifyCachedApk = downloader::verifyCachedApk,
        findCandidateApk = downloader::findCandidateApk,
        releaseFinalizedFile = downloader::releaseFinalizedFile,
        cleanupStaleFiles = { tag -> withContext(Dispatchers.IO) { downloader.cleanupStaleFiles(tag) } },
        apkCache = downloader,
        canRequestPackageInstalls = installer::canRequestPackageInstalls,
        clock = clock,
        installedVersion = inspector.installedPackage()?.versionName.orEmpty(),
    )

    private val scope: CoroutineScope = coroutineScope ?: viewModelScope
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private val _startupNotice = MutableStateFlow<AppRelease?>(null)
    val startupNotice: StateFlow<AppRelease?> = _startupNotice.asStateFlow()

    private val _lastCheckedAtMillis = MutableStateFlow<Long?>(null)
    val lastCheckedAtMillis: StateFlow<Long?> = _lastCheckedAtMillis.asStateFlow()

    private val _rateLimitResetAtMillis = MutableStateFlow<Long?>(null)
    val rateLimitResetAtMillis: StateFlow<Long?> = _rateLimitResetAtMillis.asStateFlow()

    private val _permissionDenied = MutableStateFlow(false)
    val permissionDenied: StateFlow<Boolean> = _permissionDenied.asStateFlow()

    private var activeDownloadJob: Job? = null
    @Volatile private var activeDownloadGeneration = 0L
    @Volatile private var checkGeneration = 0L
    private val actionMutex = Mutex()
    private val handoff = AppUpdateHandoff(
        store, scope, installedVersion, verifyCachedApk, findCandidateApk,
        cleanupStaleFiles, apkCache,
        canRequestPackageInstalls, installHost, _status, _permissionDenied, actionMutex,
        fetchLatest = ::fetchLatestRelease,
        onRetryOffer = { release, skipped -> updateNotice(false, release, skipped) },
        clock = clock,
        onChecked = { checkedAt -> _lastCheckedAtMillis.value = checkedAt },
        onRateLimit = { resetAt ->
            _rateLimitResetAtMillis.value = resetAt?.takeIf { isRateLimitBackoffActive(it, clock()) }
        },
    )

    init {
        scope.launch {
            actionMutex.withLock {
                val local = store.readUpdateCheckState()
                _lastCheckedAtMillis.value = local.lastUpdateCheckAtMillis
                _rateLimitResetAtMillis.value = local.updateRateLimitResetAtMillis
                    ?.takeIf { isRateLimitBackoffActive(it, clock()) }
                handoff.restorePendingInstall(local)
            }
            if (store.currentSettings().checkUpdatesOnStartup) {
                check(startup = true)
            }
        }
    }

    fun attachInstallHost(host: UpdateInstallHost) = handoff.attachInstallHost(host)
    fun detachInstallHost(host: UpdateInstallHost) = handoff.detachInstallHost(host)
    fun installReady() = handoff.installReady()
    fun openInstallPermissionSettings() = handoff.openInstallPermissionSettings()
    fun onHostResumed() = handoff.onHostResumed()

    fun setCheckOnStartup(enabled: Boolean) {
        store.edit { it.copy(checkUpdatesOnStartup = enabled) }
        if (!enabled) dismissStartupNotice()
    }

    fun checkNow() = check(startup = false)

    fun dismissStartupNotice() {
        _startupNotice.value = null
    }

    fun skipVersion(tag: String) {
        if (ReleaseVersion.parseStrictTag(tag) == null) return
        if (_startupNotice.value?.tag == tag) {
            dismissStartupNotice()
        }
        scope.launch {
            handoff.updateCheckState { it.copy(skippedUpdateVersion = tag) }
        }
    }

    fun startDownload() {
        val current = _status.value
        if (current is UpdateStatus.Downloading || current is UpdateStatus.Verifying) return
        val release = when (current) {
            is UpdateStatus.Available -> current.release
            is UpdateStatus.ReadyToInstall -> current.release
            is UpdateStatus.PermissionRequired -> current.release
            is UpdateStatus.Failed -> current.release
            else -> null
        } ?: return
        if (current is UpdateStatus.Failed && (
                current.reason is UpdateFailureReason.SaveFailed ||
                    current.reason is UpdateFailureReason.InvalidRelease ||
                    current.reason is UpdateFailureReason.RateLimited
                )
        ) return

        val previousJob = activeDownloadJob
        val generation = ++activeDownloadGeneration
        if (previousJob != null) {
            cancelActiveDownload()
            previousJob.cancel()
        }
        _permissionDenied.value = false
        _status.value = UpdateStatus.Downloading(
            release = release,
            bytesRead = 0L,
            totalBytes = release.asset.sizeBytes,
        )
        val initialHostGeneration = handoff.captureHostGeneration()
        var verifyingHostGeneration: Long? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previousJob?.join()
            val result = try {
                downloadApk(
                    release,
                    { bytesRead, totalBytes ->
                        _status.update { current ->
                            if (generation == activeDownloadGeneration && current is UpdateStatus.Downloading) {
                                current.copy(bytesRead = bytesRead, totalBytes = totalBytes)
                            } else current
                        }
                    },
                    {
                        if (generation == activeDownloadGeneration) {
                            if (verifyingHostGeneration == null) {
                                verifyingHostGeneration = handoff.captureHostGeneration()
                            }
                            _status.value = UpdateStatus.Verifying(release)
                        }
                    },
                )
            } catch (_: CancellationException) {
                if (generation == activeDownloadGeneration) {
                    _status.value = UpdateStatus.Available(release)
                }
                return@launch
            } catch (_: IOException) {
                UpdateDownloadResult.Failed("Network error")
            }
            try {
                actionMutex.withLock {
                    if (generation != activeDownloadGeneration || !handoff.isCurrentRelease(release)) return@withLock
                    handleDownloadResult(release, result, verifyingHostGeneration ?: initialHostGeneration)
                }
            } finally {
                // The current Release keeps retry files protected independently of this transfer.
                if (result is UpdateDownloadResult.Ready) releaseFinalizedFile(result.file)
            }
        }
        activeDownloadJob = job
        job.invokeOnCompletion {
            if (activeDownloadJob === job) activeDownloadJob = null
        }
        job.start()
    }

    fun cancelDownload() {
        val current = _status.value
        if (current !is UpdateStatus.Downloading) return
        activeDownloadGeneration++
        cancelActiveDownload()
        activeDownloadJob?.cancel()
        _status.value = UpdateStatus.Available(current.release)
    }

    fun retry() {
        when (val current = _status.value) {
            is UpdateStatus.Available -> startDownload()
            is UpdateStatus.ReadyToInstall -> installReady()
            is UpdateStatus.PermissionRequired -> openInstallPermissionSettings()
            is UpdateStatus.Failed -> when (current.reason) {
                is UpdateFailureReason.SaveFailed -> if (current.reason.step == UpdateSaveStep.PermissionMarker) {
                    openInstallPermissionSettings()
                } else {
                    checkGeneration++
                    handoff.retrySave(current)
                }
                is UpdateFailureReason.InstallerLaunchFailed -> {
                    if (current.release != null && current.apkFile != null) installReady() else checkNow()
                }
                is UpdateFailureReason.InstallPermissionUnavailable -> {
                    if (current.release != null && current.apkFile != null) openInstallPermissionSettings() else checkNow()
                }
                is UpdateFailureReason.InsufficientStorage,
                is UpdateFailureReason.PackageMissing,
                is UpdateFailureReason.IntegrityMismatch -> {
                    if (current.release != null) startDownload() else checkNow()
                }
                is UpdateFailureReason.MetadataRequired -> checkNow()
                is UpdateFailureReason.Network -> {
                    if (current.release != null) startDownload() else checkNow()
                }
                is UpdateFailureReason.RateLimited -> if (isRateLimitBackoffActive(current.reason.retryAtMillis, clock())) Unit else checkNow()
                is UpdateFailureReason.InvalidRelease -> checkNow()
            }
            else -> checkNow()
        }
    }

    private fun check(startup: Boolean) {
        val current = _status.value
        val returning = handoff.verifyingSettingsReturn
        if (handoff.saveFailure != null || current == UpdateStatus.Checking ||
            current is UpdateStatus.Downloading ||
            current is UpdateStatus.Verifying && !returning
        ) {
            return
        }
        val generation = ++checkGeneration
        val awaitingMetadata = current == UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
        if (!startup && !returning) _status.value = UpdateStatus.Checking
        scope.launch {
            val local = store.readUpdateCheckState()
            if (generation != checkGeneration) return@launch
            val now = clock()
            _lastCheckedAtMillis.value = local.lastUpdateCheckAtMillis

            if (isRateLimitBackoffActive(local.updateRateLimitResetAtMillis, now)) {
                val resetAt = checkNotNull(local.updateRateLimitResetAtMillis)
                _rateLimitResetAtMillis.value = resetAt
                if (!startup && !returning) actionMutex.withLock {
                    if (generation == checkGeneration && _status.value == UpdateStatus.Checking) {
                        _status.value = if (awaitingMetadata) current else UpdateStatus.Failed(UpdateFailureReason.RateLimited(resetAt))
                    }
                }
                return@launch
            }
            _rateLimitResetAtMillis.value = null

            if (startup && isStartupCooldownActive(local.lastUpdateCheckAtMillis, now)) return@launch
            if (startup && !keepStatusAfterStartup(startup)) _status.value = UpdateStatus.Checking
            val result = fetchLatestRelease(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
            if (generation != checkGeneration) return@launch
            val release = when (result) {
                is ReleaseCheckResult.Fetched -> result.release
                is ReleaseCheckResult.NotModified -> result.release
                else -> null
            }
            if (release != null) {
                if (handoff.saveFailure != null && handoff.isCurrentRelease(release)) return@launch
                val downloading = _status.value
                val activeRelease = when (downloading) {
                    is UpdateStatus.Downloading -> downloading.release
                    is UpdateStatus.Verifying -> downloading.release.takeIf { activeDownloadJob != null }
                    else -> null
                }
                if (activeRelease != null && handoff.isCurrentRelease(release)) return@launch
                handoff.observeRelease(release)
                if (activeRelease != null) {
                    activeDownloadGeneration++
                    cancelActiveDownload()
                    activeDownloadJob?.cancel()
                }
            }
            actionMutex.withLock {
                if (generation != checkGeneration) return@withLock
                if (release == null && (handoff.saveFailure != null || startup && activeDownloadJob != null)) return@withLock
                handleCheckResult(startup, local, result, awaitingMetadata, returning)
            }
        }
    }

    private suspend fun fetchLatestRelease(etag: String?, cachedReleaseJson: String?): ReleaseCheckResult = try {
        gateway(etag, cachedReleaseJson)
    } catch (_: IOException) {
        ReleaseCheckResult.Failed(ReleaseFailure.Network("Network error"))
    } catch (_: SerializationException) {
        ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
    }

    private suspend fun handleCheckResult(
        startup: Boolean,
        local: net.exyz.app.data.UpdateCheckState,
        result: ReleaseCheckResult,
        awaitingMetadata: Boolean,
        returning: Boolean,
    ) {
        val nowAfter = clock()
        val preservePending = keepStatusAfterStartup(startup || returning) || awaitingMetadata
        if (awaitingMetadata && _status.value == UpdateStatus.Checking &&
            result !is ReleaseCheckResult.Fetched && result !is ReleaseCheckResult.NotModified
        ) {
            _status.value = UpdateStatus.Failed(UpdateFailureReason.MetadataRequired)
        }
        when (result) {
            is ReleaseCheckResult.Fetched -> applyReleaseCheck(
                local = local,
                startup = startup,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            is ReleaseCheckResult.NotModified -> applyReleaseCheck(
                local = local,
                startup = startup,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            ReleaseCheckResult.NoRelease -> {
                handoff.updateCheckState {
                    it.copy(
                        lastUpdateCheckAtMillis = nowAfter,
                        updateRateLimitResetAtMillis = null,
                    )
                }
                _lastCheckedAtMillis.value = nowAfter
                _rateLimitResetAtMillis.value = null
                _startupNotice.value = null
                if (!preservePending) _status.value = UpdateStatus.NoRelease
            }
            is ReleaseCheckResult.Failed -> when (val failure = result.failure) {
                is ReleaseFailure.RateLimited -> {
                    handoff.updateCheckState { it.copy(updateRateLimitResetAtMillis = failure.retryAtMillis) }
                    _rateLimitResetAtMillis.value = failure.retryAtMillis
                    if (!preservePending) {
                        _status.value = UpdateStatus.Failed(UpdateFailureReason.RateLimited(failure.retryAtMillis))
                    }
                }
                is ReleaseFailure.InvalidRelease -> {
                    handoff.updateCheckState {
                        it.copy(lastUpdateCheckAtMillis = nowAfter, updateRateLimitResetAtMillis = null)
                    }
                    _lastCheckedAtMillis.value = nowAfter
                    _rateLimitResetAtMillis.value = null
                    if (!preservePending) _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease)
                }
                is ReleaseFailure.Network -> {
                    if (startup) {
                        handoff.updateCheckState {
                            it.copy(lastUpdateCheckAtMillis = nowAfter, updateRateLimitResetAtMillis = null)
                        }
                        _lastCheckedAtMillis.value = nowAfter
                        _rateLimitResetAtMillis.value = null
                    }
                    if (!preservePending) _status.value = UpdateStatus.Failed(UpdateFailureReason.Network)
                }
            }
        }
    }

    private suspend fun applyReleaseCheck(
        startup: Boolean,
        local: net.exyz.app.data.UpdateCheckState,
        release: AppRelease,
        etag: String?,
        cachedJson: String,
        checkedAtMillis: Long,
    ) {
        handoff.applyReleaseCheck(local, release, etag, cachedJson, checkedAtMillis)
        if (!handoff.isCurrentRelease(release)) return
        handoff.reconcileCandidate(release)
        if (!handoff.isCurrentRelease(release)) return
        updateNotice(startup, release, store.readUpdateCheckState().skippedUpdateVersion)
    }

    private suspend fun updateNotice(startup: Boolean, release: AppRelease, skippedTag: String?) {
        if (!handoff.isCurrentRelease(release)) return
        val skipped = skippedTag?.let(ReleaseVersion::parseStrictTag)
        val keepNotice = (startup || _startupNotice.value != null) &&
            store.currentSettings().checkUpdatesOnStartup

        if (_status.value == UpdateStatus.Current || (_status.value as? UpdateStatus.Failed)?.reason == UpdateFailureReason.InvalidRelease) {
            _startupNotice.value = null
            return
        }

        val suppressedBySkip = skipped != null && release.version <= skipped
        _startupNotice.value = if (keepNotice && !suppressedBySkip) release else null
    }

    private suspend fun handleDownloadResult(
        release: AppRelease,
        result: UpdateDownloadResult,
        expectedHostGeneration: Long,
    ) {
        when (result) {
            is UpdateDownloadResult.Ready -> handoff.downloadReady(release, result.file, expectedHostGeneration)
            UpdateDownloadResult.AlreadyRunning -> Unit
            UpdateDownloadResult.Cancelled -> {
                _status.value = UpdateStatus.Available(release)
            }
            is UpdateDownloadResult.InsufficientStorage -> {
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.InsufficientStorage(result.requiredBytes, result.availableBytes),
                    release = release,
                )
            }
            is UpdateDownloadResult.IntegrityFailed -> {
                handoff.clearPendingInstall(release)
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.IntegrityMismatch,
                    release = release,
                )
            }
            is UpdateDownloadResult.Failed -> {
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.Network,
                    release = release,
                )
            }
        }
    }

    private fun keepStatusAfterStartup(startup: Boolean): Boolean = startup && when (val status = _status.value) {
        is UpdateStatus.PermissionRequired, is UpdateStatus.ReadyToInstall, is UpdateStatus.Verifying -> true
        is UpdateStatus.Failed -> status.apkFile != null || status.reason == UpdateFailureReason.MetadataRequired ||
            status.reason == UpdateFailureReason.PackageMissing || status.reason == UpdateFailureReason.IntegrityMismatch
        else -> false
    }

}
