package net.exyz.app.ui.post

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.data.ArtworkPool
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionRequestsTest {
    @Test
    fun primedPoolServesCachedMetadataWithoutFetching() {
        val requests = ConnectionRequests<Long, ArtworkPool>(CoroutineScope(Dispatchers.Unconfined))
        val known = ArtworkPool("chapter_one", listOf(3, 1, 2))
        requests.prime(5L, known)

        var fetches = 0
        requests.load(5L, fetch = {
            fetches++
            ArtworkPool("fetched", listOf(9))
        })

        assertEquals(0, fetches)
        assertEquals(Result.success(known), requests[5L])
    }
}
