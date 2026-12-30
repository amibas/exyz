package net.exyz.app.ui.about

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.data.AppRelease
import net.exyz.app.data.ReleaseApkAsset
import net.exyz.app.data.ReleaseDigestSource
import net.exyz.app.data.ReleaseVersion
import net.exyz.app.data.SettingsRepository
import net.exyz.app.state.UpdateStatus
import java.io.IOException

internal const val TEST_RELEASE_SHA256 =
    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

internal fun sampleRelease(
    tag: String = "v2.0.0",
    name: String? = "Spring Release",
    body: String? = "## 中文\n- 修复了 **缓存** 问题\n\n## English\n- Fixed **image** loading with `cache`",
    publishedAt: String? = "2026-12-20T12:00:00Z",
    sizeBytes: Long = 1_000_000L,
): AppRelease = AppRelease(
    tag = tag,
    version = checkNotNull(ReleaseVersion.parseStrictTag(tag)),
    name = name,
    body = body,
    publishedAt = publishedAt,
    htmlUrl = "https://github.com/amibas/exyz/releases/tag/$tag",
    asset = ReleaseApkAsset(
        name = "Exyz-$tag.apk",
        downloadUrl = "https://github.com/amibas/exyz/releases/download/$tag/Exyz-$tag.apk",
        sizeBytes = sizeBytes,
        contentType = "application/vnd.android.package-archive",
        sha256 = TEST_RELEASE_SHA256,
        digestSource = ReleaseDigestSource.NATIVE_DIGEST,
    ),
)

internal fun cachedReleaseJson(release: AppRelease): String =
    """{"tag":"${release.tag}","htmlUrl":"${release.htmlUrl}","asset":{"name":"${release.asset.name}","downloadUrl":"${release.asset.downloadUrl}","sizeBytes":${release.asset.sizeBytes},"sha256":"${release.asset.sha256}","digestSource":"NATIVE_DIGEST"}}"""

internal fun startupUpdatesPreferences() = preferencesOf(
    booleanPreferencesKey("check_updates_on_startup") to true,
)

internal class UpdateTestWaits(
    private val scenario: String,
    private val status: () -> UpdateStatus?,
    private val store: SettingsRepository,
    private val actions: Job,
    private val settings: () -> Int,
    private val installers: () -> Int,
    private val remainingMillis: () -> Long = { 5_000 },
) {
    suspend fun await(expected: String, block: suspend () -> Unit) {
        if (withTimeoutOrNull(remainingMillis()) { block() } != null) return
        val last = status()?.javaClass?.simpleName ?: "Uninitialized"
        val record = withTimeoutOrNull(1_000) { store.readUpdateCheckState() }
        throw AssertionError(
            "$scenario expected=$expected last=$last " +
                "snapshot=${record?.let { it.cachedUpdateReleaseJson != null }} " +
                "pending=${record?.let { it.pendingInstallApkPath != null || it.pendingInstallTag != null }} " +
                "awaitingPermission=${record?.pendingInstallAwaitingPermission} " +
                "settings=${settings()} installers=${installers()}",
        )
    }

    suspend fun awaitModelActions(expected: String) {
        val children = actions.children.toList()
        await(expected) { children.joinAll() }
    }
}

internal class TestPreferencesDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    var rejectWrites = false
    var rejectKey: String? = null
    var rejectAfterCommit = false
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        mutex.withLock {
            val next = transform(state.value)
            val keyFailed = rejectKey != null && next.asMap().any { (key, value) ->
                key.name == rejectKey && value != state.value.asMap()[key]
            }
            val failed = rejectWrites || keyFailed
            if (!failed || rejectAfterCommit) state.value = next
            if (failed) throw IOException("Cannot save settings")
            next
        }
}
