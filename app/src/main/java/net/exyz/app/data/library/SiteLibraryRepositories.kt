package net.exyz.app.data

import android.content.Context
import net.exyz.app.model.Site

/** A single set of repositories per Site publishes library changes to every active screen. */
internal class SiteLibraryRepositories(
    context: Context,
    database: AppDatabase,
    site: Site,
    historyNow: () -> Long = System::currentTimeMillis,
) {
    val bookmarks = BookmarkRepository.create(context, database, site)
    val poolBookmarks = PoolBookmarkRepository(RoomPoolBookmarkStore(database.poolBookmarkDao()), site)
    val readingProgress = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), site)
    val artistSubscriptions = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(database.artistSubscriptionDao()), site)
    val browsingHistory = BrowsingHistoryRepository(RoomBrowsingHistoryStore(database.browsingHistoryDao()), site, historyNow)
}
