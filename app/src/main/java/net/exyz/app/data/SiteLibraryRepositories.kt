package net.exyz.app.data

import android.content.Context
import net.exyz.app.model.Site

/** A single set of repositories per Site publishes library changes to every active screen. */
internal class SiteLibraryRepositories private constructor(context: Context, site: Site) {
    private val database = AppDatabase.get(context)
    val bookmarks = BookmarkRepository.forContext(context, site)
    val poolBookmarks = PoolBookmarkRepository(RoomPoolBookmarkStore(database.poolBookmarkDao()), site)
    val readingProgress = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), site)
    val artistSubscriptions = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(database.artistSubscriptionDao()), site)
    val browsingHistory = BrowsingHistoryRepository.get(context, site)

    companion object {
        private val repositories = mutableMapOf<Site, SiteLibraryRepositories>()

        fun get(context: Context, site: Site): SiteLibraryRepositories = synchronized(repositories) {
            repositories.getOrPut(site) { SiteLibraryRepositories(context.applicationContext, site) }
        }
    }
}
