package net.exyz.app.state

import net.exyz.app.model.PoolReadingPolicy
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.BookmarkCodec
import net.exyz.app.data.BookmarkEntity
import net.exyz.app.data.BookmarkFolderEntity
import net.exyz.app.data.BookmarkRepository
import net.exyz.app.data.BookmarkStore
import net.exyz.app.data.BrowsingHistoryRepository
import net.exyz.app.data.BrowsingHistoryStore
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PoolBookmarkEntity
import net.exyz.app.data.PoolBookmarkRepository
import net.exyz.app.data.PoolBookmarkStore
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.ReadingProgressEntity
import net.exyz.app.data.ReadingProgressRepository
import net.exyz.app.data.ReadingProgressStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.PoolPageRequest
import net.exyz.app.model.PoolPageRef
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

private class FakeBookmarkStore : BookmarkStore {
    val bookmarks = mutableListOf<BookmarkEntity>()
    val folders = mutableListOf<BookmarkFolderEntity>()

    override suspend fun loadBookmarks(site: String) = bookmarks.filter { it.site == site }
    override suspend fun replaceBookmarks(site: String, items: List<BookmarkEntity>) {
        bookmarks.removeAll { it.site == site }
        bookmarks.addAll(items)
    }
    override suspend fun prepend(item: BookmarkEntity) {
        bookmarks.removeAll { it.site == item.site && it.postId == item.postId }
        bookmarks.add(0, item)
    }
    override suspend fun deleteBookmark(site: String, postId: Long) {
        bookmarks.removeAll { it.site == site && it.postId == postId }
    }
    override suspend fun updatePayload(site: String, postId: Long, payload: String) {
        val idx = bookmarks.indexOfFirst { it.site == site && it.postId == postId }
        if (idx >= 0) bookmarks[idx] = bookmarks[idx].copy(payload = payload)
    }
    override suspend fun loadFolders(site: String) = folders.filter { it.site == site }
    override suspend fun insertFolder(item: BookmarkFolderEntity) {
        folders.add(item)
    }
    override suspend fun renameFolder(site: String, folderId: String, name: String): Boolean {
        val idx = folders.indexOfFirst { it.site == site && it.folderId == folderId }
        if (idx < 0) return false
        folders[idx] = folders[idx].copy(name = name)
        return true
    }
    override suspend fun deleteFolder(site: String, folderId: String): Boolean =
        folders.removeAll { it.site == site && it.folderId == folderId }
    override suspend fun moveBookmarks(site: String, postIds: Set<Long>, folderId: String?): Int {
        var count = 0
        for (i in bookmarks.indices) {
            val item = bookmarks[i]
            if (item.site == site && item.postId in postIds) {
                bookmarks[i] = item.copy(folderId = folderId)
                count++
            }
        }
        return count
    }
    override suspend fun replaceLibrary(
        site: String,
        folders: List<BookmarkFolderEntity>,
        bookmarks: List<BookmarkEntity>,
    ) {
        this.folders.removeAll { it.site == site }
        this.folders.addAll(folders)
        this.bookmarks.removeAll { it.site == site }
        this.bookmarks.addAll(bookmarks)
    }
}

private class FakeHistoryStore : BrowsingHistoryStore {
    val entries = mutableListOf<BrowsingHistoryEntry>()

    override suspend fun loadAll(site: String, forRestore: Boolean) = entries.filter { it.site == Site.E621 }
    override suspend fun record(site: String, entry: BrowsingHistoryEntry, limit: Int) {
        entries.removeAll { it.postId == entry.postId }
        entries.add(0, entry)
        if (entries.size > limit) entries.subList(limit, entries.size).clear()
    }
    override suspend fun delete(site: String, postId: Long) {
        entries.removeAll { it.postId == postId }
    }
    override suspend fun clear(site: String) {
        entries.clear()
    }
    override suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntry>) {
        entries.clear()
        entries.addAll(items)
    }
}

private class FakePoolBookmarkStore : PoolBookmarkStore {
    val items = mutableListOf<PoolBookmarkEntity>()

    override suspend fun loadAll(site: String) = items.filter { it.site == site }
    override suspend fun insert(item: PoolBookmarkEntity) {
        items.removeAll { it.site == item.site && it.poolId == item.poolId }
        items.add(0, item)
    }
    override suspend fun delete(site: String, poolId: Long) {
        items.removeAll { it.site == site && it.poolId == poolId }
    }
    override suspend fun replaceAll(site: String, items: List<PoolBookmarkEntity>) {
        this.items.removeAll { it.site == site }
        this.items.addAll(items)
    }
}

private class FakeReadingProgressStore : ReadingProgressStore {
    val items = mutableListOf<ReadingProgressEntity>()

    override suspend fun loadAll(site: String) = items.filter { it.site == site }
    override suspend fun insert(item: ReadingProgressEntity) {
        items.removeAll { it.site == item.site && it.poolId == item.poolId }
        items.add(item)
    }
    override suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) {
        this.items.removeAll { it.site == site }
        this.items.addAll(items)
    }
}

private fun fakeTransport(handler: (String) -> String): NativeBridgeTransport =
    object : NativeBridgeTransport {
        override fun request(
            requestId: Long,
            siteId: String,
            opJson: String,
            username: String,
            apiKey: String,
        ): String = handler(opJson)

        override fun cancel(requestId: Long) {}
    }

private fun samplePost(id: Long, favorited: Boolean = false) = Post(
    id = id,
    site = Site.E621,
    preview = "https://example.com/p$id.jpg",
    sample = "https://example.com/s$id.jpg",
    original = "https://example.com/o$id.jpg",
    video = "",
    ext = "jpg",
    width = 800,
    height = 600,
    rating = "s",
    score = 1,
    favorites = 0,
    artists = listOf("artist_a"),
    tags = listOf("tag_$id"),
    description = "",
    favorited = favorited,
)

private fun samplePostJson(id: Long, favorited: Boolean = false): String =
    """{"id":$id,"preview":"https://example.com/p$id.jpg","sample":"https://example.com/s$id.jpg","original":"https://example.com/o$id.jpg","video":"","ext":"jpg","width":800,"height":600,"rating":"s","score":1,"favorites":0,"artists":["artist_a"],"tags":["tag_$id"],"description":"","favorited":$favorited}"""

private fun samplePoolJson(id: Long, postIds: List<Long> = listOf(101L, 102L)): String =
    """{"id":$id,"name":"Pool $id","description":"Desc $id","category":"series","is_active":true,"post_count":${postIds.size},"post_ids":[${postIds.joinToString(",")}]}"""

