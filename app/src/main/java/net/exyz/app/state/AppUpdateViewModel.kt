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
import net.exyz.app.data.decodeCachedRelease
import net.exyz.app.data.isRateLimitBackoffActive
import net.exyz.app.data.isStartupCooldownActive
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.io.IOException

internal sealed interface UpdateFailureReason {
    data object Network : UpdateFailureReason
    data class RateLimited(val retryAtMillis: Long) : UpdateFailureReason
    data object InvalidRelease : UpdateFailureReason
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : UpdateFailureReason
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
    private val verifyCachedApk: suspend (File, Long, String, String) -> Boolean = { _, _, _, _ -> false },
    private val cancelActiveDownload: () -> Unit = {},
    private val releaseFinalizedFile: (File) -> Unit = {},
    private val cleanupStaleFiles: suspend (String?) -> Unit = {},
    private val canRequestPackageInstalls: () -> Boolean = { false },
    private val installHost: UpdateInstallHost? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val installedVersion: String = BuildConfig.VERSION_NAME,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {

    constructor(
        store: SettingsRepository,
        releaseGateway: ReleaseGateway,
        downloader: AppUpdateDownloader,
        inspector: ApkInspector,
        installer: UpdateInstaller,
        clock: () -> Long = System::currentTimeMillis,
        installedVersion: String = BuildConfig.VERSION_NAME,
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
        releaseFinalizedFile = downloader::releaseFinalizedFile,
        cleanupStaleFiles = { tag -> withContext(Dispatchers.IO) { downloader.cleanupStaleFiles(tag) } },
        canRequestPackageInstalls = installer::canRequestPackageInstalls,
        clock = clock,
        installedVersion = installedVersion,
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
    private var activeDownloadGeneration = 0L
    private val actionMutex = Mutex()
    private val apkActionInFlight = AtomicBoolean(false)
    private var attachedHost: UpdateInstallHost? = installHost

    init {
        scope.launch {
            actionMutex.withLock {
                val local = store.readUpdateCheckState()
                _lastCheckedAtMillis.value = local.lastUpdateCheckAtMillis
                _rateLimitResetAtMillis.value = local.updateRateLimitResetAtMillis
                    ?.takeIf { isRateLimitBackoffActive(it, clock()) }
                restorePendingInstall(local)
            }
            if (store.currentSettings().checkUpdatesOnStartup) {
                check(startup = true)
            }
        }
    }

    fun attachInstallHost(host: UpdateInstallHost) {
        attachedHost = host
    }

    fun detachInstallHost(host: UpdateInstallHost) {
        if (attachedHost === host) {
            attachedHost = installHost
        }
    }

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
            updateCheckState { it.copy(skippedUpdateVersion = tag) }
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
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previousJob?.join()
            val result = try {
                downloadApk(
                    release,
                    { bytesRead, totalBytes ->
                        if (generation == activeDownloadGeneration) {
                            _status.value = UpdateStatus.Downloading(release, bytesRead, totalBytes)
                        }
                    },
                    {
                        if (generation == activeDownloadGeneration) {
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
            if (generation != activeDownloadGeneration) {
                if (result is UpdateDownloadResult.Ready) releaseFinalizedFile(result.file)
                return@launch
            }
            actionMutex.withLock {
                if (generation == activeDownloadGeneration) {
                    handleDownloadResult(release, result)
                }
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

    fun installReady() {
        val current = _status.value
        val (release, apkFile) = when (current) {
            is UpdateStatus.ReadyToInstall -> current.release to current.apkFile
            is UpdateStatus.PermissionRequired -> current.release to current.apkFile
            is UpdateStatus.Failed -> {
                val r = current.release
                val f = current.apkFile
                if (r != null && f != null &&
                    (current.reason is UpdateFailureReason.InstallerLaunchFailed ||
                        current.reason is UpdateFailureReason.InstallPermissionUnavailable)
                ) {
                    r to f
                } else {
                    return
                }
            }
            else -> return
        }

        if (!apkActionInFlight.compareAndSet(false, true)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                actionMutex.withLock {
                    if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) {
                        return@withLock
                    }
                    if (!verifyPendingApk(release, apkFile)) return@withLock
                    persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false)
                    _permissionDenied.value = false
                    if (!canRequestPackageInstalls()) {
                        _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                        return@withLock
                    }
                    _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                    attachedHost?.let { launchInstaller(it, release, apkFile) }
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
        val (release, apkFile) = when (current) {
            is UpdateStatus.PermissionRequired -> current.release to current.apkFile
            is UpdateStatus.ReadyToInstall -> current.release to current.apkFile
            is UpdateStatus.Failed -> {
                val r = current.release
                val f = current.apkFile
                if (r != null && f != null &&
                    current.reason is UpdateFailureReason.InstallPermissionUnavailable
                ) {
                    r to f
                } else {
                    return
                }
            }
            else -> return
        }

        if (!apkActionInFlight.compareAndSet(false, true)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                actionMutex.withLock {
                    if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) {
                        return@withLock
                    }
                    if (!verifyPendingApk(release, apkFile)) return@withLock
                    persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = true)
                    val result = attachedHost?.openUnknownAppSourcesSettings() ?: UpdateLaunchResult.Unavailable
                    if (result == UpdateLaunchResult.Launched) {
                        _permissionDenied.value = false
                        _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                    } else {
                        persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false)
                        _permissionDenied.value = true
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
        scope.launch {
            actionMutex.withLock {
                val local = store.readUpdateCheckState()
                _rateLimitResetAtMillis.value = local.updateRateLimitResetAtMillis
                    ?.takeIf { isRateLimitBackoffActive(it, clock()) }
                if (!local.pendingInstallAwaitingPermission) return@withLock
                val pendingTag = local.pendingInstallTag ?: return@withLock
                val pendingPath = local.pendingInstallApkPath ?: return@withLock
                if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) return@withLock

                // Claim the one-time resume while holding the mutex.
                if (updateCheckState { it.copy(pendingInstallAwaitingPermission = false) } == null) return@withLock

                val installed = ReleaseVersion.parse(installedVersion)
                val pendingVersion = ReleaseVersion.parseStrictTag(pendingTag)
                val release = currentReleaseForTag(pendingTag)
                    ?: decodeCachedRelease(local.cachedUpdateReleaseJson)?.takeIf { it.tag == pendingTag }
                if (installed == null || pendingVersion == null || release == null) {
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
                    // Permission still denied: never reopen Settings; remain ReadyToInstall.
                    _permissionDenied.value = true
                    _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                }
            }
        }
    }

    fun retry() {
        when (val current = _status.value) {
            is UpdateStatus.Available -> startDownload()
            is UpdateStatus.ReadyToInstall -> installReady()
            is UpdateStatus.PermissionRequired -> openInstallPermissionSettings()
            is UpdateStatus.Failed -> when (current.reason) {
                is UpdateFailureReason.InstallerLaunchFailed -> {
                    if (current.release != null && current.apkFile != null) installReady() else checkNow()
                }
                is UpdateFailureReason.InstallPermissionUnavailable -> {
                    if (current.release != null && current.apkFile != null) openInstallPermissionSettings() else checkNow()
                }
                is UpdateFailureReason.InsufficientStorage,
                is UpdateFailureReason.IntegrityMismatch -> {
                    if (current.release != null) startDownload() else checkNow()
                }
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
        if (current == UpdateStatus.Checking ||
            current is UpdateStatus.Downloading ||
            current is UpdateStatus.Verifying
        ) {
            return
        }
        if (!startup) {
            _status.value = UpdateStatus.Checking
        }
        scope.launch {
            val local = store.readUpdateCheckState()
            val now = clock()
            _lastCheckedAtMillis.value = local.lastUpdateCheckAtMillis

            if (isRateLimitBackoffActive(local.updateRateLimitResetAtMillis, now)) {
                val resetAt = checkNotNull(local.updateRateLimitResetAtMillis)
                _rateLimitResetAtMillis.value = resetAt
                if (!startup) _status.value = UpdateStatus.Failed(UpdateFailureReason.RateLimited(resetAt))
                return@launch
            }
            _rateLimitResetAtMillis.value = null

            if (startup && isStartupCooldownActive(local.lastUpdateCheckAtMillis, now)) return@launch
            if (startup && !isPendingInstallStatus()) _status.value = UpdateStatus.Checking
            val result = try {
                gateway(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
            } catch (_: IOException) {
                ReleaseCheckResult.Failed(ReleaseFailure.Network("Network error"))
            } catch (_: SerializationException) {
                ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
            }

            actionMutex.withLock { handleCheckResult(startup, local, result) }
        }
    }

    private suspend fun handleCheckResult(
        startup: Boolean,
        local: net.exyz.app.data.UpdateCheckState,
        result: ReleaseCheckResult,
    ) {
        val nowAfter = clock()
        val preservePending = keepStatusAfterStartup(startup)
        when (result) {
            is ReleaseCheckResult.Fetched -> applyReleaseCheck(
                local = local,
                startup = startup,
                keepPending = true,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            is ReleaseCheckResult.NotModified -> applyReleaseCheck(
                local = local,
                startup = startup,
                keepPending = true,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            ReleaseCheckResult.NoRelease -> {
                updateCheckState {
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
                    updateCheckState { it.copy(updateRateLimitResetAtMillis = failure.retryAtMillis) }
                    _rateLimitResetAtMillis.value = failure.retryAtMillis
                    if (!preservePending) {
                        _status.value = UpdateStatus.Failed(UpdateFailureReason.RateLimited(failure.retryAtMillis))
                    }
                }
                is ReleaseFailure.InvalidRelease -> {
                    updateCheckState {
                        it.copy(lastUpdateCheckAtMillis = nowAfter, updateRateLimitResetAtMillis = null)
                    }
                    _lastCheckedAtMillis.value = nowAfter
                    _rateLimitResetAtMillis.value = null
                    if (!preservePending) _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease)
                }
                is ReleaseFailure.Network -> {
                    if (startup) {
                        updateCheckState {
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
        keepPending: Boolean,
        release: AppRelease,
        etag: String?,
        cachedJson: String,
        checkedAtMillis: Long,
    ) {
        val skipped = local.skippedUpdateVersion?.let(ReleaseVersion::parseStrictTag)
        val clearedSkip = skipped != null && release.version > skipped
        val nextSkipped = if (clearedSkip) null else local.skippedUpdateVersion
        val matchingPendingPath = if (keepPending && local.pendingInstallTag == release.tag) local.pendingInstallApkPath else null
        val pendingFile = matchingPendingPath?.let(::File)
        val matchingPending = pendingFile?.takeIf {
            verifyCachedApk(it, release.asset.sizeBytes, release.asset.sha256, release.tag)
        }

        updateCheckState {
            it.copy(
                skippedUpdateVersion = nextSkipped,
                lastUpdateCheckAtMillis = checkedAtMillis,
                lastUpdateEtag = etag,
                cachedUpdateReleaseJson = cachedJson,
                updateRateLimitResetAtMillis = null,
                pendingInstallTag = if (matchingPending != null) it.pendingInstallTag else null,
                pendingInstallApkPath = matchingPending?.absolutePath,
                pendingInstallAwaitingPermission = matchingPending != null && it.pendingInstallAwaitingPermission,
            )
        }
        _lastCheckedAtMillis.value = checkedAtMillis
        _rateLimitResetAtMillis.value = null
        val keepNotice = (startup || _startupNotice.value != null) &&
            store.currentSettings().checkUpdatesOnStartup

        val installed = ReleaseVersion.parse(installedVersion)
        if (installed == null) {
            _startupNotice.value = null
            _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease, release)
            return
        }

        if (release.version <= installed) {
            clearPendingInstall()
            _permissionDenied.value = false
            _startupNotice.value = null
            _status.value = UpdateStatus.Current
            return
        }

        _status.value = if (matchingPending != null) {
            val awaiting = local.pendingInstallAwaitingPermission && !canRequestPackageInstalls()
            if (awaiting) UpdateStatus.PermissionRequired(release, matchingPending)
            else UpdateStatus.ReadyToInstall(release, matchingPending)
        } else {
            UpdateStatus.Available(release)
        }

        val suppressedBySkip = skipped != null && release.version <= skipped
        _startupNotice.value = if (keepNotice && !suppressedBySkip) release else null
    }

    private suspend fun handleDownloadResult(release: AppRelease, result: UpdateDownloadResult) {
        when (result) {
            is UpdateDownloadResult.Ready -> {
                val file = result.file
                persistPendingInstall(release.tag, file.absolutePath, awaitingPermission = false)
                releaseFinalizedFile(file)
                _permissionDenied.value = false
                if (!canRequestPackageInstalls()) {
                    _status.value = UpdateStatus.PermissionRequired(release, file)
                    return
                }
                _status.value = UpdateStatus.ReadyToInstall(release, file)
                attachedHost?.let { launchInstaller(it, release, file) }
            }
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
                clearPendingInstall()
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

    private fun isPendingInstallStatus(): Boolean = _status.value is UpdateStatus.PermissionRequired ||
        _status.value is UpdateStatus.ReadyToInstall

    private fun keepStatusAfterStartup(startup: Boolean): Boolean = startup && isPendingInstallStatus()

    private suspend fun verifyPendingApk(release: AppRelease, apkFile: File): Boolean {
        if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) return false
        if (verifyCachedApk(apkFile, release.asset.sizeBytes, release.asset.sha256, release.tag)) return true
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

    private suspend fun restorePendingInstall(local: net.exyz.app.data.UpdateCheckState) {
        val pendingTag = local.pendingInstallTag
        val pendingPath = local.pendingInstallApkPath
        val cachedRelease = decodeCachedRelease(local.cachedUpdateReleaseJson)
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

    private fun currentReleaseForTag(tag: String): AppRelease? = when (val current = _status.value) {
        is UpdateStatus.Available -> current.release.takeIf { it.tag == tag }
        is UpdateStatus.Downloading -> current.release.takeIf { it.tag == tag }
        is UpdateStatus.Verifying -> current.release.takeIf { it.tag == tag }
        is UpdateStatus.PermissionRequired -> current.release.takeIf { it.tag == tag }
        is UpdateStatus.ReadyToInstall -> current.release.takeIf { it.tag == tag }
        is UpdateStatus.Failed -> current.release?.takeIf { it.tag == tag }
        else -> null
    }

    private suspend fun persistPendingInstall(
        tag: String,
        apkPath: String,
        awaitingPermission: Boolean,
    ) {
        updateCheckState {
            it.copy(
                pendingInstallTag = tag,
                pendingInstallApkPath = apkPath,
                pendingInstallAwaitingPermission = awaitingPermission,
            )
        }
    }

    private suspend fun clearPendingInstall() {
        updateCheckState {
            it.copy(
                pendingInstallTag = null,
                pendingInstallApkPath = null,
                pendingInstallAwaitingPermission = false,
            )
        }
    }

    private suspend fun updateCheckState(
        transform: (net.exyz.app.data.UpdateCheckState) -> net.exyz.app.data.UpdateCheckState,
    ): net.exyz.app.data.UpdateCheckState? = try {
        store.editUpdateCheckState(transform)
    } catch (_: IOException) {
        null
    }
}
