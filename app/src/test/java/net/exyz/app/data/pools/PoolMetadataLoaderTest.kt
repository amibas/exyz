package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class PoolMetadataLoaderTest {
    @Test
    fun retriesEachFailedBatchOnceAndReturnsPostsInPoolOrder() = runBlocking {
        val pool = ArtworkPool("Trail", (1L..14L).toList())
        val queries = mutableListOf<String>()
        val result = PoolMetadataLoader.load(pool, loadRelated = { query ->
            queries += query
            when {
                query.startsWith("id:1,") && queries.count { it == query } == 1 ->
                    throw IOException("transient")
                query.startsWith("id:1,") -> (12L downTo 1L).map(::post)
                else -> listOf(post(13L), post(14L))
            }
        })

        assertEquals(0, result.failedCount)
        assertEquals((1L..14L).toList(), result.posts.map { it.id })
        assertEquals(3, queries.size)
        assertEquals(2, queries.count { it.startsWith("id:1,") })
        assertEquals(1, queries.count { it.startsWith("id:13,") })
    }

    @Test
    fun reportsFailedPostCountAfterRetryAndStillReturnsOtherBatches() = runBlocking {
        val pool = ArtworkPool("Trail", (1L..14L).toList())
        val queries = mutableListOf<String>()
        val result = PoolMetadataLoader.load(pool, loadRelated = { query ->
            queries += query
            if (query.startsWith("id:1,")) throw IOException("still down")
            listOf(post(13L), post(14L))
        })

        assertEquals(12, result.failedCount)
        assertEquals(listOf(13L, 14L), result.posts.map { it.id })
        assertEquals(2, queries.count { it.startsWith("id:1,") })
        assertEquals(1, queries.count { it.startsWith("id:13,") })
    }

    @Test
    fun permanentErrorsFailTheBatchWithoutRetrying() = runBlocking {
        val errors = listOf("auth", "denied", "not_found", "page_limit", "bad_request", "decode")
            .map(::IOException) + listOf(
                BridgeException.Auth(),
                BridgeException.Denied(),
                BridgeException.NotFound(),
                BridgeException.PageLimit(),
                BridgeException.BadRequest("bad", 400),
                BridgeException.Decode("decode"),
                BridgeException.Unsupported(),
                IllegalArgumentException("invalid query"),
            )
        for (error in errors) {
            var calls = 0
            val result = PoolMetadataLoader.load(ArtworkPool("Trail", listOf(1L)), loadRelated = {
                calls++
                throw error
            })

            assertEquals(error.message, 1, calls)
            assertEquals(1, result.failedCount)
            assertEquals(emptyList<Post>(), result.posts)
        }
    }

    @Test
    fun transientErrorsRetryTheBatchOnce() = runBlocking {
        for (error in listOf(IOException("network"), IOException("limited"), BridgeException.Network(), BridgeException.Limited(429, null), SocketTimeoutException())) {
            var calls = 0
            val result = PoolMetadataLoader.load(ArtworkPool("Trail", listOf(1L)), loadRelated = {
                if (++calls == 1) throw error
                listOf(post(1L))
            })

            assertEquals(2, calls)
            assertEquals(0, result.failedCount)
            assertEquals(listOf(1L), result.posts.map { it.id })
        }
    }

    @Test
    fun cancellationFromBatchFetchIsNotRetried() {
        val pool = ArtworkPool("Trail", listOf(1L, 2L))
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                PoolMetadataLoader.load(pool, loadRelated = {
                    calls++
                    throw CancellationException("stop")
                })
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun filteringPostsDoesNotCountThemAsFetchFailures() = runBlocking {
        val pool = ArtworkPool("Trail", listOf(1L, 2L, 3L))
        val result = PoolMetadataLoader.load(
            pool,
            loadRelated = { listOf(post(1L), post(2L), post(3L)) },
            accept = { it.id != 2L },
        )

        assertEquals(listOf(1L, 3L), result.posts.map { it.id })
        assertEquals(0, result.failedCount)
    }

    private fun post(id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://static.example.org/$id.jpg",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = listOf("Artist"),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
