package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolCoverResolverTest {
    @Test
    fun batchesCandidateIdsAcrossPoolsInsteadOfOneRequestPerPool() = runBlocking {
        val pools = (1..20).map { index ->
            val first = index * 10
            pool(index.toLong(), (first until first + 4).toList())
        }
        val queries = mutableListOf<String>()
        val resolver = PoolCoverResolver { query ->
            queries += query
            query.removePrefix("id:").split(',').map { id -> post(id.toLong()) }
        }

        val covers = resolver.resolve(pools, PoolReadingPolicy(true, Blacklist("")))

        assertEquals(20, covers.size)
        pools.forEach { pool ->
            assertEquals("https://img.example.org/${pool.postIds.first()}-preview.jpg", covers[pool.id])
        }
        assertEquals(2, queries.size)
        assertTrue(queries.all { query -> query.removePrefix("id:").split(',').size <= 50 })
        assertEquals(50, queries.first().removePrefix("id:").split(',').size)
    }

    @Test
    fun picksFirstCandidatePassingSafeModeAndBlacklist() = runBlocking {
        val pool = pool(1, listOf(1, 2, 3, 4))
        val posts = mapOf(
            1L to post(1, rating = "e"),
            2L to post(2, rating = "s", tags = listOf("blocked")),
            3L to post(3, rating = "s", preview = "https://img.example.org/3-preview.jpg"),
            4L to post(4, rating = "s"),
        )
        val resolver = PoolCoverResolver { query ->
            query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
        }

        val safeCovers = resolver.resolve(listOf(pool), PoolReadingPolicy(true, Blacklist("blocked")))
        assertEquals("https://img.example.org/3-preview.jpg", safeCovers[1L])

        val openResolver = PoolCoverResolver { query ->
            query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
        }
        val openCovers = openResolver.resolve(listOf(pool), PoolReadingPolicy(false, Blacklist("")))
        assertEquals("https://img.example.org/1-preview.jpg", openCovers[1L])
    }

    @Test
    fun fallsBackToDeeperCandidatesAndUsesPreviewSampleOriginalOrder() = runBlocking {
        val pool = pool(1, listOf(1, 2, 3, 4, 5, 6))
        val posts = mapOf(
            1L to post(1, rating = "e"),
            2L to post(2, rating = "e"),
            3L to post(3, rating = "e"),
            4L to post(4, rating = "e"),
            5L to post(5, preview = "", sample = "https://img.example.org/5-sample.jpg"),
            6L to post(6),
        )
        val queries = mutableListOf<String>()
        val resolver = PoolCoverResolver { query ->
            queries += query
            query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
        }

        val covers = resolver.resolve(listOf(pool), PoolReadingPolicy(true, Blacklist("")))

        assertEquals("https://img.example.org/5-sample.jpg", covers[1L])
        assertEquals(2, queries.size)
        assertEquals("id:1,2,3,4", queries.first())
        assertEquals("id:5,6", queries.last())

        val urlPool = pool(2, listOf(7, 8))
        val urlPosts = mapOf(
            7L to post(7, preview = " ", sample = "", original = ""),
            8L to post(8, preview = "", sample = " ", original = "https://img.example.org/8-original.jpg"),
        )
        val urlResolver = PoolCoverResolver { query ->
            query.removePrefix("id:").split(',').mapNotNull { urlPosts[it.toLong()] }
        }
        val urlCovers = urlResolver.resolve(listOf(urlPool), PoolReadingPolicy(true, Blacklist("")))
        assertEquals("https://img.example.org/8-original.jpg", urlCovers[2L])
    }

    @Test
    fun returnsNoCoverWhenAllCandidatesFilteredBlankOrPoolEmpty() = runBlocking {
        val pools = listOf(
            pool(1, listOf(1, 2)),
            pool(2, emptyList()),
            pool(3, listOf(3)),
        )
        val posts = mapOf(
            1L to post(1, rating = "e"),
            2L to post(2, tags = listOf("blocked")),
            3L to post(3, preview = "", sample = "", original = ""),
        )
        val resolver = PoolCoverResolver { query ->
            query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
        }

        val covers = resolver.resolve(pools, PoolReadingPolicy(true, Blacklist("blocked")))

        assertEquals(mapOf(1L to null, 2L to null, 3L to null), covers)
    }

    @Test
    fun cachesCandidatesAcrossFilterChangesAndFetchesDeeperWhenNeeded() = runBlocking {
        val pool = pool(1, listOf(1, 2, 3, 4, 5, 6))
        val posts = mapOf(
            1L to post(1, rating = "e"),
            2L to post(2, rating = "e"),
            3L to post(3, rating = "s", tags = listOf("blocked")),
            4L to post(4, rating = "e"),
            5L to post(5, rating = "s"),
            6L to post(6, rating = "s"),
        )
        val queries = mutableListOf<String>()
        val resolver = PoolCoverResolver { query ->
            queries += query
            query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
        }

        val open = resolver.resolve(listOf(pool), PoolReadingPolicy(false, Blacklist("")))
        assertEquals("https://img.example.org/1-preview.jpg", open[1L])
        assertEquals(listOf("id:1,2,3,4"), queries)

        val safe = resolver.resolve(listOf(pool), PoolReadingPolicy(true, Blacklist("blocked")))
        assertEquals("https://img.example.org/5-preview.jpg", safe[1L])
        assertEquals(listOf("id:1,2,3,4", "id:5,6"), queries)

        val cached = resolver.resolve(listOf(pool), PoolReadingPolicy(true, Blacklist("blocked")))
        assertEquals(safe, cached)
        assertEquals(2, queries.size)
    }

    @Test
    fun distinguishesUnknownCoverFromConfirmedAbsence() = runBlocking {
        var fail = true
        val resolver = PoolCoverResolver {
            if (fail) throw java.io.IOException("offline")
            listOf(post(1, rating = "e"))
        }
        val pools = listOf(pool(1, listOf(1)))
        val policy = PoolReadingPolicy(true, Blacklist(""))
        assertTrue(resolver.resolve(pools, policy).isEmpty())
        fail = false
        assertEquals(mapOf(1L to null), resolver.resolve(pools, policy))
    }

    @Test
    fun rethrowsCancellation() {
        val resolver = PoolCoverResolver { throw CancellationException("stop") }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                resolver.resolve(listOf(pool(1, listOf(1))), PoolReadingPolicy(true, Blacklist("")))
            }
        }
    }

    private fun pool(id: Long, postIds: List<Int>) = PoolSummary(
        id = id,
        name = "pool_$id",
        description = "",
        category = "series",
        isActive = true,
        postCount = postIds.size.toLong(),
        postIds = postIds.map(Int::toLong),
    )

    private fun post(
        id: Long,
        rating: String = "s",
        preview: String = "https://img.example.org/$id-preview.jpg",
        sample: String = "https://img.example.org/$id-sample.jpg",
        original: String = "https://img.example.org/$id-original.jpg",
        tags: List<String> = emptyList(),
    ) = Post(
        id = id,
        preview = preview,
        sample = sample,
        original = original,
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf("Artist"),
        tags = tags,
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
