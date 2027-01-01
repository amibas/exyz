package net.exyz.app.data

import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SessionCachesTest {
    private fun post(id: Long, site: Site = Site.E621) = Post(
        site = site,
        id = id,
        preview = "https://example.com/$id-p.jpg",
        sample = "https://example.com/$id-s.jpg",
        original = "https://example.com/$id.jpg",
        video = "",
        ext = "jpg",
        width = 800,
        height = 600,
        rating = "s",
        score = 1,
        favorites = 0,
        artists = emptyList(),
        tags = listOf("tag_$id"),
        description = "",
        favorited = false,
    )

    private fun pool(id: Long) = PoolSummary(
        id = id,
        name = "Pool $id",
        description = "Description $id",
        category = "series",
        isActive = true,
        postCount = 2,
        postIds = listOf(id * 10, id * 10 + 1),
    )

    @Test
    fun postCacheStoresRetrievesEvictsLruAndClears() {
        val cache = SessionPostCache(maxEntries = 2)
        val p1 = post(1)
        val p2 = post(2)
        val p3 = post(3)

        assertNull(cache.get(1))
        cache.put(p1)
        cache.put(p2)
        // Touch p1 so p2 becomes least-recently-used.
        assertSame(p1, cache.get(1))

        cache.put(p3)
        assertSame(p1, cache.get(1))
        assertNull(cache.get(2))
        assertSame(p3, cache.get(3))

        cache.putAll(listOf(p2, post(4)))
        assertEquals(4L, cache.get(4)?.id)
        assertEquals(2L, cache.get(2)?.id)
        assertNull(cache.get(1))
        assertNull(cache.get(3))

        cache.clear()
        assertNull(cache.get(2))
        assertNull(cache.get(4))
    }

    @Test
    fun poolCacheStoresRetrievesEvictsLruAndClears() {
        val cache = SessionPoolCache(maxEntries = 2)
        val a = pool(10)
        val b = pool(20)
        val c = pool(30)

        assertNull(cache.get(10))
        cache.put(a)
        cache.put(b)
        assertSame(a, cache.get(10))

        cache.put(c)
        assertSame(a, cache.get(10))
        assertNull(cache.get(20))
        assertSame(c, cache.get(30))

        cache.clear()
        assertNull(cache.get(10))
        assertNull(cache.get(30))
    }
}
