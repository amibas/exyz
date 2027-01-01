package net.exyz.app.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Page
import net.exyz.app.model.Site
import org.junit.Assert.*
import org.junit.Test

class LibraryFiltersTest {
    private val image = DownloadRecord(
        site = "e621", postId = 119, filename = "fox.png", mime = "image/png", ext = "png",
        artists = listOf("artist_name"), tags = listOf("red_fox"), poolName = "Forest Walk", poolId = 48,
        state = DownloadState.DONE, sourceUrl = "",
    )

    @Test fun poolNamesArtistsAndIdsCombineWithStatusAndMedia() {
        val completed = DownloadFilter(state = DownloadState.DONE, media = DownloadMedia.IMAGE,
            grouping = DownloadGrouping.POOL)
        for (keyword in listOf("  FOX.png ", "artist name", "red Fox", "forest walk", "#48", "119")) {
            assertTrue(keyword, completed.copy(query = keyword).matches(image))
        }
        assertFalse(completed.matches(image.copy(state = DownloadState.QUEUED)))
        assertFalse(completed.matches(image.copy(poolId = null)))
        assertFalse(completed.matches(image.copy(ext = "gif", mime = "image/gif")))
        val video = image.copy(ext = "webm", mime = "video/webm", state = DownloadState.FAILED)
        assertFalse(completed.matches(video))
        assertTrue(DownloadFilter(media = DownloadMedia.VIDEO, state = DownloadState.FAILED).matches(video))
        assertTrue(DownloadFilter().matches(video))
    }

    @Test fun filteredFavoritesAreAlwaysScopedToTheAccountAndSafeModeWins() {
        val filter = FavoriteFilter("  fox   -forest  ", type = "png", rating = "q", order = "score")
        assertEquals("fav:amy fox -forest type:png rating:q order:score", filter.searchTags(Site.E621, "amy", "824", false))
        assertEquals("fav:!824 fox -forest type:png rating:s order:score", filter.searchTags(Site.BLEP, "am y", "824", true))
        assertNull(filter.searchTags(Site.BLEP, "am y", null, true))
        assertEquals("fav:!824 fox -forest type:png rating:s order:score", filter.searchTags(Site.FLOOFGENS, "amy", "824", true))
        assertEquals("fav:amy id:123", FavoriteFilter("123").searchTags(Site.FLOOFGENS, "amy", null, false))
        for (id in listOf("123", "#123", "id:123")) {
            assertEquals("fav:amy id:123", FavoriteFilter(id).searchTags(Site.BLEP, "amy", null, false))
        }
        for (invalid in listOf("fav:bob", "fox ~fav:bob", "-favoritedby:amy", "rating:e", "order:random", "( dog )")) {
            assertNull(invalid, FavoriteFilter(invalid).searchTags(Site.E621, "amy", null, true))
        }
    }

    @Test fun latePreviousPageCannotReplaceAChangedSearch() = runBlocking {
        val pages = Paginator<Long>(this) { it }
        val old = CompletableDeferred<List<Long>>()
        val results = mutableListOf<List<Long>>()
        fun load(reset: Boolean, fetch: suspend () -> List<Long>) = pages.load(
            reset = reset, pageSize = 2, isCurrent = { true }, onStart = {}, fetch = { Page(fetch()) },
            onSuccess = { posts, _, _ -> results.add(posts.items) }, onFailure = { throw it },
        )
        load(false) { withContext(NonCancellable) { old.await() } }
        yield()
        load(true) { listOf(25L) }
        yield()
        old.complete(listOf(2L, 3L))
        yield()
        assertEquals(listOf(listOf(25L)), results)
    }
}
