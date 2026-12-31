package net.exyz.app.data

import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.VideoSource
import net.exyz.app.model.bookmarkFolderNameKey
import net.exyz.app.model.validateArtistTag

internal fun encodeSiteSnapshot(site: Site, snapshot: BackupSiteSnapshot): BackupJsonObject {
    validateSiteSnapshot(site, snapshot)
    return BackupJsonObject(buildMap {
        put("bookmarkFolders", snapshot.bookmarks.folders.map { folder ->
            backupObject("folderId" to folder.folderId, "name" to folder.name, "createdAt" to folder.createdAt)
        })
        put("postBookmarks", snapshot.bookmarks.bookmarks.map { bookmark ->
            backupObject("post" to bookmark.post.toBackupJson(), "folderId" to bookmark.folderId)
        })
        put("poolBookmarks", snapshot.poolBookmarks.map { it.toBackupJson() })
        put("readingProgress", snapshot.readingProgress.map { it.toBackupJson() })
        snapshot.artistSubscriptions?.let { artists ->
            put("artistSubscriptions", artists.map { item ->
                BackupJsonObject(buildMap {
                    put("artistTag", item.artistTag)
                    put("createdAt", item.createdAt)
                    put("lastSeenPostId", item.lastSeenPostId)
                    if (item.readPostIds.isNotEmpty()) put("readPostIds", item.readPostIds.sorted())
                })
            })
        }
        snapshot.browsingHistory?.let { entries ->
            put("browsingHistory", entries.map { entry ->
                backupObject("post" to entry.post.toBackupJson(), "viewedAt" to entry.viewedAt)
            })
        }
        put("savedSearches", snapshot.savedSearches)
    })
}

internal fun decodeSiteSnapshot(site: Site, value: BackupJsonObject): BackupSiteSnapshot = BackupSiteSnapshot(
    site = site,
    bookmarks = BookmarkLibrarySnapshot(
        site = site,
        folders = value.array("bookmarkFolders").map { entry ->
            val folder = entry.asBackupObject()
            BookmarkFolder(site, folder.string("folderId"), folder.string("name"), folder.long("createdAt"))
        },
        bookmarks = value.array("postBookmarks").map { entry ->
            val bookmark = entry.asBackupObject()
            PostBookmark(bookmark.objectField("post").toPost(site), bookmark.nullableString("folderId"))
        },
    ),
    poolBookmarks = value.array("poolBookmarks").map { it.asBackupObject().toPoolBookmark(site) },
    readingProgress = value.array("readingProgress").map { it.asBackupObject().toReadingProgress(site) },
    artistSubscriptions = value.optionalArray("artistSubscriptions")?.map { entry ->
        val item = entry.asBackupObject()
        val reads = item.optionalArray("readPostIds")?.mapTo(mutableSetOf()) { it.asBackupLong() }.orEmpty()
        ArtistSubscription(site, item.string("artistTag"), item.long("createdAt"), item.nullableLong("lastSeenPostId"), reads)
    },
    browsingHistory = value.entries["browsingHistory"]?.asBackupArray()?.map { entry ->
        val item = entry.asBackupObject()
        BrowsingHistoryEntry(site, item.objectField("post").toPost(site), item.long("viewedAt"))
    },
    savedSearches = value.array("savedSearches").map { it.asBackupString() },
).also { validateSiteSnapshot(site, it) }

private fun validateSiteSnapshot(site: Site, snapshot: BackupSiteSnapshot) {
    val library = snapshot.bookmarks
    val folderIds = library.folders.mapTo(HashSet()) { it.folderId }
    if (snapshot.site != site || library.site != site ||
        folderIds.size != library.folders.size ||
        library.folders.any { it.site != site || it.folderId.isBlank() || it.name.isBlank() } ||
        library.folders.mapTo(HashSet()) { bookmarkFolderNameKey(it.name) }.size != library.folders.size ||
        library.bookmarks.any { it.post.site != site || (it.folderId != null && it.folderId !in folderIds) } ||
        library.bookmarks.mapTo(HashSet()) { it.post.id }.size != library.bookmarks.size ||
        snapshot.poolBookmarks.any { it.site != site } || snapshot.readingProgress.any { it.site != site } ||
        snapshot.artistSubscriptions.orEmpty().any { artist ->
            artist.site != site || validateArtistTag(artist.artistTag) !is ArtistTagValidation.Valid ||
                artist.readPostIds.any { it <= (artist.lastSeenPostId ?: 0L).coerceAtLeast(0L) }
        } ||
        snapshot.browsingHistory?.any { it.site != site } == true
    ) malformedBackup()
}

