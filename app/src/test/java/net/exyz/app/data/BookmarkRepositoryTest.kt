package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkFolderNameError
import net.exyz.app.model.BookmarkFolderResult
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkRepositoryTest {
    private object TestCodec : BookmarkCodec {
        override fun encode(post: Post): String = post.id.toString()
        override fun decode(payload: String, site: Site): Post? =
            payload.toLongOrNull()?.let { testPost(it, site) }
    }

    private class FakeBookmarkStore : BookmarkStore {
        val bookmarkRows = linkedMapOf<Pair<String, Long>, BookmarkEntity>()
        val folderRows = linkedMapOf<Pair<String, String>, BookmarkFolderEntity>()
        var moveCalls = 0
        var replaceLibraryCalls = 0

        override suspend fun loadBookmarks(site: String): List<BookmarkEntity> =
            bookmarkRows.values.filter { it.site == site }.sortedBy { it.position }

        override suspend fun replaceBookmarks(site: String, items: List<BookmarkEntity>) {
            require(items.all { it.site == site })
            bookmarkRows.keys.removeAll { it.first == site }
            items.forEach { bookmarkRows[it.site to it.postId] = it }
        }

        override suspend fun prepend(item: BookmarkEntity) {
            val position = loadBookmarks(item.site).firstOrNull()?.position?.minus(1) ?: 0
            bookmarkRows.putIfAbsent(item.site to item.postId, item.copy(position = position))
        }

        override suspend fun deleteBookmark(site: String, postId: Long) {
            bookmarkRows.remove(site to postId)
        }

        override suspend fun updatePayload(site: String, postId: Long, payload: String) {
            val key = site to postId
            val row = bookmarkRows[key] ?: return
            bookmarkRows[key] = row.copy(payload = payload)
        }

        override suspend fun loadFolders(site: String): List<BookmarkFolderEntity> =
            folderRows.values.filter { it.site == site }
                .sortedWith(compareBy<BookmarkFolderEntity> { it.createdAt }.thenBy { it.folderId })

        override suspend fun insertFolder(item: BookmarkFolderEntity) {
            folderRows[item.site to item.folderId] = item
        }

        override suspend fun renameFolder(site: String, folderId: String, name: String): Boolean {
            val key = site to folderId
            val existing = folderRows[key] ?: return false
            folderRows[key] = existing.copy(name = name)
            return true
        }

        override suspend fun deleteFolder(site: String, folderId: String): Boolean {
            val existed = folderRows.remove(site to folderId) != null
            for ((key, row) in bookmarkRows.toList()) {
                if (key.first == site && row.folderId == folderId) {
                    bookmarkRows[key] = row.copy(folderId = null)
                }
            }
            return existed
        }

        override suspend fun moveBookmarks(site: String, postIds: Set<Long>, folderId: String?): Int {
            moveCalls++
            var moved = 0
            for ((key, row) in bookmarkRows.toList()) {
                if (key.first == site && row.postId in postIds) {
                    bookmarkRows[key] = row.copy(folderId = folderId)
                    moved++
                }
            }
            return moved
        }

        override suspend fun replaceLibrary(
            site: String,
            folders: List<BookmarkFolderEntity>,
            bookmarks: List<BookmarkEntity>,
        ) {
            replaceLibraryCalls++
            require(folders.all { it.site == site })
            require(bookmarks.all { it.site == site })
            folderRows.keys.removeAll { it.first == site }
            folders.forEach { folderRows[it.site to it.folderId] = it }
            bookmarkRows.keys.removeAll { it.first == site }
            bookmarks.forEach { bookmarkRows[it.site to it.postId] = it }
        }
    }

    private fun repository(
        store: BookmarkStore,
        site: Site = Site.E621,
        now: () -> Long = System::currentTimeMillis,
        id: () -> String = { "folder-${nextId++}" },
    ) = BookmarkRepository(store, site, TestCodec, now = now, newFolderId = id)

    @Test
    fun folderNamesAreTrimmedNonEmptyAndCaseInsensitivelyUniquePerSite() = runBlocking {
        val store = FakeBookmarkStore()
        var tick = 10L
        var nextId = 0
        val e621 = repository(store, Site.E621, now = { tick++ }, id = { "e621-${nextId++}" })
        val blep = repository(store, Site.BLEP, now = { tick++ }, id = { "blep-${nextId++}" })

        val created = e621.createFolder("  Favorites  ") as BookmarkFolderResult.Created
        assertEquals("Favorites", created.folder.name)
        assertEquals(Site.E621, created.folder.site)
        assertEquals("e621-0", created.folder.folderId)
        assertEquals(10L, created.folder.createdAt)
        assertEquals(listOf(created.folder), e621.folders.value)

        assertEquals(
            BookmarkFolderResult.InvalidName(BookmarkFolderNameError.BLANK),
            e621.createFolder("   "),
        )
        assertEquals(
            BookmarkFolderResult.InvalidName(BookmarkFolderNameError.DUPLICATE),
            e621.createFolder("favorites"),
        )
        val other = e621.createFolder("Other") as BookmarkFolderResult.Created
        assertEquals("Other", other.folder.name)

        assertEquals(
            BookmarkFolderResult.InvalidName(BookmarkFolderNameError.DUPLICATE),
            e621.renameFolder(created.folder.folderId, " OTHER "),
        )
        assertEquals(
            BookmarkFolderResult.InvalidName(BookmarkFolderNameError.BLANK),
            e621.renameFolder(created.folder.folderId, " "),
        )
        assertEquals(
            BookmarkFolderResult.NotFound,
            e621.renameFolder("missing", "Anything"),
        )
        val caseChange = e621.renameFolder(created.folder.folderId, "  FAVORITES ")
        assertEquals("FAVORITES", (caseChange as BookmarkFolderResult.Renamed).folder.name)

        val blepCreated = blep.createFolder("Favorites") as BookmarkFolderResult.Created
        assertEquals(Site.BLEP, blepCreated.folder.site)
        assertEquals(listOf("blep-2"), blep.folders.value.map { it.folderId })
        assertEquals(listOf("FAVORITES", "Other"), e621.folders.value.map { it.name })

        val reloaded = repository(store, Site.E621)
        reloaded.load()
        assertEquals(listOf("FAVORITES", "Other"), reloaded.folders.value.map { it.name })
    }

    @Test
    fun deletingFolderReturnsItsBookmarksToUncategorizedWithoutDeletingThem() = runBlocking {
        val store = FakeBookmarkStore()
        var nextId = 0
        val repo = repository(store, id = { "f${nextId++}" })
        val alpha = (repo.createFolder("Alpha") as BookmarkFolderResult.Created).folder
        val beta = (repo.createFolder("Beta") as BookmarkFolderResult.Created).folder

        assertTrue(repo.bookmarkInFolder(testPost(1), alpha.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(2), alpha.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(3), beta.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(4), null))

        assertTrue(repo.deleteFolder(alpha.folderId))
        assertFalse(repo.deleteFolder(alpha.folderId))

        val snapshot = repo.readSnapshot()
        assertEquals(listOf(beta), snapshot.folders)
        assertEquals(listOf(4L, 3L, 2L, 1L), snapshot.bookmarks.map { it.post.id })
        assertNull(snapshot.bookmarks.first { it.post.id == 1L }.folderId)
        assertNull(snapshot.bookmarks.first { it.post.id == 2L }.folderId)
        assertEquals(beta.folderId, snapshot.bookmarks.first { it.post.id == 3L }.folderId)
        assertNull(snapshot.bookmarks.first { it.post.id == 4L }.folderId)
        assertEquals(4, store.bookmarkRows.size)

        val staleRepo = repository(store, id = { "f${nextId++}" })
        staleRepo.deleteFolder(beta.folderId)
        assertEquals(emptyList<BookmarkFolder>(), staleRepo.folders.value)
        assertEquals(setOf(1L, 2L, 3L, 4L), staleRepo.readSnapshot().bookmarks.map { it.post.id }.toSet())
        assertTrue(staleRepo.readSnapshot().bookmarks.all { it.folderId == null })
    }

    @Test
    fun singleAndBatchMovesAreAtomicAndSiteIsolated() = runBlocking {
        val store = FakeBookmarkStore()
        var nextId = 0
        val e621 = repository(store, Site.E621, id = { "e621-f${nextId++}" })
        val blep = repository(store, Site.BLEP, id = { "blep-f${nextId++}" })
        val alpha = (e621.createFolder("Alpha") as BookmarkFolderResult.Created).folder
        val beta = (e621.createFolder("Beta") as BookmarkFolderResult.Created).folder
        val blepFolder = (blep.createFolder("Blep folder") as BookmarkFolderResult.Created).folder

        for (id in 1L..4L) {
            assertTrue(e621.bookmarkInFolder(testPost(id), null))
        }
        assertTrue(blep.bookmarkInFolder(testPost(10, Site.BLEP), blepFolder.folderId))

        assertTrue(e621.moveBookmark(1, alpha.folderId))
        assertEquals(alpha.folderId, e621.folderByPostId.value[1L])
        assertTrue(e621.moveBookmark(1, null))
        assertNull(e621.folderByPostId.value[1L])
        assertFalse(e621.moveBookmark(99, alpha.folderId))
        assertFalse(e621.moveBookmark(1, "missing"))
        assertEquals(alpha.folderId, e621.moveBookmark(1, alpha.folderId).let { e621.folderByPostId.value[1L] })

        val callsBefore = store.moveCalls
        assertEquals(3, e621.moveBookmarks(setOf(1L, 2L, 3L), beta.folderId))
        assertEquals(callsBefore + 1, store.moveCalls)
        assertEquals(beta.folderId, e621.folderByPostId.value[3L])

        assertEquals(1, e621.moveBookmarks(setOf(2L, 99L), null))
        assertEquals(callsBefore + 2, store.moveCalls)
        assertNull(e621.folderByPostId.value[2L])
        assertEquals(beta.folderId, e621.folderByPostId.value[3L])

        val callsBeforeInvalid = store.moveCalls
        assertEquals(0, e621.moveBookmarks(setOf(1L, 3L), blepFolder.folderId))
        assertEquals(0, e621.moveBookmarks(emptySet(), alpha.folderId))
        assertEquals(callsBeforeInvalid, store.moveCalls)
        assertEquals(beta.folderId, e621.folderByPostId.value[3L])

        assertEquals(blepFolder.folderId, blep.folderByPostId.value[10L])
        val e621Snapshot = e621.readSnapshot()
        assertEquals(setOf(1L, 2L, 3L, 4L), e621Snapshot.bookmarks.map { it.post.id }.toSet())
        assertEquals(
            mapOf(1L to beta.folderId, 2L to null, 3L to beta.folderId, 4L to null),
            e621Snapshot.bookmarks.associate { it.post.id to it.folderId },
        )
        assertEquals(listOf(blepFolder), blep.readSnapshot().folders)
    }

    @Test
    fun bookmarkInFolderAddsNewBookmarksAssignsExistingAndRejectsOtherSite() = runBlocking {
        val store = FakeBookmarkStore()
        var nextId = 0
        val repo = repository(store, id = { "f${nextId++}" })
        val alpha = (repo.createFolder("Alpha") as BookmarkFolderResult.Created).folder

        assertTrue(repo.bookmarkInFolder(testPost(1), alpha.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(2), alpha.folderId))

        var snapshot = repo.readSnapshot()
        assertEquals(listOf(2L, 1L), snapshot.bookmarks.map { it.post.id })
        assertTrue(snapshot.bookmarks.all { it.folderId == alpha.folderId })
        assertEquals(mapOf(2L to alpha.folderId, 1L to alpha.folderId), repo.folderByPostId.value)

        assertFalse(repo.bookmarkInFolder(testPost(3), "missing"))
        assertFalse(repo.bookmarkInFolder(testPost(4, Site.BLEP), alpha.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(3), null))
        assertTrue(3L in repo.folderByPostId.value)
        assertNull(repo.folderByPostId.value[3L])

        assertTrue(repo.moveBookmark(1, null))
        snapshot = repo.readSnapshot()
        assertNull(snapshot.bookmarks.first { it.post.id == 1L }.folderId)
        assertEquals(alpha.folderId, snapshot.bookmarks.first { it.post.id == 2L }.folderId)
        assertNull(snapshot.bookmarks.first { it.post.id == 3L }.folderId)
    }

    @Test
    fun quickBookmarkingPreservesOtherAssignmentsAndReaddingStartsUncategorized() = runBlocking {
        val store = FakeBookmarkStore()
        var nextId = 0
        val repo = repository(store, id = { "f${nextId++}" })
        val alpha = (repo.createFolder("Alpha") as BookmarkFolderResult.Created).folder
        assertTrue(repo.bookmarkInFolder(testPost(1), alpha.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(2), alpha.folderId))

        repo.setBookmarked(testPost(1), false)
        repo.setBookmarked(testPost(1), true)
        repo.setBookmarked(testPost(3), true)
        val snapshot = repo.readSnapshot()

        assertEquals(listOf(3L, 1L, 2L), snapshot.bookmarks.map { it.post.id })
        assertEquals(alpha.folderId, snapshot.bookmarks.first { it.post.id == 2L }.folderId)
        assertNull(snapshot.bookmarks.first { it.post.id == 1L }.folderId)
        assertNull(snapshot.bookmarks.first { it.post.id == 3L }.folderId)
        assertEquals(listOf(alpha), snapshot.folders)
    }

    @Test
    fun snapshotsRoundTripReplaceAndMergeWithSameNameFolderRules() = runBlocking {
        val store = FakeBookmarkStore()
        var nextId = 0
        var tick = 100L
        val repo = repository(store, Site.E621, now = { tick++ }, id = { "local-${nextId++}" })
        val blep = repository(store, Site.BLEP, now = { tick++ }, id = { "blep-${nextId++}" })
        val work = (repo.createFolder("Work") as BookmarkFolderResult.Created).folder
        val localOnly = (repo.createFolder("LocalOnly") as BookmarkFolderResult.Created).folder
        val blepFolder = (blep.createFolder("Blep") as BookmarkFolderResult.Created).folder
        assertTrue(repo.bookmarkInFolder(testPost(5), work.folderId))
        assertTrue(repo.bookmarkInFolder(testPost(6), null))
        assertTrue(repo.bookmarkInFolder(testPost(10), localOnly.folderId))
        assertTrue(blep.bookmarkInFolder(testPost(50, Site.BLEP), blepFolder.folderId))

        val local = repo.readSnapshot()
        assertEquals(BookmarkLibrarySnapshot(Site.E621, listOf(work, localOnly), local.bookmarks), local)
        assertEquals(listOf(10L, 6L, 5L), local.bookmarks.map { it.post.id })
        assertEquals(
            mapOf(10L to localOnly.folderId, 6L to null, 5L to work.folderId),
            local.bookmarks.associate { it.post.id to it.folderId },
        )

        val remoteWork = BookmarkFolder(Site.E621, "remote-work", "work", 400)
        val remoteExtra = BookmarkFolder(Site.E621, "remote-extra", "RemoteOnly", 401)
        val incoming = BookmarkLibrarySnapshot(
            Site.E621,
            folders = listOf(remoteWork, remoteExtra),
            bookmarks = listOf(
                PostBookmark(testPost(5), remoteExtra.folderId),
                PostBookmark(testPost(6), remoteExtra.folderId),
                PostBookmark(testPost(7), remoteWork.folderId),
                PostBookmark(testPost(8), remoteExtra.folderId),
                PostBookmark(testPost(9), null),
            ),
        )
        repo.mergeSnapshot(incoming)

        val merged = repo.readSnapshot()
        assertEquals(listOf("Work", "LocalOnly", "RemoteOnly"), merged.folders.map { it.name })
        assertEquals(work.folderId, merged.folders.first { it.name == "Work" }.folderId)
        assertEquals("remote-extra", merged.folders.first { it.name == "RemoteOnly" }.folderId)
        assertEquals(
            mapOf(
                5L to work.folderId,
                6L to remoteExtra.folderId,
                10L to localOnly.folderId,
                7L to work.folderId,
                8L to remoteExtra.folderId,
                9L to null,
            ),
            merged.bookmarks.associate { it.post.id to it.folderId },
        )
        assertEquals(listOf(10L, 6L, 5L, 7L, 8L, 9L), merged.bookmarks.map { it.post.id })
        assertEquals(listOf(blepFolder), blep.readSnapshot().folders)
        assertEquals(listOf(50L), blep.readSnapshot().bookmarks.map { it.post.id })

        val replacement = BookmarkLibrarySnapshot(
            Site.E621,
            folders = listOf(BookmarkFolder(Site.E621, "fresh", "Fresh", 900)),
            bookmarks = listOf(PostBookmark(testPost(21), "fresh"), PostBookmark(testPost(22), null)),
        )
        repo.replaceSnapshot(replacement)
        val replaced = repo.readSnapshot()
        assertEquals(listOf("Fresh"), replaced.folders.map { it.name })
        assertEquals(
            listOf(PostBookmark(testPost(21), "fresh"), PostBookmark(testPost(22), null)),
            replaced.bookmarks,
        )
        assertEquals(1, blep.readSnapshot().bookmarks.size)
    }

    private companion object {
        var nextId = 0

        fun testPost(id: Long, site: Site = Site.E621): Post = Post(
            id = id,
            preview = "",
            sample = "",
            original = "",
            video = "",
            ext = "png",
            width = 100,
            height = 100,
            score = 0,
            favorites = 0,
            rating = "s",
            artists = emptyList(),
            tags = emptyList(),
            description = "",
            favorited = false,
            site = site,
        )
    }
}