class Ticket97ViewModelsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun newSession(
        transport: NativeBridgeTransport,
        site: Site = Site.E621,
    ): Pair<SiteSession, SettingsRepository> {
        val native = NativeClient(transport = transport)
        val settings = SettingsRepository(InMemoryPreferencesDataStore(emptyPreferences()), scope)
        val session = SiteSession(
            site = site,
            scope = scope,
            galleryGateway = GalleryGateway(site, native),
            preferencesGateway = PreferencesGateway(site, settings, native),
        )
        session.preferences.restoreGuest(SitePreferences(id = 1, name = "guest", safe = false, blocked = ""))
        return session to settings
    }

    @Test
    fun uploadsRespectSafePreferencesAndKeepContentWhenOffline() = runBlocking {
        for (site in Site.entries) {
            val offline = java.util.concurrent.atomic.AtomicBoolean(false)
            val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
            val safeRequest = CompletableDeferred<Unit>()
            val (session, settings) = newSession(fakeTransport { op ->
                requests.add(op)
                if ("rating:s" in op) safeRequest.complete(Unit)
                if (offline.get()) throw IOException("offline")
                val unsafe = samplePostJson(1).replace("\"rating\":\"s\"", "\"rating\":\"e\"")
                """{"ok":[$unsafe,${samplePostJson(2)}]}"""
            }, site)
            val vm = ProfileUploadsViewModel(session, 17, settings, scope)
            assertEquals(listOf(1L, 2L), withTimeout(5000) { vm.state.first { it.page == 1 } }.posts.map { it.id })
            session.safeOnly.value = true
            withTimeout(5000) { safeRequest.await() }
            val safe = withTimeout(5000) { vm.state.first { it.page == 1 && it.posts.size == 1 && !it.loading } }
            assertEquals(listOf(2L), safe.posts.map { it.id })
            assertEquals(2, requests.size)
            assertTrue(requests.last().contains("rating:s"))
            offline.set(true)
            vm.refresh()
            val failed = withTimeout(5000) { vm.state.first { it.error != null } }
            assertEquals(listOf(2L), failed.posts.map { it.id })
        }
    }

    @Test
    fun uploadsKeepPagingAfterFilteredPageAndClearOnAccountSwitch(): Unit = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val (session, settings) = newSession(fakeTransport { op ->
            requests.add(op)
            if (op.contains("\"page\":1")) {
                """{"ok":[${(1..40).joinToString(",") { samplePostJson(it.toLong()) }}]}"""
            } else """{"ok":[${samplePostJson(99)}]}"""
        })
        session.preferences.restoreGuest(SitePreferences(blocked = (1..40).joinToString("\n") { "tag_$it" }))
        val vm = ProfileUploadsViewModel(session, 17, settings, scope)
        val first = withTimeout(5000) { vm.state.first { it.page == 1 } }
        assertTrue(first.posts.isEmpty())
        assertTrue(first.filtered)
        assertFalse(first.endReached)
        assertTrue(requests.first().contains("user_id:17 order:id_desc"))
        vm.loadMore()
        val second = withTimeout(5000) { vm.state.first { it.page == 2 } }
        assertEquals(listOf(99L), second.posts.map { it.id })
        assertTrue(second.endReached)
        session.switchAccount(Credentials("member", "key"))
        withTimeout(5000) { vm.state.first { it.posts.isEmpty() && it.page == 0 } }
    }

    @Test
    fun publicFavoritesFilterWithoutLosingPagesOrChangingViewerHeart(): Unit = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val (session, settings) = newSession(fakeTransport { op ->
            requests.add(op)
            if (op.contains("\"page\":1")) {
                """{"ok":{"posts":[${(1..40).joinToString(",") { samplePostJson(it.toLong()) }}],"raw_count":40}}"""
            } else """{"ok":{"posts":[${samplePostJson(99, false)}],"raw_count":1}}"""
        })
        session.preferences.restoreGuest(SitePreferences(blocked = (1..40).joinToString("\n") { "tag_$it" }))
        val vm = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        val first = withTimeout(5000) { vm.state.first { it.page == 1 } }
        assertTrue(first.filtered)
        assertFalse(first.endReached)
        assertTrue(requests.first().contains("\"owner_id\":17"))
        vm.loadMore()
        val second = withTimeout(5000) { vm.state.first { it.page == 2 } }
        assertEquals(listOf(99L), second.posts.map { it.id })
        assertFalse(second.posts.single().favorited)
        session.switchAccount(Credentials("member", "key"))
        withTimeout(5000) { vm.state.first { it.posts.isEmpty() && it.page == 0 } }
    }

    @Test
    fun publicFavoritesRejectLateResultsAfterReturningToTheSameAccount(): Unit = runBlocking {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(1)
        val (session, settings) = newSession(fakeTransport {
            started.countDown()
            try {
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                """{"ok":{"posts":[${samplePostJson(7)}],"raw_count":1}}"""
            } finally {
                finished.countDown()
            }
        })
        val accountA = Credentials("A", "key")
        session.switchAccount(accountA)
        session.preferences.restoreGuest(SitePreferences())
        val vm = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        try {
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            session.switchAccount(Credentials("B", "key"))
            session.switchAccount(accountA)
            release.countDown()
            assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(vm.state.value.posts.isEmpty())
            assertEquals(0, vm.state.value.page)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun publicFavoritesApplySafeModeAndDiscardRowsOnAccessDenial(): Unit = runBlocking {
        val denied = java.util.concurrent.atomic.AtomicBoolean(false)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val (session, settings) = newSession(fakeTransport {
            when {
                denied.get() -> """{"err":{"code":"denied","http_status":403}}"""
                attempts.incrementAndGet() == 1 -> {
                    val unsafe = samplePostJson(1).replace("\"rating\":\"s\"", "\"rating\":\"e\"")
                    """{"ok":{"posts":[$unsafe,${samplePostJson(2)}],"raw_count":2}}"""
                }
                else -> {
                    started.complete(Unit)
                    runBlocking { withTimeout(5000) { release.await() } }
                    """{"ok":{"posts":[${samplePostJson(3)}],"raw_count":1}}"""
                }
            }
        })
        val vm = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        assertEquals(listOf(1L, 2L), withTimeout(5000) { vm.state.first { it.page == 1 } }.posts.map { it.id })
        try {
            session.safeOnly.value = true
            withTimeout(5000) { started.await() }
            val pending = withTimeout(5000) { vm.state.first { it.loading && it.filtered } }
            assertEquals(listOf(2L), pending.posts.map { it.id })
        } finally {
            release.complete(Unit)
        }
        withTimeout(5000) { vm.state.first { !it.loading && it.posts.singleOrNull()?.id == 3L } }
        denied.set(true)
        vm.refresh()
        val state = withTimeout(5000) { vm.state.first { it.visibilityDenied } }
        assertTrue(state.posts.isEmpty())
        assertFalse(state.filtered)
        assertTrue(state.endReached)
    }

    @Test
    fun profileGridsKeepEligibleRowsDuringPolicyRefreshAndRetry() = runBlocking {
        for (favorites in listOf(false, true)) {
            val attempts = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val (session, settings) = newSession(fakeTransport { op ->
                val rows = when (attempts.incrementAndGet()) {
                    1 -> samplePostJson(1).replace("\"rating\":\"s\"", "\"rating\":\"e\"") + "," + samplePostJson(2)
                    2 -> {
                        started.complete(Unit)
                        runBlocking { withTimeout(5000) { release.await() } }
                        return@fakeTransport """{"err":{"code":"network"}}"""
                    }
                    else -> samplePostJson(3)
                }
                if ("owner_id" in op) """{"ok":{"posts":[$rows],"raw_count":2}}"""
                else """{"ok":[$rows]}"""
            })
            val vm = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = favorites)
            withTimeout(5000) { vm.state.first { it.posts.size == 2 } }
            try {
                session.safeOnly.value = true
                withTimeout(5000) { started.await() }
                val pending = withTimeout(5000) { vm.state.first { it.loading } }
                assertEquals(listOf(2L), pending.posts.map { it.id })
            } finally {
                release.complete(Unit)
            }
            val failed = withTimeout(5000) { vm.state.first { it.error != null } }
            assertEquals(listOf(2L), failed.posts.map { it.id })
            vm.retry()
            withTimeout(5000) { vm.state.first { it.posts.singleOrNull()?.id == 3L } }
            assertEquals(3, attempts.get())
        }
    }

    @Test
    fun profileGridRetriesTheFailedPageAndKeepsVisibleRowsUntilSuccess(): Unit = runBlocking {
        val pages = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val (session, settings) = newSession(fakeTransport { op ->
            val page = if (op.contains("\"page\":1")) 1 else 2
            pages.add(page)
            when (pages.size) {
                1 -> """{"ok":[${(1L..40L).joinToString { samplePostJson(it) }}]}"""
                2, 4 -> """{"err":{"code":"network"}}"""
                else -> """{"ok":[${samplePostJson(if (page == 1) 50 else 41)}]}"""
            }
        })
        val vm = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(5000) { vm.state.first { it.page == 1 } }
        vm.loadMore()
        assertEquals(40, withTimeout(5000) { vm.state.first { it.error != null } }.posts.size)
        vm.retry()
        assertEquals(41L, withTimeout(5000) { vm.state.first { it.page == 2 } }.posts.last().id)
        vm.refresh()
        assertEquals(41, withTimeout(5000) { vm.state.first { it.error != null } }.posts.size)
        vm.retry()
        assertEquals(50L, withTimeout(5000) { vm.state.first { it.page == 1 && !it.loading } }.posts.single().id)
        assertEquals(listOf(1, 2, 2, 1, 1), pages)
    }

    @Test
    fun uploadsFilterKnownOwnerBeforeCachingWhenPostOmitsUploader(): Unit = runBlocking {
        val (session, settings) = newSession(fakeTransport { """{"ok":[${samplePostJson(99)}]}""" })
        session.preferences.restoreGuest(SitePreferences(blocked = "userid:17", blockAuthors = true))
        val vm = ProfileUploadsViewModel(session, 17, settings, scope)
        val loaded = withTimeout(5000) { vm.state.first { it.page == 1 } }
        assertTrue(loaded.posts.isEmpty())
        assertTrue(loaded.filtered)
        assertNull(session.postCache.get(99))
    }

    @Test
    fun revokedDetailLeavesEveryProfileGridAndCannotReturnFromAnOverlappingPage(): Unit = runBlocking {
        for (response in listOf(
            """{"err":{"code":"denied","http_status":403}}""",
            """{"err":{"code":"not_found","http_status":404}}""",
            """{"ok":{"id":42,"rating":"e"}}""",
        )) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val rows = "${samplePostJson(42)},${samplePostJson(41)}"
            val (session, settings) = newSession(fakeTransport { op ->
                when {
                    "tag_counts" in op -> """{"ok":{}}"""
                    "settings" in op || "verify" in op -> """{"ok":{"id":7,"name":"reader","safe":true}}"""
                    "\"op\":\"post\"" in op -> response
                    "user_profile" in op -> """{"ok":{"id":17,"name":"owner","avatar_id":42}}"""
                    "owner_id" in op -> {
                        if ("\"owner_id\":18" in op) {
                            started.complete(Unit)
                            runBlocking { withTimeout(5000) { release.await() } }
                        }
                        """{"ok":{"posts":[$rows],"raw_count":2}}"""
                    }
                    else -> """{"ok":[$rows]}"""
                }
            })
            session.signIn("reader", "key") {}
            session.safeOnly.value = true
            val uploads = ProfileUploadsViewModel(session, 17, settings, scope)
            val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
            for (grid in listOf(uploads, favorites)) {
                assertEquals(listOf(42L, 41L), withTimeout(5000) { grid.state.first { it.page == 1 } }.posts.map { it.id })
            }
            val profile = UserProfileViewModel(session, 17, scope)
            assertNotNull(withTimeout(5000) { profile.state.first { !it.loading } }.avatarUrl)
            val other = ProfileUploadsViewModel(session, 18, settings, scope, publicFavorites = true)
            withTimeout(5000) { started.await() }
            val entry = SupervisorJob()
            try {
                val detail = PostDetailViewModel(session, 42, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined), uploadOwner = 17)
                withTimeout(5000) { detail.state.first { it.post == null && it.error != null } }
            } finally {
                entry.cancel()
                entry.join()
                release.complete(Unit)
            }
            withTimeout(5000) { other.state.first { it.page == 1 } }
            for (grid in listOf(favorites, uploads, other)) {
                assertEquals(listOf(41L), grid.state.value.posts.map { it.id })
            }
            assertNull(profile.state.value.avatarUrl)
            assertNull(session.postCache.get(42))
            for (grid in listOf(uploads, favorites)) {
                grid.refresh()
                val refreshed = withTimeout(5000) { grid.state.first { !it.loading } }
                assertNull(refreshed.error)
                assertEquals(listOf(41L), refreshed.posts.map { it.id })
            }
            val reopened = UserProfileViewModel(session, 17, scope)
            assertNull(withTimeout(5000) { reopened.state.first { !it.loading } }.avatarUrl)
        }
    }

    @Test
    fun delayedPublicFavoritesReuseThePreviewRestoredByUploads(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fresh = "https://example.com/current.jpg"
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "\"op\":\"post\"" in op -> """{"ok":{"id":42,"rating":"e"}}"""
                "user_profile" in op -> """{"ok":{"id":17,"name":"owner","avatar_id":42}}"""
                "owner_id" in op -> {
                    started.complete(Unit)
                    runBlocking { withTimeout(5000) { release.await() } }
                    """{"ok":{"posts":[${samplePostJson(42)}],"raw_count":1}}"""
                }
                else -> """{"ok":[{"id":42,"rating":"e","preview":"$fresh"}]}"""
            }
        })
        session.safeOnly.value = true
        val detail = PostDetailViewModel(session, 42, coroutineScope = scope)
        withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.filtered_post } }
        session.safeOnly.value = false
        val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        try {
            withTimeout(5000) { started.await() }
            val uploads = ProfileUploadsViewModel(session, 17, settings, scope)
            assertEquals(fresh, withTimeout(5000) { uploads.state.first { it.page == 1 } }.posts.single().preview)
        } finally {
            release.complete(Unit)
        }
        val settled = withTimeout(5000) { favorites.state.first { it.page == 1 } }
        val profile = UserProfileViewModel(session, 17, scope)
        assertEquals(fresh, withTimeout(5000) { profile.state.first { !it.loading } }.avatarUrl)
        assertEquals(fresh, settled.posts.single().preview)
    }
    @Test
    fun relaxingSafeModeRestoresFilteredDetailToBothProfileTabs(): Unit = runBlocking {
        val row = samplePostJson(42).replace("\"rating\":\"s\"", "\"rating\":\"q\"")
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "owner_id" in op -> """{"ok":{"posts":[$row],"raw_count":1}}"""
                "\"op\":\"search\"" in op -> """{"ok":[$row]}"""
                else -> """{"err":{"code":"network"}}"""
            }
        })
        val tabs = listOf(ProfileUploadsViewModel(session, 17, settings, scope),
            ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true))
        suspend fun rows() = tabs.map { tab ->
            withTimeout(5000) { tab.state.first { it.page == 1 && !it.loading } }.posts.map { it.id }
        }
        val allowed = listOf(listOf(42L), listOf(42L))
        assertEquals(allowed, rows())
        val entry = SupervisorJob()
        try {
            val detail = PostDetailViewModel(session, 42, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined))
            assertEquals("q", withTimeout(5000) { detail.state.first { it.post != null } }.post?.rating)
            session.safeOnly.value = true
            withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.filtered_post } }
            assertTrue(rows().all { it.isEmpty() })
        } finally {
            entry.cancel()
            entry.join()
        }
        session.safeOnly.value = false
        assertEquals(allowed, rows())
    }

    @Test
    fun blockedUploadOwnerCannotReturnThroughFavoritesWithoutAnUploader(): Unit = runBlocking {
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "user_profile" in op -> """{"ok":{"id":17,"name":"owner","avatar_id":42}}"""
                "owner_id" in op -> """{"ok":{"posts":[${samplePostJson(42)}],"raw_count":1}}"""
                "tag_counts" in op -> """{"ok":{}}"""
                else -> """{"ok":[${samplePostJson(42)}]}"""
            }
        })
        val uploads = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(5000) { uploads.state.first { it.posts.singleOrNull()?.id == 42L } }
        val entry = SupervisorJob()
        val detail = PostDetailViewModel(session, 42, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined), uploadOwner = 17)
        withTimeout(5000) { detail.state.first { it.post?.id == 42L } }
        session.preferences.restoreGuest(SitePreferences(blocked = "userid:17", blockAuthors = true))
        withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.filtered_post } }
        entry.cancel()
        entry.join()
        val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        assertTrue(withTimeout(5000) { favorites.state.first { it.page == 1 } }.posts.isEmpty())
        favorites.refresh()
        assertTrue(withTimeout(5000) { favorites.state.first { !it.loading } }.posts.isEmpty())
        val blockedProfile = UserProfileViewModel(session, 17, scope)
        assertNull(withTimeout(5000) { blockedProfile.state.first { !it.loading } }.avatarUrl)
        session.preferences.restoreGuest(SitePreferences())
        for (tab in listOf(uploads, favorites)) {
            assertEquals(42L, withTimeout(5000) { tab.state.first { it.posts.singleOrNull()?.id == 42L } }.posts.single().id)
        }
        val profile = UserProfileViewModel(session, 17, scope)
        assertEquals("https://example.com/p42.jpg", withTimeout(5000) { profile.state.first { !it.loading } }.avatarUrl)
    }

    @Test
    fun removingBlacklistRestoresRowsWhileDetailRemainsOpen(): Unit = runBlocking {
        val pages = AtomicInteger()
        val (session, settings) = newSession(fakeTransport { op ->
            if ("tag_counts" in op) """{"ok":{}}""" else {
                pages.incrementAndGet()
                if ("owner_id" in op) """{"ok":{"posts":[${samplePostJson(42)}],"raw_count":1}}"""
                else """{"ok":[${samplePostJson(42)}]}"""
            }
        })
        val tabs = listOf(ProfileUploadsViewModel(session, 17, settings, scope),
            ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true))
        for (tab in tabs) withTimeout(5000) { tab.state.first { it.posts.singleOrNull()?.id == 42L } }
        val detail = PostDetailViewModel(session, 42, coroutineScope = scope)
        withTimeout(5000) { detail.state.first { it.post?.id == 42L } }
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_42"))
        withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.filtered_post } }
        for (tab in tabs) withTimeout(5000) { tab.state.first { it.page == 1 && it.posts.isEmpty() } }
        session.preferences.restoreGuest(SitePreferences())
        for (tab in tabs) withTimeout(5000) { tab.state.first { it.posts.singleOrNull()?.id == 42L } }
        assertEquals(2, pages.get())
    }

    @Test
    fun relaxingPreferencesDoesNotUndoAnAccessDenial(): Unit = runBlocking {
        val pages = AtomicInteger()
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "tag_counts" in op -> """{"ok":{}}"""
                "settings" in op || "verify" in op -> """{"ok":{"id":7,"name":"reader"}}"""
                "\"op\":\"post\"" in op -> """{"err":{"code":"denied","http_status":403}}"""
                else -> {
                    pages.incrementAndGet()
                    """{"ok":[${samplePostJson(42)}]}"""
                }
            }
        })
        session.signIn("reader", "key") {}
        val tab = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(5000) { tab.state.first { it.posts.singleOrNull()?.id == 42L } }
        val detail = PostDetailViewModel(session, 42, coroutineScope = scope)
        withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.denied } }
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_42"))
        assertTrue(tab.state.value.posts.isEmpty())
        session.preferences.restoreGuest(SitePreferences())
        assertTrue(tab.state.value.posts.isEmpty())
        assertEquals(1, pages.get())
    }

    @Test
    fun delayedBrowseCannotReplaceReauthorizedAvatar() = staleAvatarAfterRetry(GalleryPage.BROWSE)

    @Test
    fun delayedFavoritesCannotReplaceReauthorizedAvatar() = staleAvatarAfterRetry(GalleryPage.FAVORITES)

    @Test
    fun browseStartedDuringDenialCannotReplaceReauthorizedAvatar() = staleAvatarAfterRetry(GalleryPage.BROWSE, duringDenial = true)

    @Test
    fun retainedBookmarkCannotReplaceReauthorizedAvatar() = staleAvatarAfterRetry(GalleryPage.BOOKMARKS)

    private fun staleAvatarAfterRetry(source: GalleryPage, duringDenial: Boolean = false): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val details = AtomicInteger()
        val fresh = "https://example.com/current.jpg"
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "tag_counts" in op -> """{"ok":{}}"""
                "settings" in op || "verify" in op -> """{"ok":{"id":7,"name":"reader"}}"""
                "user_profile" in op -> """{"ok":{"id":17,"name":"owner","avatar_id":42}}"""
                "\"op\":\"post\"" in op -> if (details.incrementAndGet() == 1)
                    """{"err":{"code":"denied","http_status":403}}"""
                    else """{"ok":{"id":42,"rating":"s","preview":"$fresh","vote":0}}"""
                else -> {
                    started.complete(Unit)
                    runBlocking { withTimeout(5000) { release.await() } }
                    val rows = "${samplePostJson(42)},${samplePostJson(41)}"
                    if ("favorites" in op) """{"ok":{"posts":[$rows],"raw_count":2}}""" else """{"ok":[$rows]}"""
                }
            }
        })
        session.signIn("reader", "key") {}
        var browse = if (source == GalleryPage.BROWSE && !duringDenial) FeedViewModel(session, settings, page = source, coroutineScope = scope) else null
        val favorites = if (source == GalleryPage.FAVORITES) FavoritesViewModel(session, settings, coroutineScope = scope) else null
        val library = if (source == GalleryPage.BOOKMARKS) library(session, settings) else null
        val saved = samplePost(42)
        library?.toggleBookmark(saved)
        val entry = SupervisorJob()
        try {
            if (library == null && !duringDenial) withTimeout(5000) { started.await() }
            val detail = PostDetailViewModel(session, 42, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined))
            withTimeout(5000) { detail.state.first { it.error == net.exyz.app.R.string.denied } }
            if (duringDenial) {
                browse = FeedViewModel(session, settings, page = source, coroutineScope = scope)
                withTimeout(5000) { started.await() }
            }
            detail.retry()
            withTimeout(5000) { detail.state.first { it.post?.preview == fresh } }
        } finally {
            entry.cancel()
            entry.join()
            release.complete(Unit)
        }
        withTimeout(5000) {
            browse?.state?.first { it.page == 1 }
            favorites?.state?.first { it.page == 1 }
            library?.toggleBookmark(library.bookmarks.first { it.isNotEmpty() }.single())
        }
        val profile = UserProfileViewModel(session, 17, scope)
        assertEquals(fresh, withTimeout(5000) { profile.state.first { !it.loading } }.avatarUrl)
    }

    @Test
    fun oldProfilePageCannotOverwriteAReadAuthorizedAfterRevocation(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val details = AtomicInteger()
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "tag_counts" in op -> """{"ok":{}}"""
                "settings" in op || "verify" in op -> """{"ok":{"id":7,"name":"reader"}}"""
                "\"op\":\"post\"" in op -> if (details.incrementAndGet() == 1)
                    """{"err":{"code":"denied","http_status":403}}"""
                    else """{"ok":{"id":42,"rating":"q","vote":0}}"""
                else -> {
                    started.complete(Unit)
                    runBlocking { withTimeout(5000) { release.await() } }
                    """{"ok":[${samplePostJson(42)}]}"""
                }
            }
        })
        session.signIn("reader", "key") {}
        val grid = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(5000) { started.await() }
        val entry = SupervisorJob()
        try {
            val denied = PostDetailViewModel(session, 42, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined))
            withTimeout(5000) { denied.state.first { it.error == net.exyz.app.R.string.denied } }
            denied.retry()
            withTimeout(5000) { denied.state.first { it.post?.rating == "q" } }
        } finally {
            entry.cancel()
            entry.join()
            release.complete(Unit)
        }
        val page = withTimeout(5000) { grid.state.first { it.page == 1 } }
        assertTrue(page.posts.isEmpty())
        assertEquals("q", session.postCache.get(42)?.rating)
    }

    @Test
    fun sameViewerRenewsNumberedUploadsOnTheSelectedPage(): Unit = runBlocking {
        val pages = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val (session, settings) = newSession(fakeTransport { op ->
            if ("settings" in op || "verify" in op) """{"ok":{"id":7,"name":"reader"}}""" else {
                val page = if ("\"page\":3" in op) 3 else 1
                pages.add(page)
                """{"ok":[${samplePostJson(pages.size.toLong())}]}"""
            }
        })
        settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(paginated = true)) }
        withTimeout(3000) { settings.settings.first { it.galleryDisplay.paginated } }
        session.signIn("reader", "first") {}
        val vm = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(3000) { vm.state.first { it.page == 1 } }
        vm.goToPage(3)
        withTimeout(3000) { vm.state.first { it.page == 3 } }
        session.signIn("reader", "renewed") {}
        val refreshed = withTimeout(3000) { vm.state.first { it.posts.singleOrNull()?.id == 3L } }
        assertEquals(3, refreshed.page)
        assertEquals(listOf(1, 3, 3), pages)
    }

    @Test
    fun failedRenewalSettingsOfferRetryBeforeAnyNewUploads(): Unit = runBlocking {
        val reads = AtomicInteger()
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "settings" in op && reads.incrementAndGet() == 2 -> """{"err":{"code":"network"}}"""
                "tag_counts" in op -> """{"ok":{}}"""
                "settings" in op || "verify" in op -> """{"ok":{"id":7,"name":"reader"}}"""
                "user_profile" in op -> """{"ok":{"id":17,"name":"Owner"}}"""
                else -> """{"ok":[${samplePostJson(reads.get().toLong())}]}"""
            }
        })
        session.signIn("reader", "old") {}
        val profile = UserProfileViewModel(session, 17, scope)
        val grid = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(3000) { grid.state.first { it.page == 1 } }
        session.signIn("reader", "renewed") {}
        withTimeout(3000) { profile.state.first { it.profile?.name == "Owner" } }
        withTimeout(3000) { session.preferences.state.first { it.error != null } }
        val failed = withTimeout(3000) { grid.state.first { it.error != null } }
        assertEquals(net.exyz.app.R.string.network_error, failed.error)
        assertTrue(failed.posts.isEmpty())
        grid.retry()
        assertEquals(3L, withTimeout(3000) { grid.state.first { it.page == 1 } }.posts.single().id)
    }

    @Test
    fun backupReplacingSameNameWithDifferentCanonicalIdClearsProfileAndPoolCovers() = runBlocking {
        var accountId = 7L
        val (session, _) = newSession(fakeTransport { op ->
            when {
                "settings" in op -> if (accountId == 7L) """{"ok":{"id":7,"name":"reader"}}"""
                    else """{"err":{"code":"network"}}"""
                "user_profile" in op -> """{"ok":{"id":17,"name":"Artist","favorite_count":15}}"""
                "\"pools\"" in op -> """{"ok":[${samplePoolJson(11, listOf(1L))}]}"""
                else -> """{"ok":[${samplePostJson(1)}]}"""
            }
        }, Site.BLEP)
        session.switchAccount(Credentials("reader", "old", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        val profile = UserProfileViewModel(session, 17, scope)
        val pools = PoolsViewModel(session, coroutineScope = scope)
        pools.load()
        withTimeout(2_000) {
            profile.state.first { it.profile?.favoriteCount == 15L }
            pools.state.first { it.covers[11L] != null }
        }
        accountId = 8L
        session.refreshAfterBackup(Credentials("reader", "new", "8"))
        withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertFalse(session.isFilterPolicyReady())
        assertNull(profile.state.value.profile)
        assertTrue(pools.state.value.covers.isEmpty())
        assertNull(session.poolCache.get(11))
    }

    @Test
    fun sameVerifiedAccountRenewalReloadsProfileAndUploads(): Unit = runBlocking {
        val (session, settings) = newSession(fakeTransport { op ->
            when {
                "verify" in op || "settings" in op -> """{"ok":{"id":7,"name":"member"}}"""
                "user_profile" in op -> """{"ok":{"id":17,"name":"Canonical"}}"""
                else -> """{"ok":[${samplePostJson(99)}]}"""
            }
        })
        session.signIn("member", "key") { }
        session.preferences.restoreGuest(SitePreferences())
        val profile = UserProfileViewModel(session, 17, scope)
        val uploads = ProfileUploadsViewModel(session, 17, settings, scope)
        withTimeout(5000) { profile.state.first { it.profile != null } }
        withTimeout(5000) { uploads.state.first { it.page == 1 } }
        session.signIn("member", "new key") { }
        session.preferences.restoreGuest(SitePreferences())
        assertEquals("Canonical", withTimeout(5000) { profile.state.first { it.profile != null } }.profile?.name)
        assertEquals(99L, withTimeout(5000) { uploads.state.first { it.page == 1 } }.posts.single().id)
    }

    @Test
    fun userProfileRechecksCachedAvatarAndClearsPrivateCountsOnSessionChange(): Unit = runBlocking {
        val (session, _) = newSession(fakeTransport { op ->
            check("user_profile" in op)
            """{"ok":{"id":17,"name":"Canonical","avatar_id":42,"favorite_count":15}}"""
        })
        session.postCache.put(samplePost(42).copy(rating = "q"))
        val vm = UserProfileViewModel(session, 17, scope)
        val ready = withTimeout(5000) { vm.state.first { !it.loading } }
        assertEquals(15L, ready.profile?.favoriteCount)
        assertEquals("https://example.com/p42.jpg", ready.avatarUrl)
        session.safeOnly.value = true
        withTimeout(5000) { vm.state.first { it.avatarUrl == null } }
        session.safeOnly.value = false
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_42"))
        assertNull(vm.state.value.avatarUrl)
        session.switchAccount(Credentials.ANONYMOUS)
        assertNull(vm.state.value.profile)
    }

    @Test
    fun profileHidesPrivateCountsBeforeQueuedCollectorsResume() = runBlocking {
        val (session, _) = newSession(fakeTransport { op ->
            if ("settings" in op) """{"ok":{"id":7,"name":"reader"}}"""
            else """{"ok":{"id":17,"name":"Owner","favorite_count":15}}"""
        })
        session.switchAccount(Credentials("reader", "key"))
        withTimeout(2000) { session.preferences.state.first { it.ready } }
        // Use this event loop so the switch and first observation happen in the same turn.
        val entry = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val displayed = UserProfileViewModel(session, 17, entry).state
            assertEquals(15L, withTimeout(2000) { displayed.first { !it.loading } }.profile?.favoriteCount)
            session.switchAccount(Credentials.ANONYMOUS)
            assertNull(displayed.value.profile)
            assertNull(displayed.first().profile)
        } finally {
            entry.cancel()
        }
    }

    @Test
    fun profileReloadRetainsSameSessionHeaderOnlyUntilDenied(): Unit = runBlocking {
        val reads = AtomicInteger()
        val release = java.util.concurrent.CountDownLatch(1)
        val (session, _) = newSession(fakeTransport {
            if (reads.incrementAndGet() == 1) """{"ok":{"id":17,"name":"Reader"}}"""
            else {
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                """{"err":{"code":"denied","http_status":403}}"""
            }
        })
        val vm = UserProfileViewModel(session, 17, scope)
        withTimeout(5000) { vm.state.first { !it.loading } }
        try {
            vm.reload()
            vm.reload()
            assertTrue(vm.state.value.loading)
            assertEquals("Reader", vm.state.value.profile?.name)
        } finally {
            release.countDown()
        }
        val denied = withTimeout(5000) { vm.state.first { !it.loading } }
        assertNull(denied.profile)
        assertNotNull(denied.error)
        assertEquals(2, reads.get())
    }

    @Test
    fun unauthorizedProfileOffersSignInAndWaitsForRateLimitBeforeRetry(): Unit = runBlocking {
        val (authSession, _) = newSession(fakeTransport { """{"err":{"code":"auth"}}""" })
        val auth = UserProfileViewModel(authSession, 17, scope)
        val denied = withTimeout(5000) { auth.state.first { !it.loading } }
        assertEquals(net.exyz.app.R.string.auth_error, denied.error)

        val attempts = AtomicInteger()
        val (limitedSession, _) = newSession(fakeTransport {
            if (attempts.incrementAndGet() == 1) """{"err":{"code":"limited","http_status":429,"retry_after_ms":500}}"""
            else """{"ok":{"id":17,"name":"After"}}"""
        })
        val limited = UserProfileViewModel(limitedSession, 17, scope)
        val waiting = withTimeout(5000) { limited.state.first { it.retryBlocked } }
        assertEquals(net.exyz.app.R.string.limited, waiting.error)
        limited.reload()
        assertEquals(1, attempts.get())
        withTimeout(5000) { limited.state.first { !it.retryBlocked } }
        limited.reload()
        assertEquals("After", withTimeout(5000) { limited.state.first { it.profile != null } }.profile?.name)
    }

    @Test
    fun userProfileCancelsPendingReadAcrossAccountRoundTrip(): Unit = runBlocking {
        val started = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val (session, _) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if ("user_profile" !in opJson) return """{"ok":{"id":1,"name":"Member"}}"""
                started.complete(requestId)
                runBlocking { withTimeout(5000) { release.await() } }
                return """{"ok":{"id":17,"name":"Old","favorite_count":77}}"""
            }
            override fun cancel(requestId: Long) { cancelled.complete(requestId) }
        })
        val vm = UserProfileViewModel(session, 17, scope)
        try {
            val pending = withTimeout(5000) { started.await() }
            session.switchAccount(Credentials("member", "test"))
            session.switchAccount(Credentials.ANONYMOUS)
            assertEquals(pending, withTimeout(5000) { cancelled.await() })
        } finally {
            release.complete(Unit)
        }
        assertNull(vm.state.value.profile)
    }

    @Test
    fun userProfileRejectsMismatchedIdentityAndRetriesWithoutGuessingByName(): Unit = runBlocking {
        val attempts = AtomicInteger()
        val (session, _) = newSession(fakeTransport {
            if (attempts.incrementAndGet() == 1) """{"ok":{"id":41,"name":"Other"}}"""
            else """{"ok":{"id":42,"name":"Renamed"}}"""
        })
        val vm = UserProfileViewModel(session, 42, scope)
        val error = withTimeout(5000) { vm.state.first { !it.loading } }
        assertNull(error.profile)
        assertNotNull(error.error)
        vm.reload()
        val ready = withTimeout(5000) { vm.state.first { it.profile != null } }
        assertEquals("Renamed", ready.profile?.name)
    }

    private fun library(
        session: SiteSession,
        settings: SettingsRepository,
        progressRepo: ReadingProgressRepository = ReadingProgressRepository(FakeReadingProgressStore(), Site.E621),
    ): LibraryViewModel {
        val bookmarkRepo = BookmarkRepository(
            store = FakeBookmarkStore(),
            site = Site.E621,
            codec = object : BookmarkCodec {
                private val byId = mutableMapOf<String, Post>()
                override fun encode(post: Post): String = post.id.toString().also { byId[it] = post }
                override fun decode(payload: String, site: Site, forRestore: Boolean): Post? = byId[payload]
            },
        )
        val historyRepo = BrowsingHistoryRepository(FakeHistoryStore(), Site.E621)
        val poolBookmarkRepo = PoolBookmarkRepository(FakePoolBookmarkStore(), Site.E621)

        return LibraryViewModel(
            siteSession = session,
            bookmarkRepository = bookmarkRepo,
            browsingHistoryRepository = historyRepo,
            poolBookmarkRepository = poolBookmarkRepo,
            readingProgressRepository = progressRepo,
            settingsRepository = settings,
            coroutineScope = scope,
        )

    }

    @Test
    fun supersededJumpAndDeletedFileCannotReplaceDurableProgress(): Unit = runBlocking {
        val calls = AtomicInteger()
        val (session, settings) = newSession(fakeTransport { calls.incrementAndGet(); throw IOException("offline") })
        val progress = ReadingProgressRepository(FakeReadingProgressStore(), session.site)
        val library = library(session, settings, progress)
        val order = PoolOrderSnapshot(session.site, 7, 0, (1L..100L).toList())
        val active = AtomicInteger(65)
        suspend fun settle(id: Int, readable: () -> Boolean) {
            val request = PoolPageRequest(order, session.epoch.get(), PoolPageRef(id.toLong(), id - 1), { false }, readable)
            library.recordPoolReadingProgress(request, PoolPageSettlement(id.toLong(), id - 1, 100, false))
        }
        settle(65) { true }
        val file = java.io.File.createTempFile("page66", ".png")
        try {
            val storage = net.exyz.app.data.LocalDownloadStorage(requireNotNull(file.parentFile))
            val record = net.exyz.app.data.DownloadRecord(
                site = session.site.id, postId = 66, filename = file.name, mime = "image/png", sourceUrl = "",
                state = net.exyz.app.data.DownloadState.DONE, localUri = storage.uriForFile(file), rating = "s",
                poolId = 7, poolPosition = 65, poolPostCount = 100,
            )
            fun offlineTarget() = net.exyz.app.ui.pools.resolveDownloadedPoolPost(
                listOf(record), null, PoolReadingPolicy(true, net.exyz.app.model.Blacklist("")),
            ) { storage.isReadable(it.localUri) }
            assertEquals(66L, offlineTarget())
            assertTrue(file.delete())
            assertNull(offlineTarget())
            settle(66) { storage.isReadable(record.localUri) }
            assertEquals(65L, progress.load().single().lastPostId)
            active.set(67)
            val checking = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val jump = async {
                settle(67) {
                    checking.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                    active.get() == 67
                }
            }
            withTimeout(2_000) { checking.await() }
            active.set(68)
            release.complete(Unit)
            jump.await()
            assertEquals(65L, progress.load().single().lastPostId)
            settle(68) { active.get() == 68 }
            assertEquals(68L, progress.load().single().lastPostId)
            assertEquals(0, calls.get())
        } finally {
            file.delete()
        }
    }
    @Test
    fun revokedPageCannotReplaceCommittedProgress(): Unit = runBlocking {
        val (session, settings) = newSession(fakeTransport { error("No Site request") })
        val vm = library(session, settings)
        val order = PoolOrderSnapshot(Site.E621, 7, 0, (1L..100L).toList())
        fun request(id: Long) = PoolPageRequest(order, session.epoch.get(), PoolPageRef(id, id.toInt() - 1), { false }) { true }
        vm.recordPoolReadingProgress(request(12), PoolPageSettlement(12, 11, 100, false))
        withTimeout(2_000) { vm.readingProgress.first { items -> items.any { it.lastPostId == 12L } } }
        session.postCache.revoke(65L)
        vm.recordPoolReadingProgress(request(65), PoolPageSettlement(65, 64, 100, false))
        val other = PoolPageRequest(PoolOrderSnapshot(Site.E621, 8, 0, listOf(66)), session.epoch.get(), PoolPageRef(66, 0), { true }) { true }
        vm.recordPoolReadingProgress(other, PoolPageSettlement(66, 0, 1, true))
        val progress = withTimeout(2_000) { vm.readingProgress.first { items -> items.any { it.poolId == 8L } } }
        assertEquals(12L, progress.single { it.poolId == 7L }.lastPostId)
    }
    @Test
    fun libraryViewModelOverlaysFavoriteOverridesAndPersistsPoolBookmarksAndProgress(): Unit = runBlocking {
        val (session, settings) = newSession(fakeTransport { """{"ok":[]}""" })
        val vm = library(session, settings)
        val post = samplePost(42L, favorited = false)
        vm.toggleBookmark(post)
        withTimeout(2_000) { vm.bookmarks.first { it.any { p -> p.id == 42L } } }
        assertFalse(vm.bookmarks.value.first { it.id == 42L }.favorited)

        session.setFavoriteOverride(42L, true)
        withTimeout(2_000) { vm.bookmarks.first { it.firstOrNull { p -> p.id == 42L }?.favorited == true } }
        assertTrue(vm.bookmarks.value.first { it.id == 42L }.favorited)

        val pool = PoolSummary(7L, "Test Pool", "Desc", "series", true, 2, listOf(1L, 2L))
        vm.togglePoolBookmark(pool)
        withTimeout(2_000) { vm.poolBookmarks.first { it.any { p -> p.poolId == 7L } } }

        val order = session.poolCoordinator.freezeOrderSnapshot(pool)
        val request = PoolPageRequest(order, session.epoch.get(), PoolPageRef(2, 1), { true }) { true }
        vm.recordPoolReadingProgress(request, PoolPageSettlement(postId = 2L, pageIndex = 1, totalPosts = 2, completed = true))
        withTimeout(2_000) { vm.readingProgress.first { it.any { p -> p.poolId == 7L && p.completed } } }
    }

    @Test
    fun poolCoversFollowLocalRulesWithoutRefetchingTheListOrProbingMoreCandidates() = runBlocking {
        val calls = AtomicInteger()
        val (session, _) = newSession(fakeTransport { op ->
            calls.incrementAndGet()
            if ("\"pools\"" in op) """{"ok":[${samplePoolJson(11, (1L..8L).toList())}]}"""
            else """{"ok":[${samplePostJson(1)},${samplePostJson(2)}]}"""
        })
        val vm = PoolsViewModel(session, coroutineScope = scope)
        vm.load()
        suspend fun cover(id: Long) = withTimeout(5000) {
            vm.state.first { it.covers[11L] == "https://example.com/p$id.jpg" }
        }
        cover(1)
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_1"))
        cover(2)
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_1", blockAuthors = true))
        assertEquals("https://example.com/p2.jpg", vm.state.value.covers[11L])
        session.preferences.restoreGuest(SitePreferences(blocked = "tag_*", blockAuthors = true))
        assertEquals(11L, vm.state.value.pools.single().id)
        assertTrue(vm.state.value.covers.isEmpty())
        session.preferences.restoreGuest(SitePreferences())
        cover(1)
        assertEquals(2, calls.get())
    }

    @Test
    fun poolsViewModelLoadsPoolsAndRefreshesOnSessionEpochChange(): Unit = runBlocking {
        val poolRequests = AtomicInteger(0)
        val (session, _) = newSession(fakeTransport { op ->
            when {
                op.contains("\"pools\"") -> {
                    poolRequests.incrementAndGet()
                    """{"ok":[${samplePoolJson(11L)}]}"""
                }
                else -> """{"ok":[]}"""
            }
        })
        val vm = PoolsViewModel(siteSession = session, coroutineScope = scope)
        vm.load()
        withTimeout(2_000) { vm.state.first { it.pools.isNotEmpty() } }
        assertEquals(11L, vm.state.value.pools.first().id)
        val beforeEpoch = poolRequests.get()

        session.switchAccount(Credentials(username = "alice", key = "secret", accountId = "9"))
        session.preferences.restoreGuest(SitePreferences(id = 9L, name = "alice", safe = false, blocked = ""))
        withTimeout(2_000) {
            while (poolRequests.get() <= beforeEpoch) kotlinx.coroutines.delay(10)
        }
    }

    @Test
    fun coldDetailsFindSavedBookmarksBeforeLibraryStartupWhileOffline(): Unit = runBlocking {
        val (session, _) = newSession(fakeTransport { throw IOException("offline") })
        val site = session.site
        val post = samplePost(42L)
        val postStore = FakeBookmarkStore().apply {
            bookmarks += BookmarkEntity(site.id, post.id, 0, "saved")
        }
        val postRepo = BookmarkRepository(postStore, site, codec = object : BookmarkCodec {
            override fun encode(post: Post) = "saved"
            override fun decode(payload: String, site: Site, forRestore: Boolean) = post
        })
        val poolStore = FakePoolBookmarkStore().apply {
            items += PoolBookmarkEntity(site.id, 7L, "Saved pool", "Description", "series", 3L, null, 1L, 1L)
        }
        val postVm = PostDetailViewModel(session, post.id, localPostLookup = postRepo::findBookmark, coroutineScope = scope)
        val poolVm = PoolDetailViewModel(session, 7L, PoolBookmarkRepository(poolStore, site), coroutineScope = scope)

        withTimeout(2_000) {
            val detail = postVm.state.first { it.post != null || it.error != null }
            assertEquals(post, detail.post)
            val pool = poolVm.state.first { it.pool != null || it.error != null }.pool
            assertEquals("Saved pool", pool?.name)
            assertEquals(3L, pool?.postCount)
        }
    }

    @Test
    fun resumeJoinsTheSequentialGridBatchWithoutRestartingIt(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val (session, _) = newSession(fakeTransport { op ->
            val ids = Regex("id:([0-9,]+)").find(op)!!.groupValues[1].split(',').map(String::toLong)
            if (65L in ids) {
                calls.incrementAndGet()
                entered.complete(Unit)
                runBlocking { withTimeout(5_000) { release.await() } }
            }
            """{"ok":[${ids.joinToString { samplePostJson(it) }}]}"""
        })
        session.poolCache.put(PoolSummary(7, "Hundred", "", "series", true, 100, (1L..100L).toList()))
        val detail = PoolDetailViewModel(session, 7, coroutineScope = scope)
        withTimeout(3_000) {
            for (last in 12..60 step 12) {
                detail.state.first { it.visiblePosts.size == last }
                detail.loadMore()
            }
            entered.await()
            val resume = async(start = CoroutineStart.UNDISPATCHED) {
                detail.detailController.resolveStart(ReadingProgress(session.site, 7, 65, 64, 100, false, 1))
            }
            release.complete(Unit)
            assertEquals(65L, resume.await())
            assertEquals("grid and resume must share pages 61–72", 1, calls.get())
            assertEquals((1L..72L).toList(), detail.state.first { !it.loadingMore }.visiblePosts.map(Post::id))
        }
    }
    @Test
    fun reenteringDetailRelocatesTheSavedPostOnlyOnTheNextVisit(): Unit = runBlocking {
        var remote = (1L..100L).toList()
        val (session, _) = newSession(fakeTransport { op ->
            if ("\"pool\"" in op) """{"ok":${samplePoolJson(7, remote)}}"""
            else {
                val ids = Regex("id:([0-9,]+)").find(op)!!.groupValues[1].split(',')
                """{"ok":[${ids.joinToString { samplePostJson(it.toLong()) }}]}"""
            }
        })
        val store = FakePoolBookmarkStore().apply {
            items += PoolBookmarkEntity(session.site.id, 7, "Saved", "", "series", 100, null, 1, 1)
        }
        val bookmarks = PoolBookmarkRepository(store, session.site)
        val mark = ReadingProgress(session.site, 7, 65, 64, 100, false, 1)
        suspend fun visit(): PoolDetailController {
            val vm = PoolDetailViewModel(session, 7, bookmarks, scope)
            withTimeout(3_000) { vm.state.first { it.visiblePosts.size == 12 } }
            return vm.detailController
        }
        val first = visit()
        remote = remote.toMutableList().apply { add(67, removeAt(64)) }
        assertEquals(65L, first.resolveStart(mark))
        assertEquals(64, first.state.value.decision?.decisionFor(65)?.page?.slot)
        first.close()
        val next = visit()
        assertEquals(65L, next.resolveStart(mark))
        assertEquals(67, next.state.value.decision?.decisionFor(65)?.page?.slot)
    }
    @Test
    fun closingDetailDoesNotCancelReaderWaitingOnSameBatch(): Unit = runBlocking {
        val batch65Started = CompletableDeferred<Unit>()
        val batch65Release = CompletableDeferred<Unit>()
        val batch65Calls = AtomicInteger(0)
        val ids = (1L..100L).toList()
        val (session, _) = newSession(fakeTransport { op ->
            when {
                "\"pool\"" in op -> """{"ok":${samplePoolJson(7, ids)}}"""
                "id:61,62,63,64,65,66,67,68,69,70,71,72" in op -> {
                    batch65Calls.incrementAndGet()
                    batch65Started.complete(Unit)
                    runBlocking { withTimeout(5_000) { batch65Release.await() } }
                    val posts = (61L..72L).joinToString { samplePostJson(it) }
                    """{"ok":[$posts]}"""
                }
                else -> {
                    val query = Regex("id:[0-9,]+").find(op)!!.value
                    val posts = query.removePrefix("id:").split(',').joinToString { samplePostJson(it.toLong()) }
                    """{"ok":[$posts]}"""
                }
            }
        })
        session.poolCache.put(PoolSummary(7, "Hundred", "", "series", true, 100, ids))
        val vm = PoolDetailViewModel(session, 7, coroutineScope = scope)
        val progress = ReadingProgress(session.site, 7, 65, 64, 100, false, 1)

        withTimeout(3_000) {
            vm.state.first { it.visiblePosts.size == 12 }
            val detailJob = async(Dispatchers.Default) {
                vm.detailController.resolveStart(progress)
            }
            batch65Started.await()
            val readerJob = async(start = CoroutineStart.UNDISPATCHED) {
                session.poolCoordinator.loadPosts((61L..72L).toList(), poolId = 7L)
            }
            assertEquals(1, batch65Calls.get())

            vm.detailController.close()
            batch65Release.complete(Unit)

            assertNull(detailJob.await())
            val readerResult = readerJob.await()
            assertNull(readerResult.error)
            assertEquals(65L, readerResult.postsById[65L]?.id)
            assertEquals(1, batch65Calls.get())
        }
    }

    @Test
    fun browseBookmarkAndRestoredRoutesAgreeOnReadableTarget(): Unit = runBlocking {
        val ids = (1L..100L).toList()
        val progress = ReadingProgress(Site.E621, 7, 65, 64, 100, false, 1)
        val transport = fakeTransport { op ->
            if ("\"pool\"" in op) {
                """{"ok":${samplePoolJson(7, ids)}}"""
            } else {
                val query = Regex("id:[0-9,]+").find(op)!!.value
                val posts = query.removePrefix("id:").split(',').joinToString { raw ->
                    val id = raw.toLong()
                    val rating = if (id == 65L) "e" else "s"
                    """{"id":$id,"preview":"","sample":"","original":"https://example.com/o$id.jpg","video":"","ext":"jpg","width":800,"height":600,"rating":"$rating","score":1,"favorites":0,"artists":[],"tags":[],"description":"","favorited":false}"""
                }
                """{"ok":[$posts]}"""
            }
        }
        val poolSummary = PoolSummary(7, "Hundred", "", "series", true, 100, ids)

        // 1. Browse route (hot poolCache)
        val (browseSession, _) = newSession(transport)
        browseSession.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        browseSession.poolCache.put(poolSummary)
        val browseVm = PoolDetailViewModel(browseSession, 7, coroutineScope = scope)
        browseVm.state.first { it.visiblePosts.size == 12 }
        val browseTarget = browseVm.detailController.resolveStart(progress)

        // 2. Bookmark route (summary-only bookmark)
        val (bookmarkSession, _) = newSession(transport)
        bookmarkSession.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        val store = FakePoolBookmarkStore().apply {
            items += PoolBookmarkEntity(Site.E621.id, 7, "Saved", "", "series", 100, null, 1, 1)
        }
        val bookmarkVm = PoolDetailViewModel(bookmarkSession, 7, PoolBookmarkRepository(store, Site.E621), coroutineScope = scope)
        bookmarkVm.state.first { it.visiblePosts.size == 12 }
        val bookmarkTarget = bookmarkVm.detailController.resolveStart(progress)

        // 3. Restored cold route (empty poolCache, no bookmark summary)
        val (restoredSession, _) = newSession(transport)
        restoredSession.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        val restoredVm = PoolDetailViewModel(restoredSession, 7, coroutineScope = scope)
        restoredVm.state.first { it.visiblePosts.size == 12 }
        val restoredTarget = restoredVm.detailController.resolveStart(progress)

        // 4. Pool Bookmark quick-read resolver
        val quickReadTarget = net.exyz.app.ui.pools.resolvePoolBookmarkStart(
            pool = poolSummary,
            downloads = emptyList(),
            progress = progress,
            PoolReadingPolicy(true, net.exyz.app.model.Blacklist("")),
        ) { batch ->
            PoolBatchFetchResult(batch.associateWith { id ->
                samplePost(id).copy(rating = if (id == 65L) "e" else "s")
            })
        }?.startPostId

        // Saved page 65 is filtered under safe mode -> all routes land on page 66.
        assertEquals(66L, browseTarget)
        assertEquals(browseTarget, bookmarkTarget)
        assertEquals(browseTarget, restoredTarget)
        assertEquals(browseTarget, quickReadTarget)
    }

    @Test
    fun detailResumeSharesTheDistantBatchAndLeavesGridHolesForLoadMore(): Unit = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val ids = (1L..100L).toList()
        val (session, _) = newSession(fakeTransport { op ->
            if ("\"pool\"" in op) {
                """{"ok":${samplePoolJson(7, ids)}}"""
            } else {
                val query = Regex("id:[0-9,]+").find(op)!!.value
                requests += query
                val posts = query.removePrefix("id:").split(',').reversed().joinToString { samplePostJson(it.toLong()) }
                """{"ok":[$posts]}"""
            }
        })
        val store = FakePoolBookmarkStore().apply {
            items += PoolBookmarkEntity(session.site.id, 7, "Saved pool", "", "series", 100, null, 1, 1)
        }
        val vm = PoolDetailViewModel(session, 7, PoolBookmarkRepository(store, session.site), coroutineScope = scope)
        withTimeout(3000) {
            val grid = vm.state.first { it.visiblePosts.isNotEmpty() }
            assertEquals((1L..12L).toList(), grid.visiblePosts.map(Post::id))
            val progress = ReadingProgress(session.site, 7, 65, 64, 100, false, 1)
            assertEquals(65L, vm.detailController.resolveStart(progress))
            assertEquals(listOf("id:1,2,3,4,5,6,7,8,9,10,11,12", "id:61,62,63,64,65,66,67,68,69,70,71,72"), requests)
            assertEquals(65L, session.postCache.get(65)?.id)
            val targeted = vm.state.first { it.visiblePosts.any { post -> post.id == 65L } }
            assertEquals((1L..12L) + (61L..72L), targeted.visiblePosts.map(Post::id))
            for (last in listOf(24L, 36L, 48L, 60L, 84L)) {
                vm.loadMore()
                vm.state.first { it.visiblePosts.any { post -> post.id == last } }
            }
            assertEquals("id:13,14,15,16,17,18,19,20,21,22,23,24", requests[2])
            assertEquals((1L..84L).toList(), vm.state.value.visiblePosts.map(Post::id))
            assertEquals(7, requests.size)
        }
    }

    @Test
    fun coldPoolKeepsSavedSummaryThroughIncompleteOrderAndRetries(): Unit = runBlocking {
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val (session, _) = newSession(fakeTransport { op ->
            when {
                "\"search\"" in op -> """{"ok":[${samplePostJson(1)}]}"""
                calls.incrementAndGet() == 1 -> {
                    runBlocking { withTimeout(5000) { release.await() } }
                    """{"ok":{"id":7,"name":"Incomplete","post_count":100,"post_ids":[]}}"""
                }
                else -> """{"ok":${samplePoolJson(7, (1L..100L).toList())}}"""
            }
        })
        val store = FakePoolBookmarkStore().apply {
            items += PoolBookmarkEntity(session.site.id, 7, "Saved pool", "", "series", 100, null, 1, 1)
        }
        val vm = PoolDetailViewModel(session, 7, PoolBookmarkRepository(store, session.site), coroutineScope = scope)
        withTimeout(3000) {
            val saved = vm.state.first { it.pool != null && it.loading }
            assertEquals("Saved pool", saved.pool?.name)
            assertEquals(100L, saved.pool?.postCount)
            assertTrue(saved.pool!!.summaryOnly)
            assertFalse(saved.pool.orderKnown)
            assertFalse(saved.poolEmpty)
            release.complete(Unit)
            val unresolved = vm.state.first { !it.loading }
            assertFalse(unresolved.poolEmpty)
            assertEquals("Saved pool", unresolved.pool?.name)
            assertNotNull(unresolved.error)
            vm.retry()
            val ready = vm.state.first { it.visiblePosts.isNotEmpty() }
            assertEquals((1L..100L).toList(), ready.pool?.postIds)
            assertNull(ready.error)
        }
    }

    @Test
    fun poolDetailViewModelUsesHotCacheAndFallsBackToColdIdReloadWithRetry(): Unit = runBlocking {
        val poolCalls = AtomicInteger(0)
        val (session, _) = newSession(fakeTransport { op ->
            when {
                op.contains("\"pool\"") -> {
                    val call = poolCalls.incrementAndGet()
                    if (call == 1) throw IOException("offline")
                    """{"ok":${samplePoolJson(55L, listOf(201L))}}"""
                }
                op.contains("\"search\"") -> """{"ok":[${samplePostJson(201L, favorited = false)}]}"""
                else -> """{"ok":[]}"""
            }
        })

        // Hot-cache hit skips remote pool summary call
        val hotPool = PoolSummary(50L, "Hot", "", "series", true, 1, listOf(201L))
        session.poolCache.put(hotPool)
        val hotVm = PoolDetailViewModel(siteSession = session, poolId = 50L, coroutineScope = scope)
        withTimeout(2_000) { hotVm.state.first { it.loadedPosts.isNotEmpty() } }
        assertEquals(0, poolCalls.get())
        assertEquals(50L, hotVm.state.value.pool?.id)

        // Reactive favorite override overlay on PoolDetailViewModel
        session.setFavoriteOverride(201L, true)
        withTimeout(2_000) { hotVm.state.first { it.loadedPosts.firstOrNull()?.favorited == true } }

        // Cold ID reload fails once, then retry succeeds
        val coldVm = PoolDetailViewModel(siteSession = session, poolId = 55L, coroutineScope = scope)
        withTimeout(2_000) { coldVm.state.first { it.error != null } }
        assertNull(coldVm.state.value.pool)
        coldVm.retry()
        withTimeout(2_000) { coldVm.state.first { it.pool?.id == 55L } }
        assertNotNull(coldVm.state.value.pool)
    }

    @Test
    fun postDetailViewModelHydratesFromHotCacheLocalLookupAndColdReloadWithRetry(): Unit = runBlocking {
        val postCalls = AtomicInteger(0)
        val (session, _) = newSession(fakeTransport { op ->
            when {
                op.contains("\"post\"") -> {
                    val call = postCalls.incrementAndGet()
                    if (call == 1) throw IOException("network error")
                    """{"ok":${samplePostJson(303L, favorited = false)}}"""
                }
                op.contains("\"notes\"") -> """{"ok":[]}"""
                op.contains("\"tag_counts\"") -> """{"ok":{}}"""
                else -> """{"ok":[]}"""
            }
        })
        val native = NativeClient(transport = fakeTransport { """{"ok":[]}""" })
        val commentGateway = CommentGateway(Site.E621, native)

        // Hot-cache hit renders immediately with 0 post network calls
        session.postCache.put(samplePost(301L, favorited = false))
        val hotVm = PostDetailViewModel(
            siteSession = session,
            postId = 301L,
            commentGateway = commentGateway,
            coroutineScope = scope,
        )
        assertEquals(301L, hotVm.state.value.post?.id)
        assertEquals(0, postCalls.get())

        // Reactive favorite override updates PostDetailViewModel immediately
        session.setFavoriteOverride(301L, true)
        withTimeout(2_000) { hotVm.state.first { it.post?.favorited == true } }

        // Local lookup hit avoids network call
        val localVm = PostDetailViewModel(
            siteSession = session,
            postId = 302L,
            localPostLookup = { id -> if (id == 302L) samplePost(302L) else null },
            coroutineScope = scope,
        )
        withTimeout(2_000) { localVm.state.first { it.post?.id == 302L } }
        assertEquals(0, postCalls.get())

        // Cold ID reload fails once, then retry succeeds
        val coldVm = PostDetailViewModel(
            siteSession = session,
            postId = 303L,
            coroutineScope = scope,
        )
        withTimeout(2_000) { coldVm.state.first { it.error != null } }
        assertNull(coldVm.state.value.post)
        coldVm.retry()
        withTimeout(2_000) { coldVm.state.first { it.post?.id == 303L } }
        assertEquals(303L, coldVm.state.value.post?.id)
    }

    @Test
    fun postDetailClearsDraftOnAccountSwitchEvenWhenReturningToSameMember(): Unit = runBlocking {
        val transport = fakeTransport { op ->
            when {
                op.contains("\"post\"") -> """{"ok":${samplePostJson(401)}}"""
                op.contains("\"comments\"") -> """{"ok":[]}"""
                else -> """{"ok":{}}"""
            }
        }
        val (session, _) = newSession(transport)
        val first = Credentials("first", "key")
        session.switchAccount(first)
        session.preferences.restoreGuest(SitePreferences())
        session.postCache.put(samplePost(401))
        val vm = PostDetailViewModel(
            siteSession = session,
            postId = 401,
            commentGateway = CommentGateway(Site.E621, NativeClient(transport)),
            coroutineScope = scope,
        )
        val thread = checkNotNull(vm.comments)
        thread.updateDraft("Member draft")
        assertEquals("Member draft", thread.state.value.draft)
        session.switchAccount(Credentials("second", "other"))
        assertEquals("", thread.state.value.draft)
        session.switchAccount(first)
        assertEquals(0L, thread.state.value.postId)
        assertEquals("", thread.state.value.draft)
    }

    @Test
    fun postDetailViewModelLoadsCommentsAndNotes(): Unit = runBlocking {
        val (session, _) = newSession(fakeTransport { op ->
            when {
                op.contains("\"notes\"") ->
                    """{"ok":[{"id":9,"post_id":401,"x":10,"y":20,"width":50,"height":30,"is_active":true,"body":"Hello","creator_name":"alice"}]}"""
                op.contains("\"tag_counts\"") -> """{"ok":{"tag_401":12}}"""
                else -> """{"ok":[]}"""
            }
        })
        val commentNative = NativeClient(transport = fakeTransport { op ->
            if (op.contains("\"comments\"")) {
                """{"ok":[{"id":77,"post_id":401,"creator_id":5,"creator_name":"bob","body":"Nice!","score":3,"created_at":"2026-01-01","is_hidden":false}]}"""
            } else {
                """{"ok":[]}"""
            }
        })
        val commentGateway = CommentGateway(Site.E621, commentNative)

        session.postCache.put(samplePost(401L, favorited = false).copy(hasNotes = true))
        val vm = PostDetailViewModel(
            siteSession = session,
            postId = 401L,
            commentGateway = commentGateway,
            coroutineScope = scope,
        )

        withTimeout(2_000) { vm.state.first { it.notes.isNotEmpty() } }
        assertEquals("Hello", vm.state.value.notes.first().body)

        withTimeout(2_000) { checkNotNull(vm.comments).state.first { it.comments.isNotEmpty() } }
        assertEquals("Nice!", checkNotNull(vm.comments).state.value.comments.first().body)
    }
}
