package net.exyz.app.ui.about

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.data.AppRelease
import net.exyz.app.data.ReleaseApkAsset
import net.exyz.app.data.ReleaseDigestSource
import net.exyz.app.data.ReleaseVersion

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

internal class TestPreferencesDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        mutex.withLock {
            val next = transform(state.value)
            state.value = next
            next
        }
}
