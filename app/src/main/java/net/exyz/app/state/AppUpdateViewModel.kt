package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import net.exyz.app.BuildConfig
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppRelease
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.MIN_RATE_LIMIT_BACKOFF_MILLIS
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
import org.json.JSONException
import java.io.File
import java.io.IOException

internal sealed interface UpdateFailureReason {
    data object Network : UpdateFailureReason
    data class RateLimited(val retryAtMillis: Long) : UpdateFailureReason
    data class InvalidRelease(val releasePageUrl: String? = null) : UpdateFailureReason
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
    fun canRequestPackageInstalls(): Boolean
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
    private val cancelActiveDownload: () -> Unit = {},
    private val verifyApk: suspend (file: File, tagName: String) -> Boolean = { _, _ -> false },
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
        verifyApk = { file, tagName ->
            withContext(Dispatchers.IO) { inspector.verify(file, tagName) }
        },
        installHost = object : UpdateInstallHost {
            override fun canRequestPackageInstalls(): Boolean = installer.canRequestPackageInstalls()
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult = UpdateLaunchResult.Unavailable
            override fun launchInstaller(apkFile: File): UpdateLaunchResult = UpdateLaunchResult.Unavailable
        },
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
    private var attachedHost: UpdateInstallHost? = installHost

    init {
        scope.launch {
            val local = store.readUpdateCheckState()
            _lastCheckedAtMillis.value = local.lastUpdateCheckAtMillis
            _rateLimitResetAtMillis.value = local.updateRateLimitResetAtMillis
                ?.takeIf { isRateLimitBackoffActive(it, clock()) }
            val restored = restorePendingInstall(local)
            if (!restored && store.currentSettings().checkUpdatesOnStartup) {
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
            _startupNotice.value = null
        }
        scope.launch {
            store.editUpdateCheckState { it.copy(skippedUpdateVersion = tag) }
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
        if (current is UpdateStatus.Failed && current.reason is UpdateFailureReason.InvalidRelease) return

        _permissionDenied.value = false
        _status.value = UpdateStatus.Downloading(
            release = release,
            bytesRead = 0L,
            totalBytes = release.asset.sizeBytes,
        )
        activeDownloadJob = scope.launch {
            val result = try {
                downloadApk(
                    release,
                    { bytesRead, totalBytes ->
                        if (_status.value is UpdateStatus.Downloading) {
                            _status.value = UpdateStatus.Downloading(release, bytesRead, totalBytes)
                        }
                    },
                    {
                        _status.value = UpdateStatus.Verifying(release)
                    },
                )
            } catch (_: CancellationException) {
                if (_status.value is UpdateStatus.Downloading || _status.value is UpdateStatus.Verifying) {
                    _status.value = UpdateStatus.Available(release)
                }
                return@launch
            } catch (_: IOException) {
                UpdateDownloadResult.Failed("Network error")
            } finally {
                activeDownloadJob = null
            }
            handleDownloadResult(release, result)
        }
    }

    fun cancelDownload() {
        val current = _status.value
        if (current !is UpdateStatus.Downloading) return
        cancelActiveDownload()
        activeDownloadJob?.cancel()
        activeDownloadJob = null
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

        scope.launch {
            if (!apkFile.isFile || !verifyApk(apkFile, release.tag)) {
                apkFile.delete()
                clearPendingInstall()
                _permissionDenied.value = false
                _status.value = UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release = release)
                return@launch
            }
            persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = false)
            val host = attachedHost
            if (host == null || !host.canRequestPackageInstalls()) {
                _permissionDenied.value = false
                _status.value = UpdateStatus.PermissionRequired(release, apkFile)
                return@launch
            }
            _permissionDenied.value = false
            _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
            if (host.launchInstaller(apkFile) == UpdateLaunchResult.Unavailable) {
                _status.value = UpdateStatus.Failed(
                    reason = UpdateFailureReason.InstallerLaunchFailed,
                    release = release,
                    apkFile = apkFile,
                )
            }
        }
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

        scope.launch {
            if (!apkFile.isFile || !verifyApk(apkFile, release.tag)) {
                apkFile.delete()
                clearPendingInstall()
                _permissionDenied.value = false
                _status.value = UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release = release)
                return@launch
            }
            persistPendingInstall(release.tag, apkFile.absolutePath, awaitingPermission = true)
            val host = attachedHost
            val result = host?.openUnknownAppSourcesSettings() ?: UpdateLaunchResult.Unavailable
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
    }