private fun PoolBookmark.toBackupJson() = backupObject(
    "poolId" to poolId,
    "name" to name,
    "description" to description,
    "category" to category,
    "postCount" to postCount,
    "coverUrl" to coverUrl,
    "createdAt" to createdAt,
    "updatedAt" to updatedAt,
    "coverFilterKey" to coverFilterKey,
)

private fun BackupJsonObject.toPoolBookmark(site: Site) = PoolBookmark(
    site = site,
    poolId = long("poolId"),
    name = string("name"),
    description = string("description"),
    category = string("category"),
    postCount = long("postCount"),
    coverUrl = nullableString("coverUrl"),
    createdAt = long("createdAt"),
    updatedAt = long("updatedAt"),
    coverFilterKey = nullableString("coverFilterKey"),
)

private fun ReadingProgress.toBackupJson() = backupObject(
    "poolId" to poolId,
    "lastPostId" to lastPostId,
    "lastPageIndex" to lastPageIndex,
    "totalPosts" to totalPosts,
    "completed" to completed,
    "updatedAt" to updatedAt,
)

private fun BackupJsonObject.toReadingProgress(site: Site) = ReadingProgress(
    site = site,
    poolId = long("poolId"),
    lastPostId = nullableLong("lastPostId"),
    lastPageIndex = int("lastPageIndex"),
    totalPosts = int("totalPosts"),
    completed = boolean("completed"),
    updatedAt = long("updatedAt"),
)

// Favorite status is account-scoped and refreshed by the app; the local Post snapshot is portable.
private fun Post.toBackupJson() = backupObject(
    "id" to id,
    "preview" to preview,
    "sample" to sample,
    "original" to original,
    "video" to video,
    "videoSources" to videoSources.map { source ->
        backupObject(
            "kind" to source.kind,
            "url" to source.url,
            "width" to source.width,
            "height" to source.height,
            "codec" to source.codec,
            "size" to source.size,
        )
    },
    "ext" to ext,
    "width" to width,
    "height" to height,
    "score" to score,
    "favorites" to favorites,
    "rating" to rating,
    "artists" to artists,
    "tags" to tags,
    "description" to description,
    "tagGroups" to BackupJsonObject(tagGroups),
    "uploaderId" to uploaderId,
    "uploaderName" to uploaderName,
    "poolIds" to poolIds,
    "parentId" to parentId,
    "childIds" to childIds,
    "relationshipsKnown" to relationshipsKnown,
    "hasNotes" to hasNotes,
)

private fun BackupJsonObject.toPost(site: Site) = Post(
    id = long("id"),
    preview = string("preview"),
    sample = string("sample"),
    original = string("original"),
    video = string("video"),
    videoSources = array("videoSources").map { entry ->
        val source = entry.asBackupObject()
        VideoSource(source.string("kind"), source.string("url"), source.int("width"), source.int("height"),
            source.string("codec"), source.long("size"))
    },
    ext = string("ext"),
    width = int("width"),
    height = int("height"),
    score = int("score"),
    favorites = int("favorites"),
    rating = string("rating"),
    artists = array("artists").map { it.asBackupString() },
    tags = array("tags").map { it.asBackupString() },
    description = string("description"),
    favorited = false,
    tagGroups = objectField("tagGroups").entries.mapValues { it.value.asBackupInt() },
    uploaderId = long("uploaderId"),
    uploaderName = string("uploaderName"),
    poolIds = array("poolIds").map { it.asBackupLong() },
    parentId = nullableLong("parentId"),
    childIds = array("childIds").map { it.asBackupLong() },
    relationshipsKnown = boolean("relationshipsKnown"),
    site = site,
    hasNotes = boolean("hasNotes"),
)
