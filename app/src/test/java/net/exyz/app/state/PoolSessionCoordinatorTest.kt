package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class PoolSessionCoordinatorTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun postJson(id: Long, rating: String = "s", tags: List<String> = listOf("comic")) =
        """{"id":$id,"preview":"","sample":"","original":"https://example.test/$id.png","video":"","ext":"png","width":100,"height":100,"score":1,"favorites":0,"rating":"$rating","artists":[],"tags":[${tags.joinToString(",") { "\"$it\"" }}],"description":"","favorited":false}"""

    private fun poolJson(id: Long, ids: List<Long>) =
        """{"id":$id,"name":"Pool $id","description":"","category":"series","is_active":true,"post_count":${ids.size},"post_ids":[${ids.joinToString(",")}]}"""

    private fun createSession(
        site: Site = Site.E621,
        transport: NativeBridgeTransport,
    ): SiteSession {
        val native = NativeClient(transport = transport)
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val gateway = GalleryGateway(site, native)
        val prefs = PreferencesGateway(site, settings, native)
        return SiteSession(site = site, scope = scope, galleryGateway = gateway, preferencesGateway = prefs)
    }

    @Test
    fun coalescesEquivalentBatchQueriesAndDetachingOneWaiterDoesNotCancelTheOther() = runBlocking {
        val searchCalls = AtomicInteger(0)
        val gate = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (opJson.contains("\"search\"")) {
                    searchCalls.incrementAndGet()
                    started.complete(Unit)
                    return runBlocking { gate.await() }
                }
                return """{"ok":[]}"""
            }

            override fun cancel(requestId: Long) = Unit
        })

        // Two equivalent requests with different ID order must share a single in-flight fetch.
        val waiterA = async(start = CoroutineStart.UNDISPATCHED) { session.poolCoordinator.loadPosts(listOf(2L, 1L)) }
        withTimeout(2_000) { started.await() }
        val waiterB = async(start = CoroutineStart.UNDISPATCHED) { session.poolCoordinator.loadPosts(listOf(1L, 2L, 1L)) }
        assertEquals(1, searchCalls.get())

        waiterA.cancel()
        waiterA.join()
        assertTrue(waiterA.isCancelled)
        gate.complete("""{"ok":[${postJson(1L)},${postJson(2L)}]}""")

        val resultB = withTimeout(2_000) { waiterB.await() }
        assertNull(resultB.error)
        assertEquals(setOf(1L, 2L), resultB.postsById.keys)
        assertEquals(1, searchCalls.get())
    }

    @Test
    fun failedAndCanceledRequestsAreRetryableAndC2ReusesCachedPostsAcrossReorder() = runBlocking {
        val queries = mutableListOf<String>()
        var failFirst = true
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                queries += opJson
                if (failFirst) {
                    failFirst = false
                    throw IOException("network")
                }
                val tagsPart = Regex(""""tags":"id:([^"]+)"""").find(opJson)?.groupValues?.get(1).orEmpty()
                val ids = tagsPart.split(",").filter { it.isNotEmpty() }.map(String::toLong)
                return """{"ok":[${ids.joinToString(",") { postJson(it) }}]}"""
            }

            override fun cancel(requestId: Long) = Unit
        })

        // First call fails -> not cached, retryable immediately.
        val first = session.poolCoordinator.loadPosts(listOf(1L, 2L, 3L))
        assertTrue(first.error != null)
        assertTrue(first.postsById.isEmpty())

        // Retry fetches 1,2,3 and populates postCache.
        val second = session.poolCoordinator.loadPosts(listOf(1L, 2L, 3L))
        assertNull(second.error)
        assertEquals(setOf(1L, 2L, 3L), second.postsById.keys)
        assertEquals(2, queries.size)

        // C2: Reordered list overlapping 2 of 3 only fetches the single missing ID (4).
        val shifted = session.poolCoordinator.loadPosts(listOf(4L, 2L, 3L))
        assertNull(shifted.error)
        assertEquals(setOf(4L, 2L, 3L), shifted.postsById.keys)
        assertEquals(3, queries.size)
        assertTrue(queries.last().contains(""""tags":"id:4""""))
    }

    @Test
    fun supersededOrderCannotPublishLatePostsOrAccessDecisions() = runBlocking {
        for (response in listOf("success", "denied", "not_found")) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val session = createSession(transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    started.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                    return if (response == "success") """{"ok":[${postJson(65)}]}"""
                    else """{"err":{"code":"$response"}}"""
                }
                override fun cancel(requestId: Long) = Unit
            })
            val coordinator = session.poolCoordinator
            val pool = PoolSummary(7, "Pool", "", "series", true, 2, listOf(65, 66))
            val original = coordinator.freezeOrderSnapshot(pool)
            val pending = async {
                if (response == "not_found") {
                    coordinator.confirmSinglePost(65, poolId = 7, expectedOrderVersion = original.orderVersion)
                } else {
                    coordinator.loadPosts(listOf(65), 7, original.orderVersion)
                }
            }
            withTimeout(2_000) { started.await() }
            coordinator.freezeOrderSnapshot(pool.copy(postIds = listOf(66, 65)), forceRefresh = true)
            release.complete(Unit)
            val result = withTimeout(2_000) { runCatching { pending.await() } }
            assertTrue("obsolete $response reached the caller", result.exceptionOrNull() is CancellationException)
            assertNull("obsolete success entered the next order", session.postCache.get(65))
            assertFalse("obsolete refusal hid the current page", 65L in coordinator.deniedIds.value)
            assertFalse("obsolete absence revoked the current page", 65L in session.postCache.revokedIds.value)
        }
    }

    @Test
    fun releasingASiteDropsTheLateBatchEvenWhenItsTransportReturnsSuccessfully() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (siteId == Site.E621.id) {
                    started.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                    returned.complete(Unit)
                }
                return """{"ok":[${postJson(65)}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        }
        val previous = createSession(Site.E621, transport)
        val pending = async { previous.poolCoordinator.loadPosts(listOf(65)) }
        withTimeout(2_000) { started.await() }
        previous.release()
        val active = createSession(Site.BLEP, transport)
        assertEquals(Site.BLEP, active.poolCoordinator.loadPosts(listOf(65)).postsById[65]?.site)
        release.complete(Unit)
        withTimeout(2_000) {
            returned.await()
            assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
        }
        assertNull(previous.postCache.get(65))
        assertEquals(Site.BLEP, active.postCache.get(65)?.site)
    }

    @Test
    fun discardsLateResponseAfterAccountSwitchOrOrderRefresh() = runBlocking {
        val firstGate = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        var callCount = 0
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (opJson.contains("\"search\"")) {
                    callCount++
                    if (callCount == 1) {
                        started.complete(Unit)
                        return runBlocking { firstGate.await() }
                    }
                    return """{"ok":[${postJson(99L)}]}"""
                }
                return """{"ok":${poolJson(7L, listOf(1L, 2L))}}"""
            }

            override fun cancel(requestId: Long) = Unit
        })

        val snapshotV1 = session.poolCoordinator.freezeOrderSnapshot(
            PoolSummary(7L, "P", "", "series", true, 2L, listOf(1L, 2L)),
            forceRefresh = true,
        )

        val staleJob = async(Dispatchers.Default) {
            session.poolCoordinator.loadPosts(
                listOf(1L, 2L),
                poolId = 7L,
                expectedOrderVersion = snapshotV1.orderVersion,
            )
        }
        withTimeout(2_000) { started.await() }

        // Account switch advances epoch and invalidates old session requests.
        session.switchAccount(Credentials("alice", "key", accountId = "10"))
        // Late response arrives after account switch — must NOT populate postCache or return to stale waiter.
        firstGate.complete("""{"ok":[${postJson(1L)},${postJson(2L)}]}""")
        val stale = withTimeout(2_000) { runCatching { staleJob.await() } }
        assertTrue(stale.exceptionOrNull() is CancellationException)
        assertNull(session.postCache.get(1L))
        assertNull(session.postCache.get(2L))

        // Order snapshot refresh gives a new version so old order tokens never mix.
        val snapshotV2 = session.poolCoordinator.freezeOrderSnapshot(
            PoolSummary(7L, "P", "", "series", true, 2L, listOf(2L, 1L)),
            forceRefresh = true,
        )
        assertNotEquals(snapshotV1.orderVersion, snapshotV2.orderVersion)
        assertEquals(listOf(2L, 1L), session.poolCoordinator.currentOrderSnapshot(7L)?.orderedIds)
    }

    @Test
    fun duplicateIdsAndOmissionsAreHandledDeterministicallyAndSiteMismatchIsIgnored() = runBlocking {
        val session = createSession(site = Site.E621, transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                // Return post 1 twice (first rating "s", second rating "e"), omit post 2, include unrequested post 99.
                return """{"ok":[${postJson(1L, rating = "s")},${postJson(1L, rating = "e")},${postJson(99L)}]}"""
            }

            override fun cancel(requestId: Long) = Unit
        })

        val result = session.poolCoordinator.loadPosts(listOf(1L, 2L))
        assertNull(result.error)
        assertEquals(setOf(1L), result.postsById.keys)
        assertEquals("s", result.postsById.getValue(1L).rating)
        assertEquals(setOf(2L), result.omittedIds)
        assertFalse(99L in result.postsById)
        assertNull(session.postCache.get(99L))
        assertTrue(result.error == null)
    }

    @Test
    fun cachedAndOutOfOrderPostsKeepFirstOccurrencesInTheRequestedPoolOrder() = runBlocking {
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                """{"ok":[${postJson(2)},${postJson(3)},${postJson(2, "e")},${postJson(1)}]}"""

            override fun cancel(requestId: Long) = Unit
        })
        session.poolCoordinator.loadPosts(listOf(1L))
        val batch = session.poolCoordinator.loadPosts(listOf(3L, 1L, 3L, 2L, 4L))
        assertEquals(listOf(3L, 1L, 2L), batch.postsById.values.map { it.id })
        assertEquals("s", batch.postsById.getValue(2L).rating)
        assertEquals(setOf(4L), batch.omittedIds)
    }

    @Test
    fun lateBatchCannotLiftANewerRefusalOrReturnRevokedMedia() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if ("id:65,66" !in opJson) return """{"err":{"code":"denied"}}"""
                started.complete(Unit)
                runBlocking { withTimeout(5000) { release.await() } }
                return """{"ok":[${postJson(65)},${postJson(66)}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val coordinator = session.poolCoordinator
        val late = async { coordinator.loadPosts(listOf(65, 66)) }
        withTimeout(2000) { started.await() }
        coordinator.loadPosts(listOf(65))
        release.complete(Unit)
        assertEquals(setOf(66L), late.await().postsById.keys)
        assertNull(session.postCache.get(65))
        assertEquals(setOf(65L), coordinator.deniedIds.value)
    }

    @Test
    fun reusedIdsDoNotJoinWorkFromAnObsoleteOrder() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (calls.incrementAndGet() > 1) return """{"ok":[${postJson(65, "e")}]}"""
                started.complete(Unit)
                runBlocking { withTimeout(5000) { release.await() } }
                return """{"ok":[${postJson(65)}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val coordinator = session.poolCoordinator
        val pool = PoolSummary(7, "P", "", "series", true, 2, listOf(65, 66))
        val old = coordinator.freezeOrderSnapshot(pool)
        val pending = async { coordinator.loadPosts(pool.postIds, 7, old.orderVersion) }
        withTimeout(2000) { started.await() }
        val fresh = coordinator.freezeOrderSnapshot(pool.copy(postIds = pool.postIds.reversed()), forceRefresh = true)
        val current = async(start = CoroutineStart.UNDISPATCHED) { coordinator.loadPosts(fresh.orderedIds, 7, fresh.orderVersion) }
        release.complete(Unit)
        assertEquals("e", current.await().postsById[65]?.rating)
        assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun downloadedMetadataCannotSatisfyAnOnlinePoolLookup() = runBlocking {
        val calls = AtomicInteger()
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                calls.incrementAndGet()
                return """{"ok":[${postJson(65, "e")}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        session.postCache.put(testPost(65).copy(rating = "s"))
        assertEquals("e", session.poolCoordinator.loadPosts(listOf(65)).postsById[65]?.rating)
        assertEquals(1, calls.get())
    }

    @Test
    fun malformedPoolIsADecodeFailureAndCanBeRetried() = runBlocking {
        var response = """{"ok":{"id":[]}}"""
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
            override fun cancel(requestId: Long) = Unit
        })
        val result = runCatching { session.loadPool(7) }
        assertTrue(result.exceptionOrNull() is net.exyz.app.data.BridgeException.Decode)
        response = """{"ok":${poolJson(7, listOf(65))}}"""
        assertEquals(listOf(65L), session.loadPool(7).postIds)
    }

    @Test
    fun oldBatchCannotReplaceNewerRatingOrBlockAFreshSuccess() = runBlocking {
        for (response in listOf("""{"err":{"code":"denied"}}""", """{"ok":[${postJson(65)}]}""")) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val session = createSession(transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    if ("id:65,66" !in opJson) return """{"ok":[${postJson(65, "e")}]}"""
                    started.complete(Unit)
                    runBlocking { withTimeout(5000) { release.await() } }
                    return response
                }
                override fun cancel(requestId: Long) = Unit
            })
            val coordinator = session.poolCoordinator
            val late = async { coordinator.loadPosts(listOf(65, 66)) }
            withTimeout(2000) { started.await() }
            coordinator.loadPosts(listOf(65))
            release.complete(Unit)
            val result = late.await()
            assertFalse("late response supplied stale safe media", result.postsById[65]?.rating == "s")
            assertFalse(65L in coordinator.deniedIds.value)
            assertEquals("e", coordinator.loadPosts(listOf(65)).postsById[65]?.rating)
        }
    }

    @Test
    fun explicitBatchDenialSurvivesAnOutageUntilTheSiteReturnsThePost() = runBlocking {
        var response = """{"err":{"code":"denied"}}"""
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
            override fun cancel(requestId: Long) = Unit
        })
        val coordinator = session.poolCoordinator
        val ids = listOf(65L)
        coordinator.loadPosts(ids)
        response = """{"err":{"code":"network"}}"""
        coordinator.loadPosts(ids)
        assertEquals(setOf(65L), coordinator.deniedIds.value)
        response = """{"ok":[${postJson(65)}]}"""
        coordinator.loadPosts(ids)
        assertTrue(coordinator.deniedIds.value.isEmpty())
    }

    @Test
    fun singlePostConfirmationClassifiesAccessDeniedAndNotFound() = runBlocking {
        var nextError = "not_found"
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                """{"err":{"code":"$nextError"}}"""

            override fun cancel(requestId: Long) = Unit
        })

        val absent = session.poolCoordinator.confirmSinglePost(42L)
        assertEquals(PoolOnlineEvidence.ConfirmedAbsent, absent)

        nextError = "denied"
        val denied = session.poolCoordinator.confirmSinglePost(43L)
        assertTrue(denied is PoolOnlineEvidence.AccessDenied)
    }

    @Test
    fun singlePostConfirmationRevokesOnlyCurrentDeniedAndNotFoundPosts() = runBlocking {
        var nextError = "denied"
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var blockOnGate = false
        val session = createSession(transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (blockOnGate) {
                    entered.complete(Unit)
                    runBlocking { gate.await() }
                }
                return """{"err":{"code":"$nextError"}}"""
            }

            override fun cancel(requestId: Long) = Unit
        })

        nextError = "denied"
        assertTrue(session.poolCoordinator.confirmSinglePost(41L) is PoolOnlineEvidence.AccessDenied)
        assertTrue(41L in session.postCache.revokedIds.value)

        nextError = "not_found"
        assertEquals(PoolOnlineEvidence.ConfirmedAbsent, session.poolCoordinator.confirmSinglePost(42L))
        assertTrue(42L in session.postCache.revokedIds.value)

        for ((id, code) in listOf(43L to "auth", 44L to "page_limit", 45L to "network", 46L to "limited")) {
            nextError = code
            session.poolCoordinator.confirmSinglePost(id)
            assertFalse("error=$code must not revoke post", id in session.postCache.revokedIds.value)
        }

        // Stale denial across an account switch must not revoke the post in the new session.
        nextError = "denied"
        blockOnGate = true
        val staleSession = session.epoch.get()
        val staleCall = async { session.poolCoordinator.confirmSinglePost(47L, requestSession = staleSession) }
        entered.await()
        session.switchAccount(Credentials("bob", "secret", "9"))
        gate.complete(Unit)
        val staleResult = runCatching { staleCall.await() }
        assertTrue(staleResult.exceptionOrNull() is CancellationException)
        assertFalse(47L in session.postCache.revokedIds.value)
    }
}
