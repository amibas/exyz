package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesCacheTest {
    private fun post(
        hasNotes: Boolean = true,
        video: String = "",
        site: Site = Site.E621,
        videoSources: List<net.exyz.app.model.VideoSource> = emptyList(),
        width: Int = 100,
        height: Int = 100,
    ) = Post(
        id = 7,
        preview = "preview",
        sample = "sample",
        original = "original",
        video = video,
        videoSources = videoSources,
        ext = "jpg",
        width = width,
        height = height,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = site,
        hasNotes = hasNotes,
    )

    @Test
    fun skipsVideoAndPostsWithoutHasNotes() = runBlocking {
        val cache = NotesCache()
        var calls = 0
        val loader = suspend { calls++; listOf(Note(1, 7, 0, 0, 10, 10, true, "body")) }
        assertTrue(cache.get(post(hasNotes = false), loader).isEmpty())
        assertTrue(cache.get(post(video = "movie.webm"), loader).isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun cachesSuccessfulLoadsAndAllowsRetryAfterFailure() = runBlocking {
        val cache = NotesCache()
        var calls = 0
        try {
            cache.get(post()) {
                calls++
                error("offline")
            }
        } catch (_: IllegalStateException) {
        }
        val second = cache.get(post()) {
            calls++
            listOf(
                Note(3, 7, 50, 30, 10, 10, true, "third"),
                Note(1, 7, 0, 0, 10, 10, true, "first"),
                Note(2, 7, 0, 0, 0, 10, true, "invalid"),
            )
        }
        assertEquals(listOf(1L, 3L), second.map { it.id })
        assertEquals(second, cache.get(post()) { error("cache miss") })
        assertEquals(2, calls)
    }

    @Test
    fun cacheIsolatedBySiteAndBlankVideoSourcesBlockNotes() = runBlocking {
        val cache = NotesCache()
        var calls = 0
        val loader = suspend { calls++; listOf(Note(1, 7, 0, 0, 10, 10, true, "body")) }
        assertEquals(1, cache.get(post(site = Site.E621), loader).size)
        assertEquals(1, cache.get(post(site = Site.BLEP), loader).size)
        assertTrue(cache.get(post(videoSources = listOf(net.exyz.app.model.VideoSource("", "source", 1, 1, "", 0))), loader).isEmpty())
        assertEquals(2, calls)
    }

    @Test
    fun invalidDimensionsAreNotCached() = runBlocking {
        val cache = NotesCache()
        var calls = 0
        assertTrue(cache.get(post(width = 0, height = 0)) { calls++; listOf(Note(1, 7, 0, 0, 1, 1, true, "")) }.isEmpty())
        assertTrue(cache.get(post(width = 100, height = 100)) { calls++; emptyList() }.isEmpty())
        assertEquals(1, calls)
    }
}
