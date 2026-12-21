package net.exyz.app.model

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
    val key = name.lowercase(Locale.ROOT)
    if (existing.any { it.folderId != excludeFolderId && it.name.trim().lowercase(Locale.ROOT) == key }) {
        return BookmarkFolderNameValidation.Duplicate
    }
    return BookmarkFolderNameValidation.Valid(name)
}

/** Selected folder scope on the Bookmarks -> Posts view. */
internal sealed interface BookmarkFilter {
    data object All : BookmarkFilter
    data object Uncategorized : BookmarkFilter
    data class Folder(val folderId: String) : BookmarkFilter
}

internal fun List<Post>.filterByBookmarkFolder(
    folderByPostId: Map<Long, String?>,
    filter: BookmarkFilter,
): List<Post> = when (filter) {
    BookmarkFilter.All -> this
    BookmarkFilter.Uncategorized -> filter { folderByPostId[it.id] == null }
    is BookmarkFilter.Folder -> filter { folderByPostId[it.id] == filter.folderId }
}