    fun onHostResumed() {
        scope.launch {
            val local = store.readUpdateCheckState()
            if (local.updateRateLimitResetAtMillis != null &&
                !isRateLimitBackoffActive(local.updateRateLimitResetAtMillis, clock())
            ) {
                _rateLimitResetAtMillis.value = null
            }
            val pendingTag = local.pendingInstallTag ?: return@launch
            val pendingPath = local.pendingInstallApkPath ?: return@launch
            if (!local.pendingInstallAwaitingPermission) return@launch

            // Clear flag before re-checking permission so auto-resume runs at most once.
            store.editUpdateCheckState { it.copy(pendingInstallAwaitingPermission = false) }

            val installed = ReleaseVersion.parse(installedVersion)
            val pendingVersion = ReleaseVersion.parseStrictTag(pendingTag)
            val release = currentReleaseForTag(pendingTag)
                ?: decodeCachedRelease(local.cachedUpdateReleaseJson)?.takeIf { it.tag == pendingTag }

            if (installed == null || pendingVersion == null || release == null) {
                clearPendingInstall()
                return@launch
            }
            if (pendingVersion <= installed) {
                clearPendingInstall()
                _permissionDenied.value = false
                _status.value = UpdateStatus.Current
                return@launch
            }

            val apkFile = File(pendingPath)
            if (!apkFile.isFile || !verifyApk(apkFile, release.tag)) {
                apkFile.delete()
                clearPendingInstall()
                _permissionDenied.value = false
                _status.value = UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release = release)
                return@launch
            }

            val host = attachedHost
            if (host != null && host.canRequestPackageInstalls()) {
                _permissionDenied.value = false
                _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
                if (host.launchInstaller(apkFile) == UpdateLaunchResult.Unavailable) {
                    _status.value = UpdateStatus.Failed(
                        reason = UpdateFailureReason.InstallerLaunchFailed,
                        release = release,
                        apkFile = apkFile,
                    )
                }
            } else {
                // Permission still denied: never reopen Settings; remain ReadyToInstall.
                _permissionDenied.value = true
                _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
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
                is UpdateFailureReason.RateLimited -> checkNow()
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
                if (!startup) {
                    _status.value = UpdateStatus.Failed(UpdateFailureReason.RateLimited(resetAt))
                }
                return@launch
            }
            _rateLimitResetAtMillis.value = null

            if (startup && isStartupCooldownActive(local.lastUpdateCheckAtMillis, now)) {
                return@launch
            }

            if (startup) {
                _status.value = UpdateStatus.Checking
            }

            val result = try {
                gateway(local.lastUpdateEtag, local.cachedUpdateReleaseJson)
            } catch (_: IOException) {
                ReleaseCheckResult.Failed(ReleaseFailure.Network("Network error"))
            } catch (_: JSONException) {
                ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
            } catch (_: SerializationException) {
                ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
            }

            handleCheckResult(startup, local, result)
        }
    }

    private suspend fun handleCheckResult(
        startup: Boolean,
        local: net.exyz.app.data.UpdateCheckState,
        result: ReleaseCheckResult,
    ) {
        val nowAfter = clock()
        when (result) {
            is ReleaseCheckResult.Fetched -> applyReleaseCheck(
                startup = startup,
                local = local,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            is ReleaseCheckResult.NotModified -> applyReleaseCheck(
                startup = startup,
                local = local,
                release = result.release,
                etag = result.etag,
                cachedJson = result.cachedReleaseJson,
                checkedAtMillis = nowAfter,
            )
            ReleaseCheckResult.NoRelease -> {
                store.editUpdateCheckState {
                    it.copy(
                        lastUpdateCheckAtMillis = nowAfter,
                        updateRateLimitResetAtMillis = null,
                    )
                }
                _lastCheckedAtMillis.value = nowAfter
                _rateLimitResetAtMillis.value = null
                _status.value = UpdateStatus.NoRelease
            }
            is ReleaseCheckResult.Failed -> {
                when (val failure = result.failure) {
                    is ReleaseFailure.RateLimited -> {
                        store.editUpdateCheckState {
                            it.copy(updateRateLimitResetAtMillis = failure.retryAtMillis)
                        }
                        _rateLimitResetAtMillis.value = failure.retryAtMillis
                        _status.value = UpdateStatus.Failed(
                            UpdateFailureReason.RateLimited(failure.retryAtMillis),
                        )
                    }
                    is ReleaseFailure.InvalidRelease -> {
                        store.editUpdateCheckState {
                            it.copy(
                                lastUpdateCheckAtMillis = nowAfter,
                                updateRateLimitResetAtMillis = null,
                            )
                        }
                        _lastCheckedAtMillis.value = nowAfter
                        _rateLimitResetAtMillis.value = null
                        _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease())
                    }
                    is ReleaseFailure.Network -> {
                        _status.value = UpdateStatus.Failed(UpdateFailureReason.Network)
                    }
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
        val skipped = local.skippedUpdateVersion?.let(ReleaseVersion::parseStrictTag)
        val clearedSkip = skipped != null && release.version > skipped
        val nextSkipped = if (clearedSkip) null else local.skippedUpdateVersion

        store.editUpdateCheckState {
            it.copy(
                skippedUpdateVersion = nextSkipped,
                lastUpdateCheckAtMillis = checkedAtMillis,
                lastUpdateEtag = etag,
                cachedUpdateReleaseJson = cachedJson,
                updateRateLimitResetAtMillis = null,
            )
        }
        _lastCheckedAtMillis.value = checkedAtMillis
        _rateLimitResetAtMillis.value = null

        val installed = ReleaseVersion.parse(installedVersion)
        if (installed == null) {
            _status.value = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease(release.pageUrl), release)
            return
        }

        if (release.version <= installed) {
            if (local.pendingInstallTag != null) clearPendingInstall()
            _permissionDenied.value = false
            _status.value = UpdateStatus.Current
            return
        }

        val matchingPending = if (local.pendingInstallTag == release.tag && local.pendingInstallApkPath != null) {
            File(local.pendingInstallApkPath).takeIf { it.isFile && verifyApk(it, release.tag) }
        } else {
            null
        }
        _status.value = if (matchingPending != null) {
            UpdateStatus.ReadyToInstall(release, matchingPending)
        } else {
            UpdateStatus.Available(release)
        }

        val suppressedBySkip = skipped != null && release.version <= skipped
        if (startup && store.currentSettings().checkUpdatesOnStartup && !suppressedBySkip) {
            _startupNotice.value = release
        }
    }

    private suspend fun handleDownloadResult(release: AppRelease, result: UpdateDownloadResult) {
        when (result) {
            is UpdateDownloadResult.Ready -> {
                val file = result.file
                persistPendingInstall(release.tag, file.absolutePath, awaitingPermission = false)
                _permissionDenied.value = false
                val host = attachedHost
                if (host != null && host.canRequestPackageInstalls()) {
                    _status.value = UpdateStatus.ReadyToInstall(release, file)
                    if (host.launchInstaller(file) == UpdateLaunchResult.Unavailable) {
                        _status.value = UpdateStatus.Failed(
                            reason = UpdateFailureReason.InstallerLaunchFailed,
                            release = release,
                            apkFile = file,
                        )
                    }
                } else {
                    _status.value = UpdateStatus.PermissionRequired(release, file)
                }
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
                if (result.httpCode == 429) {
                    val retryAt = clock() + MIN_RATE_LIMIT_BACKOFF_MILLIS
                    store.editUpdateCheckState { it.copy(updateRateLimitResetAtMillis = retryAt) }
                    _rateLimitResetAtMillis.value = retryAt
                    _status.value = UpdateStatus.Failed(
                        reason = UpdateFailureReason.RateLimited(retryAt),
                        release = release,
                    )
                } else {
                    _status.value = UpdateStatus.Failed(
                        reason = UpdateFailureReason.Network,
                        release = release,
                    )
                }
            }
        }
    }

    private suspend fun restorePendingInstall(local: net.exyz.app.data.UpdateCheckState): Boolean {
        val pendingTag = local.pendingInstallTag ?: return false
        val pendingPath = local.pendingInstallApkPath ?: return false
        val installed = ReleaseVersion.parse(installedVersion)
        val pendingVersion = ReleaseVersion.parseStrictTag(pendingTag)
        val release = decodeCachedRelease(local.cachedUpdateReleaseJson)?.takeIf { it.tag == pendingTag }
        if (installed == null || pendingVersion == null || release == null || pendingVersion <= installed) {
            clearPendingInstall()
            return false
        }
        val apkFile = File(pendingPath)
        if (!apkFile.isFile || !verifyApk(apkFile, release.tag)) {
            clearPendingInstall()
            return false
        }
        _status.value = if (local.pendingInstallAwaitingPermission) {
            UpdateStatus.PermissionRequired(release, apkFile)
        } else {
            UpdateStatus.ReadyToInstall(release, apkFile)
        }
        return true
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
        store.editUpdateCheckState {
            it.copy(
                pendingInstallTag = tag,
                pendingInstallApkPath = apkPath,
                pendingInstallAwaitingPermission = awaitingPermission,
            )
        }
    }

    private suspend fun clearPendingInstall() {
        store.editUpdateCheckState {
            it.copy(
                pendingInstallTag = null,
                pendingInstallApkPath = null,
                pendingInstallAwaitingPermission = false,
            )
        }
    }
}
