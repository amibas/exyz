package net.exyz.app.ui.pools

import kotlinx.coroutines.runBlocking
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class PoolBookmarkReadingTest {
    private val pool = PoolSummary(42, "comic", "", "series", true, 4, listOf(10, 11, 12, 13))
    private val progress = ReadingProgress(Site.E621, 42, 11, 1, 4, false, 100)
    private val rules = Blacklist("blocked")

    @Test
    fun quickReadMovesPastTheSavedPageWhenItIsHidden() = runBlocking {
        val posts = listOf(post(10), post(11, rating = "e"), post(12, tags = listOf("blocked")), post(13))
        val start = resolvePoolBookmarkStart(pool, emptyList(), progress, true, rules) { posts }
        assertEquals(13L, start)
        assertEquals(10L, resolvePoolBookmarkStart(pool, emptyList(), progress.copy(completed = true), true, rules) { posts })
    }

    @Test
    fun quickReadUsesOnlyCompletedEligibleDownloadsForTheActiveSiteWhenOffline() = runBlocking {
        val records = listOf(
            download(13, 3),
            download(10, 0),
            download(11, 1).copy(state = DownloadState.DOWNLOADING),
            download(12, 2).copy(tags = listOf("blocked")),
            download(11, 1).copy(site = Site.BLEP.id),
        )
        val local = downloadedPoolRecords(records, Site.E621, pool.id)
        assertEquals(13L, resolvePoolBookmarkStart(null, local, progress, true, rules) { error("Offline") })
        assertEquals(13L, resolvePoolBookmarkStart(pool, local, progress, true, rules) { throw IOException("Offline") })
        assertEquals(10L, resolvePoolBookmarkStart(null, local, null, true, rules) { error("Offline") })
    }

    @Test
    fun filteredOnlineMetadataTakesPrecedenceOverAnOlderDownload() = runBlocking {
        val onlyPage = pool.copy(postCount = 1, postIds = listOf(10))
        val start = resolvePoolBookmarkStart(onlyPage, listOf(download(10, 0)), null, true, rules) {
            listOf(post(10, rating = "e"))
        }
        assertNull(start)
    }

    @Test
    fun duplicateIdsStillAllowOfflineFallbackAfterAllRequestsFail() = runBlocking {
        val duplicate = pool.copy(postIds = listOf(10, 10, 13))
        val records = listOf(download(10, 0), download(13, 3))
        assertEquals(13L, resolvePoolBookmarkStart(duplicate, records, progress, true, rules) { throw IOException("Offline") })
        assertNull(resolvePoolBookmarkStart(duplicate, records, progress, true, rules) { emptyList() })
    }

    @Test
    fun onlineProgressChoosesTheNextOriginalOfflinePosition() = runBlocking {
        val records = listOf(download(10, 0), download(12, 4), download(13, 8))
        val savedOnline = progress.copy(lastPostId = 99, lastPageIndex = 5)
        assertEquals(13L, resolvePoolBookmarkStart(null, records, savedOnline, true, rules) { error("Offline") })
    }

    private fun download(id: Long, position: Int) = DownloadRecord(
        site = Site.E621.id, postId = id, filename = "$id.jpg", mime = "image/jpeg", sourceUrl = "",
        tags = listOf("comic"), rating = "s", poolId = pool.id, poolPosition = position,
        state = DownloadState.DONE, localUri = "content://local/$id",
    )

    private fun post(id: Long, rating: String = "s", tags: List<String> = emptyList()) = Post(
        id = id, preview = "", sample = "", original = "", video = "", ext = "jpg", width = 1, height = 1,
        score = 0, favorites = 0, rating = rating, artists = emptyList(), tags = tags, description = "",
        favorited = false, site = Site.E621,
    )
}
