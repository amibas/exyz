package net.exyz.app.model

import kotlinx.serialization.Serializable
import java.util.Locale

/** A local, Site-scoped named group holding zero or more Post Bookmarks. */
data class BookmarkFolder(
    val site: Site,
    val folderId: String,
    val name: String,
    val createdAt: Long,
)

/** A local, Site-scoped Post Bookmark; a null folderId means Uncategorized. */
data class PostBookmark(
    val post: Post,
    val folderId: String? = null,
)

/** Full Site-scoped bookmark library used by Backup snapshot read/replace/merge. */
data class BookmarkLibrarySnapshot(
    val site: Site,
    val folders: List<BookmarkFolder> = emptyList(),
    val bookmarks: List<PostBookmark> = emptyList(),
)

enum class BookmarkFolderNameError { BLANK, DUPLICATE }

sealed interface BookmarkFolderResult {
    data class Created(val folder: BookmarkFolder) : BookmarkFolderResult
    data class Renamed(val folder: BookmarkFolder) : BookmarkFolderResult
    data class InvalidName(val error: BookmarkFolderNameError) : BookmarkFolderResult
    data object NotFound : BookmarkFolderResult
}

internal sealed interface BookmarkFolderNameValidation {
    data class Valid(val name: String) : BookmarkFolderNameValidation
    data object Blank : BookmarkFolderNameValidation
    data object Duplicate : BookmarkFolderNameValidation
}

internal fun validateBookmarkFolderName(
    raw: String,
    existing: Collection<BookmarkFolder>,
    excludeFolderId: String? = null,
): BookmarkFolderNameValidation {
    val name = raw.trim()
    if (name.isEmpty()) return BookmarkFolderNameValidation.Blank
    val key = bookmarkFolderNameKey(name)
    if (existing.any { it.folderId != excludeFolderId && bookmarkFolderNameKey(it.name) == key }) {
        return BookmarkFolderNameValidation.Duplicate
    }
    return BookmarkFolderNameValidation.Valid(name)
}

/** Lightweight scope shared by the Bookmarks list and details opened from it. */
@Serializable
internal sealed interface BookmarkFilter {
    @Serializable data object All : BookmarkFilter
    @Serializable data object Uncategorized : BookmarkFilter
    @Serializable data class Folder(val folderId: String) : BookmarkFilter
}

internal fun List<Post>.filterByBookmarkFolder(
    folderByPostId: Map<Long, String?>,
    filter: BookmarkFilter?,
    folders: List<BookmarkFolder>?,
): List<Post> = when (filter) {
    null -> emptyList()
    BookmarkFilter.All -> this
    BookmarkFilter.Uncategorized -> filter { it.id in folderByPostId && folderByPostId[it.id] == null }
    is BookmarkFilter.Folder -> if (folders.orEmpty().any { it.folderId == filter.folderId }) {
        filter { folderByPostId[it.id] == filter.folderId }
    } else emptyList()
}

internal val bookmarkFolderOrder = compareBy<BookmarkFolder> { it.createdAt }.thenBy { it.folderId }

internal fun bookmarkFolderNameKey(name: String): String = name.trim().lowercase(Locale.ROOT)

internal fun mergeBookmarkLibraries(
    local: BookmarkLibrarySnapshot,
    incoming: BookmarkLibrarySnapshot,
): BookmarkLibrarySnapshot {
    require(local.site == incoming.site)
    val folders = local.folders.toMutableList()
    val byId = local.folders.associateByTo(HashMap()) { it.folderId }
    val byName = local.folders.associateByTo(HashMap()) { bookmarkFolderNameKey(it.name) }
    val remap = HashMap<String, String>()
    for (folder in incoming.folders) {
        val name = folder.name.trim()
        if (name.isEmpty()) continue
        val key = bookmarkFolderNameKey(name)
        val existing = byName[key] ?: byId[folder.folderId]
        if (existing != null) {
            remap[folder.folderId] = existing.folderId
        } else {
            val added = if (name == folder.name) folder else folder.copy(name = name)
            folders += added
            byId[added.folderId] = added
            byName[key] = added
            remap[folder.folderId] = added.folderId
        }
    }

    val bookmarks = local.bookmarks.associateByTo(LinkedHashMap()) { it.post.id }
    for (bookmark in incoming.bookmarks) {
        val folderId = bookmark.folderId?.let(remap::get)
        val existing = bookmarks[bookmark.post.id]
        if (existing == null) {
            bookmarks[bookmark.post.id] = if (folderId == bookmark.folderId) bookmark else bookmark.copy(folderId = folderId)
        } else if (existing.folderId == null && folderId != null) {
            bookmarks[bookmark.post.id] = existing.copy(folderId = folderId)
        }
    }
    folders.sortWith(bookmarkFolderOrder)
    return BookmarkLibrarySnapshot(local.site, folders, bookmarks.values.toList())
}
