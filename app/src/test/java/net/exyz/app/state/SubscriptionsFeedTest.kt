package net.exyz.app.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SubscriptionsFeedTest {
    @Test
    fun restoredArtistWaitsForSubscriptionMembership() {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { tags, _, _ -> queries += tags; emptyList() },
            initialSelectedArtist = "alpha",
        )
        feed.refresh()
        assertEquals("alpha", feed.state.value.selectedArtist)
        feed.onSubscriptionsChanged(listOf("alpha", "beta"))
        assertEquals("alpha", feed.state.value.selectedArtist)
        assertEquals(listOf("alpha"), queries)
    }
    @Test
    fun singleSubscribedArtistBuildsBareQueryWithSafeAndNewestModifiers() {
        for (site in listOf(Site.BLEP, Site.FLOOFGENS)) checkSingleArtistQuery(site)
    }

    private fun checkSingleArtistQuery(site: Site) {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = site,
            searchPosts = { tags, _, _ ->
                queries += tags
                emptyList()
            },
            safeOnly = { true },
        )

        feed.onSubscriptionsChanged(listOf("Artist_One"))

        assertEquals(listOf("artist_one rating:s order:id_desc"), queries)
        assertTrue(feed.state.value.endReached)
        assertTrue(feed.state.value.hasLoaded)
        assertFalse(feed.state.value.loading)
    }

    @Test
    fun twoSubscribedArtistsUseOrSyntaxWithoutExtraModifiersOnE621() {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { tags, _, _ ->
                queries += tags
                emptyList()
            },
            safeOnly = { false },
        )

        feed.onSubscriptionsChanged(listOf("beta_artist", "Alpha Artist"))

        assertEquals(listOf("~alpha_artist ~beta_artist"), queries)
    }

    @Test
    fun splitsSubscribedArtistsIntoBudgetSafeOrBatches() {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.BLEP,
            searchPosts = { tags, _, _ ->
                queries += tags
                emptyList()
            },
            safeOnly = { true },
        )
        val artists = (1..31).map { "artist_%02d".format(it) }

        feed.onSubscriptionsChanged(artists)

        assertEquals(2, queries.size)
        val firstTokens = queries[0].split(" ")
        val secondTokens = queries[1].split(" ")
        assertEquals(30, firstTokens.count { it.startsWith("~") })
        assertTrue(firstTokens.containsAll(listOf("rating:s", "order:id_desc")))
        assertTrue(secondTokens.containsAll(listOf("artist_31", "rating:s", "order:id_desc")))
        assertTrue(firstTokens.size <= 40)
        assertTrue(secondTokens.size <= 40)
        assertEquals("~artist_01", firstTokens.first())
        assertFalse(firstTokens.contains("artist_02"))
    }

    @Test
    fun mergesBatchesInDescendingIdOrderAndDeduplicatesCollaborations() {
        val requests = mutableListOf<Pair<String, Int>>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 3 },
            searchPosts = { tags, page, _ ->
                requests += tags to page
                if (tags.startsWith("~")) {
                    when (page) {
                        1 -> listOf(post(70), post(100), post(90))
                        else -> emptyList()
                    }
                } else {
                    when (page) {
                        1 -> listOf(post(90), post(40), post(95))
                        else -> emptyList()
                    }
                }
            },
        )

        feed.onSubscriptionsChanged(manyArtists(31))
        assertEquals(listOf(100L, 95L, 90L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.endReached)

        feed.loadMore()
        assertEquals(listOf(100L, 95L, 90L, 70L, 40L), feed.state.value.posts.map { it.id })
        assertTrue(feed.state.value.endReached)
        assertEquals(listOf(1, 1, 2, 2), requests.map { it.second })
    }

    @Test
    fun skipsCollaborativeDuplicateReturnedOnLaterBatchPage() {
        val requests = mutableListOf<Pair<String, Int>>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            searchPosts = { tags, page, _ ->
                requests += tags to page
                if (tags.startsWith("~")) {
                    when (page) {
                        1 -> listOf(post(100), post(70))
                        else -> emptyList()
                    }
                } else {
                    when (page) {
                        1 -> listOf(post(90), post(80))
                        2 -> listOf(post(70), post(60))
                        else -> emptyList()
                    }
                }
            },
        )

        feed.onSubscriptionsChanged(manyArtists(31))
        assertEquals(listOf(100L, 90L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertEquals(listOf(100L, 90L, 80L, 70L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertEquals(listOf(100L, 90L, 80L, 70L, 60L), feed.state.value.posts.map { it.id })
        assertEquals(1, feed.state.value.posts.count { it.id == 70L })
        assertTrue(feed.state.value.endReached)
        assertTrue(requests.any { (tags, page) -> !tags.startsWith("~") && page == 2 })
    }

    @Test
    fun multiPageCursorAdvancementDoesNotDropOrDuplicateAcrossBatchBoundaries() {
        val requests = mutableListOf<Pair<Boolean, Int>>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            searchPosts = { tags, page, _ ->
                val firstBatch = tags.startsWith("~")
                requests += firstBatch to page
                if (firstBatch) {
                    when (page) {
                        1 -> listOf(post(100), post(90))
                        2 -> listOf(post(89), post(85))
                        else -> emptyList()
                    }
                } else {
                    when (page) {
                        1 -> listOf(post(99), post(80))
                        2 -> listOf(post(79))
                        else -> emptyList()
                    }
                }
            },
        )

        feed.onSubscriptionsChanged(manyArtists(31))
        assertEquals(listOf(100L, 99L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.endReached)

        feed.loadMore()
        assertEquals(listOf(100L, 99L, 90L, 89L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.endReached)

        feed.loadMore()
        assertEquals(listOf(100L, 99L, 90L, 89L, 85L, 80L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.endReached)

        feed.loadMore()
        assertEquals(listOf(100L, 99L, 90L, 89L, 85L, 80L, 79L), feed.state.value.posts.map { it.id })
        assertTrue(feed.state.value.endReached)

        feed.loadMore()
        assertEquals(listOf(100L, 99L, 90L, 89L, 85L, 80L, 79L), feed.state.value.posts.map { it.id })
        assertEquals(
            listOf(true to 1, false to 1, true to 2, true to 3, false to 2),
            requests,
        )
    }

    @Test
    fun selectArtistSwitchesToSingleArtistModeAndUnsubscribeResetsToAll() {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { tags, _, _ ->
                queries += tags
                when (tags) {
                    "artist_one" -> listOf(post(10))
                    "artist_two" -> listOf(post(5))
                    else -> listOf(post(20))
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one", "artist_two"))
        assertEquals("~artist_one ~artist_two", queries.last())
        assertNull(feed.state.value.selectedArtist)
        assertEquals(listOf(20L), feed.state.value.posts.map { it.id })

        feed.selectArtist("artist_one")
        assertEquals("artist_one", queries.last())
        assertEquals("artist_one", feed.state.value.selectedArtist)
        assertEquals(listOf(10L), feed.state.value.posts.map { it.id })

        feed.selectArtist(null)
        assertEquals("~artist_one ~artist_two", queries.last())
        assertNull(feed.state.value.selectedArtist)
        assertEquals(listOf(20L), feed.state.value.posts.map { it.id })

        feed.selectArtist("artist_two")
        assertEquals("artist_two", queries.last())
        assertEquals(listOf(5L), feed.state.value.posts.map { it.id })

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertEquals("artist_one", queries.last())
        assertNull(feed.state.value.selectedArtist)
        assertEquals(listOf(10L), feed.state.value.posts.map { it.id })
    }

    @Test
    fun filtersUnsafePostsWithoutApplyingClientBlacklistAndStillFillsPageQuota() {
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            safeOnly = { true },
            searchPosts = { tags, page, _ ->
                queries += tags
                when (page) {
                    1 -> listOf(post(5, rating = "e"), post(4, rating = " S ", tags = listOf("blocked_tag")))
                    2 -> listOf(post(3), post(1))
                    else -> emptyList()
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))

        assertEquals("artist_one rating:s", queries.first())
        assertEquals(listOf(4L, 3L), feed.state.value.posts.map { it.id })
        assertEquals(1, feed.state.value.page)
        assertFalse(feed.state.value.endReached)
    }

    @Test
    fun staleFetchAfterFilterSwitchIsDiscarded() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { _, _, _ ->
                calls += 1
                if (calls == 1) {
                    started.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    listOf(post(1))
                } else {
                    listOf(post(2))
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_a", "artist_b"))
        started.await()
        assertTrue(feed.state.value.loading)

        feed.selectArtist("artist_a")
        assertEquals("artist_a", feed.state.value.selectedArtist)
        assertEquals(listOf(2L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.loading)

        gate.complete(Unit)
        assertEquals(2, calls)
        assertEquals("artist_a", feed.state.value.selectedArtist)
        assertEquals(listOf(2L), feed.state.value.posts.map { it.id })
    }

    @Test
    fun unsubscribingAllArtistsCancelsInFlightAndClearsFeed() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { _, _, _ ->
                started.complete(Unit)
                withContext(NonCancellable) { gate.await() }
                listOf(post(1))
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        started.await()
        assertTrue(feed.state.value.loading)

        feed.onSubscriptionsChanged(emptyList())
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertTrue(feed.state.value.posts.isEmpty())
        assertNull(feed.state.value.selectedArtist)
        assertTrue(feed.state.value.hasLoaded)

        gate.complete(Unit)
        assertTrue(feed.state.value.posts.isEmpty())
        assertFalse(feed.state.value.loading)
    }

    @Test
    fun pullToRefreshKeepsExistingPostsUntilReplacementCompletes() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var call = 0
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            searchPosts = { _, _, _ ->
                call += 1
                if (call == 1) {
                    listOf(post(2), post(1))
                } else {
                    withContext(NonCancellable) { gate.await() }
                    listOf(post(4), post(3))
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertEquals(listOf(2L, 1L), feed.state.value.posts.map { it.id })

        feed.refresh(keepContent = true)
        assertTrue(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertNull(feed.state.value.error)
        assertEquals(listOf(2L, 1L), feed.state.value.posts.map { it.id })

        gate.complete(Unit)
        assertFalse(feed.state.value.loading)
        assertEquals(listOf(4L, 3L), feed.state.value.posts.map { it.id })
        assertEquals(1, feed.state.value.page)
    }

    @Test
    fun retryAfterFailedLoadMoreRetriesNextPage() {
        var failPageTwo = true
        val pages = mutableListOf<Int>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            searchPosts = { _, page, _ ->
                pages += page
                when {
                    page == 1 -> listOf(post(10), post(9))
                    failPageTwo -> {
                        failPageTwo = false
                        throw IOException("network")
                    }
                    else -> listOf(post(8))
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertEquals(listOf(10L, 9L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertEquals(R.string.network_error, feed.state.value.error)
        assertFalse(feed.state.value.loadingMore)
        assertEquals(1, feed.state.value.page)
        assertEquals(listOf(1, 2), pages)

        feed.loadMore()
        assertEquals(listOf(1, 2), pages)

        feed.retry()
        assertEquals(listOf(10L, 9L, 8L), feed.state.value.posts.map { it.id })
        assertEquals(2, feed.state.value.page)
        assertNull(feed.state.value.error)
        assertTrue(feed.state.value.endReached)
        assertEquals(listOf(1, 2, 2), pages)
    }

    @Test
    fun partialLoadMoreFailureKeepsCollectedPostsAndRetryContinues() {
        var failSecondBatchPageTwo = true
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            searchPosts = { tags, page, _ ->
                if (tags.startsWith("~")) {
                    if (page == 1) listOf(post(100)) else emptyList()
                } else {
                    when (page) {
                        1 -> listOf(post(99), post(98))
                        2 -> {
                            if (failSecondBatchPageTwo) {
                                failSecondBatchPageTwo = false
                                throw IOException("limited")
                            }
                            listOf(post(97))
                        }
                        else -> emptyList()
                    }
                }
            },
        )

        feed.onSubscriptionsChanged(manyArtists(31))
        assertEquals(listOf(100L, 99L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertEquals(R.string.limited, feed.state.value.error)
        assertFalse(feed.state.value.loadingMore)
        assertEquals(listOf(100L, 99L, 98L), feed.state.value.posts.map { it.id })

        feed.retry()
        assertEquals(listOf(100L, 99L, 98L, 97L), feed.state.value.posts.map { it.id })
        assertNull(feed.state.value.error)
        assertEquals(2, feed.state.value.page)
    }

    @Test
    fun initialFailureShowsLocalizedErrorAndRetryRefreshes() {
        var fail = true
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { _, _, _ ->
                if (fail) {
                    fail = false
                    throw IOException("limited")
                }
                listOf(post(1))
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertEquals(R.string.limited, feed.state.value.error)
        assertFalse(feed.state.value.loading)
        assertTrue(feed.state.value.hasLoaded)
        assertTrue(feed.state.value.posts.isEmpty())

        feed.retry()
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
        assertNull(feed.state.value.error)
    }

    @Test
    fun refreshWhileNotReadyClearsLoadingFlags() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var ready = true
        var calls = 0
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            ready = { ready },
            searchPosts = { _, _, _ ->
                calls += 1
                withContext(NonCancellable) { gate.await() }
                listOf(post(1))
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertTrue(feed.state.value.loading)

        ready = false
        feed.refresh(keepContent = true)
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertEquals(1, calls)

        gate.complete(Unit)
        assertTrue(feed.state.value.posts.isEmpty())
        assertFalse(feed.state.value.loading)
    }

    @Test
    fun cancellationMidFillPageDoesNotSkipCollectedPostsOnRetry() {
        var cancelledOnce = false
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 2 },
            safeOnly = { true },
            searchPosts = { tags, page, _ ->
                if (tags.startsWith("~")) {
                    when (page) {
                        1 -> listOf(post(100), post(60))
                        2 -> listOf(post(45))
                        else -> emptyList()
                    }
                } else {
                    when (page) {
                        1 -> listOf(post(90), post(50, rating = "e"))
                        2 -> {
                            if (!cancelledOnce) {
                                cancelledOnce = true
                                throw kotlinx.coroutines.CancellationException("session changed")
                            }
                            listOf(post(40))
                        }
                        else -> emptyList()
                    }
                }
            },
        )

        feed.onSubscriptionsChanged(manyArtists(31))
        assertEquals(listOf(100L, 90L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertEquals(listOf(100L, 90L), feed.state.value.posts.map { it.id })

        feed.loadMore()
        assertEquals(listOf(100L, 90L, 60L, 45L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
    }

    @Test
    fun doesNotLoadUntilActivated() {
        var calls = 0
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { _, _, _ ->
                calls += 1
                listOf(post(1))
            },
            autoLoad = false,
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertEquals(0, calls)
        assertTrue(feed.state.value.posts.isEmpty())
        assertFalse(feed.state.value.loading)

        feed.refresh()
        assertEquals(0, calls)

        feed.activate()
        assertEquals(1, calls)
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })

        feed.activate()
        assertEquals(1, calls)

        feed.onSubscriptionsChanged(listOf("artist_one", "artist_two"))
        assertEquals(2, calls)
    }

    @Test
    fun sessionCancellationClearsLoadingFlags() {
        var failInitial = true
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            pageSize = { 1 },
            searchPosts = { _, page, _ ->
                if (page == 1 && failInitial) {
                    failInitial = false
                    throw kotlinx.coroutines.CancellationException("session changed")
                }
                if (page == 1) listOf(post(1))
                else throw kotlinx.coroutines.CancellationException("session changed")
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertNull(feed.state.value.error)

        feed.refresh()
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
        feed.loadMore()
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.loadingMore)
        assertNull(feed.state.value.error)
    }

    @Test
    fun accountResetClearsResultsAndReloadsTheSelectedArtist() {
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(Dispatchers.Unconfined),
            site = Site.E621,
            searchPosts = { tags, _, _ -> if (tags == "artist_one") listOf(post(1)) else listOf(post(1), post(2)) },
        )

        feed.onSubscriptionsChanged(listOf("artist_one", "artist_two"))
        feed.updateFavorite(1, true)
        assertTrue(feed.state.value.posts.first { it.id == 1L }.favorited)
        assertFalse(feed.state.value.posts.first { it.id == 2L }.favorited)

        feed.updateFavorite(999, true)
        assertEquals(listOf(2L, 1L), feed.state.value.posts.map { it.id })

        feed.selectArtist("artist_one")
        feed.reset()
        assertTrue(feed.state.value.posts.isEmpty())
        assertEquals("artist_one", feed.state.value.selectedArtist)
        assertFalse(feed.state.value.loading)
        assertFalse(feed.state.value.hasLoaded)

        feed.refresh()
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
    }

    @Test
    fun refreshAfterSafeModeChangeDiscardsStaleFetchAndUsesNewQuery() = runBlocking {
        val queries = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var safe = false
        var calls = 0
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.BLEP,
            safeOnly = { safe },
            searchPosts = { tags, _, _ ->
                queries += tags
                calls += 1
                if (calls == 1) {
                    started.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    listOf(post(1))
                } else {
                    listOf(post(2))
                }
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        started.await()
        assertEquals(listOf("artist_one order:id_desc"), queries)

        safe = true
        feed.refresh()
        assertEquals(listOf("artist_one order:id_desc", "artist_one rating:s order:id_desc"), queries)
        assertEquals(listOf(2L), feed.state.value.posts.map { it.id })

        gate.complete(Unit)
        assertEquals(listOf(2L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.loading)
    }

    @Test
    fun inactiveChangesCoalesceIntoOneRefreshOnReturnAndKeepEligiblePostsOnFailure() {
        var safe = false
        var failNext = false
        val queries = mutableListOf<String>()
        val feed = SubscriptionsFeed(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            site = Site.E621,
            safeOnly = { safe },
            autoLoad = false,
            initialActive = false,
            searchPosts = { tags, _, _ ->
                queries += tags
                if (failNext) throw java.io.IOException("network")
                listOf(post(2, rating = "e"), post(1, rating = "s"))
            },
        )

        feed.onSubscriptionsChanged(listOf("artist_one"))
        assertTrue(queries.isEmpty())

        feed.activate()
        assertTrue(queries.isEmpty())

        feed.setActive(true)
        assertEquals(1, queries.size)
        assertEquals(listOf(2L, 1L), feed.state.value.posts.map { it.id })

        feed.setActive(false)
        safe = true
        feed.markDirty(keepContent = true)
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
        safe = false
        feed.markDirty(keepContent = true)
        feed.onSubscriptionsChanged(listOf("artist_one", "artist_two"))
        assertEquals(1, queries.size)

        failNext = true
        feed.setActive(true)
        assertEquals(2, queries.size)
        assertTrue(queries.last().contains("artist_two"))
        assertTrue(feed.state.value.posts.isEmpty())

        failNext = false
        feed.retry()
        assertEquals(3, queries.size)
        assertEquals(listOf(2L, 1L), feed.state.value.posts.map { it.id })

        safe = true
        failNext = true
        feed.refresh(keepContent = true)
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
        assertTrue(feed.state.value.refreshFailed)
        failNext = false
        feed.retry()
        assertEquals(listOf(1L), feed.state.value.posts.map { it.id })
        assertFalse(feed.state.value.refreshFailed)
    }

    private fun manyArtists(count: Int): List<String> = (1..count).map { "artist_%02d".format(it) }

    private fun post(
        id: Long,
        rating: String = "s",
        tags: List<String> = emptyList(),
        favorited: Boolean = false,
    ) = Post(
        id = id,
        preview = "https://img.example.org/$id-preview.jpg",
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf("artist"),
        tags = tags,
        description = "",
        favorited = favorited,
        site = Site.E621,
    )
}
