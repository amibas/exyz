package net.exyz.app.ui.navigation

import net.exyz.app.model.BookmarkFilter
import net.exyz.app.model.GalleryPage
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.state.PostVisitJournal
import net.exyz.app.ui.account.SettingsSection

/**
 * Pure-JVM navigator over a single [AppRoute] back stack.
 *
 * Works identically on a plain `MutableList<AppRoute>` in unit tests and on
 * Navigation 3's `NavBackStack<AppRoute>` in Compose.
 */
internal class AppNavigator(
    private val backStack: MutableList<AppRoute>,
    private val visits: PostVisitJournal? = null,
) {
    val current: AppRoute
        get() = backStack.lastOrNull() ?: AppRoute.Browse

    val canPop: Boolean
        get() = backStack.size > 1

    fun activeDestination(): Destination {
        for (i in backStack.lastIndex downTo 0) {
            backStack[i].topLevelDestination?.let { return it }
        }
        return Destination.Browse
    }

    private fun readingRoute(): AppRoute? = backStack.lastOrNull { !it.isReadingOverlay }

    fun activeReadingDestination(): Destination? = readingRoute()?.topLevelDestination

    fun activeSearchEntryId(): String? = (readingRoute() as? AppRoute.Search)?.entryId

    fun isSearchEntryActive(entryId: String): Boolean = activeSearchEntryId() == entryId

    fun activeSearchQuery(): String {
        for (i in backStack.lastIndex downTo 0) {
            val route = backStack[i]
            if (route is AppRoute.Search) return route.query
        }
        return ""
    }

    fun openDestination(target: Destination) {
        if (target == Destination.Search && backStack.size == 2 && backStack[0] == AppRoute.Browse &&
            (current as? AppRoute.Search)?.isBlank == true
        ) return
        val route = target.toTopLevelRoute()
        if (route == AppRoute.Browse) {
            if (backStack.size == 1 && backStack[0] == AppRoute.Browse) return
            backStack.clear()
            backStack.add(AppRoute.Browse)
        } else {
            if (backStack.size == 2 && backStack[0] == AppRoute.Browse && backStack[1] == route) return
            backStack.clear()
            backStack.add(AppRoute.Browse)
            backStack.add(route)
        }
    }

    /** A tag starts a fresh Search above its origin. A refinement keeps the current entry. */
    fun openSearch(
        rawQuery: String,
        filters: Map<String, String> = (current as? AppRoute.Search)?.filters.orEmpty(),
    ): AppRoute.Search {
        val query = normalizeSearchQuery(rawQuery)
        val top = current as? AppRoute.Search
        if (top != null && normalizeSearchQuery(top.query) == query) {
            if (top.query == query && top.filters == filters) return top
            return top.copy(query = query, filters = filters).also { backStack[backStack.lastIndex] = it }
        }
        val next = if (top == null) AppRoute.Search(query, filters) else {
            AppRoute.Search(query, filters, sort = top.sort, rankingPeriod = top.rankingPeriod)
        }
        if (top?.isBlank == true) backStack[backStack.lastIndex] = next else backStack.add(next)
        return next
    }

    fun openPost(
        postId: Long,
        source: PostDetailSource = PostDetailSource.from(activeDestination()),
        profileTab: ProfileTab = ProfileTab.UPLOADS,
        bookmarkFilter: BookmarkFilter? = null,
        sequenceId: String? = null,
        subscriptionScope: SubscriptionScope? = null,
    ) {
        if (current.visiblePostId() == postId) return
        val profileEntryId = if (source == PostDetailSource.PROFILE) (current as? AppRoute.UserProfile)?.entryId else null
        val next = AppRoute.PostDetail(
            postId, source, profileEntryId, profileTab,
            bookmarkFilter = bookmarkFilter, sequenceId = sequenceId, subscriptionScope = subscriptionScope,
        )
        visits?.open(next)
        backStack.add(next)
    }

    fun hasLiveOrigin(route: AppRoute.PostDetail): Boolean = when (route.source) {
        PostDetailSource.BROWSE -> AppRoute.Browse in backStack
        PostDetailSource.POPULAR -> AppRoute.Popular in backStack
        PostDetailSource.FAVORITES -> AppRoute.Favorites in backStack
        PostDetailSource.SUBSCRIPTIONS -> AppRoute.Subscriptions in backStack
        PostDetailSource.BOOKMARKS -> AppRoute.Bookmarks in backStack
        PostDetailSource.PROFILE -> route.profileEntryId?.let { id ->
            backStack.any { it is AppRoute.UserProfile && it.entryId == id }
        } == true
        PostDetailSource.SEARCH, PostDetailSource.HISTORY -> true
        PostDetailSource.DOWNLOADS, PostDetailSource.RELATED -> false
    }

    fun uploadOwner(route: AppRoute.PostDetail): Long? {
        if (route.source != PostDetailSource.PROFILE || route.profileTab != ProfileTab.UPLOADS) return null
        // A related Post inherits navigation context, but not the original uploader's identity.
        val profile = backStack.getOrNull(backStack.indexOf(route) - 1) as? AppRoute.UserProfile ?: return null
        return profile.userId.takeIf { profile.entryId == route.profileEntryId && it > 0 }
    }

    fun openRelatedPost(postId: Long) {
        val origin = current as? AppRoute.PostDetail ?: return openPost(postId)
        if (origin.postId == postId) return
        for (index in backStack.lastIndex - 1 downTo 0) {
            val entry = backStack[index] as? AppRoute.PostDetail ?: break
            if (entry.postId == postId) {
                visits?.open(entry)
                while (backStack.lastIndex > index) backStack.removeAt(backStack.lastIndex)
                return
            }
        }
        // Only the Post opened directly from Downloads requires a local file.
        val source = if (origin.source == PostDetailSource.DOWNLOADS) PostDetailSource.RELATED else origin.source
        val next = origin.copy(postId = postId, source = source, entryId = java.util.UUID.randomUUID().toString())
        visits?.open(next)
        backStack.add(next)
    }

    fun replaceTopPost(postId: Long) {
        val top = current
        if (top is AppRoute.PostDetail) {
            if (top.postId != postId) {
                val next = top.copy(postId = postId)
                visits?.open(next)
                backStack[backStack.lastIndex] = next
            }
        } else {
            openPost(postId)
        }
    }

    fun openUserProfile(userId: Long, displayName: String? = null) {
        if (userId <= 0) return
        if ((current as? AppRoute.UserProfile)?.userId != userId) {
            backStack.add(AppRoute.UserProfile(userId, displayName))
        }
    }

    fun openPoolDetail(poolId: Long, fromBookmark: Boolean = false) {
        val next = AppRoute.PoolDetail(poolId, fromBookmark)
        if (current != next) {
            backStack.add(next)
        }
    }

    fun openPoolReader(poolId: Long, startPostId: Long, offlineOnly: Boolean = false) {
        val next = AppRoute.PoolReader(poolId, startPostId, offlineOnly)
        if (current != next) {
            backStack.add(next)
        }
    }

    fun openSettings(section: SettingsSection) {
        val next = AppRoute.Settings(section)
        if (current != next) {
            backStack.add(next)
        }
    }

    fun openGalleryDisplaySettings(page: GalleryPage) {
        val next = AppRoute.GalleryDisplaySettings(page)
        if (current != next) {
            backStack.add(next)
        }
    }

    fun openAbout() {
        if (current != AppRoute.About) {
            backStack.add(AppRoute.About)
        }
    }

    fun openLogin() {
        if (current != AppRoute.Login) {
            backStack.add(AppRoute.Login)
        }
    }

    fun onSignedIn() {
        if (current == AppRoute.Login) {
            if (backStack.size > 1) {
                backStack.removeAt(backStack.lastIndex)
            } else {
                openDestination(Destination.Browse)
            }
        }
    }

    /** Return the one Post that needs revalidation, without opening a new Visit. */
    fun onAccountChanged(signedIn: Boolean, switched: Boolean, fromLogin: Boolean = false): AppRoute.PostDetail? {
        val returning = if (fromLogin && current == AppRoute.Login) {
            backStack.getOrNull(backStack.lastIndex - 1) as? AppRoute.PostDetail
        } else null
        if (signedIn) onSignedIn()
        if (!switched) return returning

        // Keep every Search key so its draft and submitted criteria survive removal of intervening details.
        val profile = returning?.profileEntryId?.let { id ->
            backStack.lastOrNull { it is AppRoute.UserProfile && it.entryId == id } as? AppRoute.UserProfile
        }
        val directProfilePost = profile != null && backStack.getOrNull(backStack.lastIndex - 1) == profile
        for (index in backStack.indices.reversed()) {
            val route = backStack[index]
            if (route.isReadingOverlay || route is AppRoute.UserProfile ||
                (!signedIn && route == AppRoute.Favorites)
            ) backStack.removeAt(index)
        }
        if (returning == null) return null
        // New entry keys release the previous viewer's ViewModels and saved overlays.
        val origin = profile?.let { AppRoute.UserProfile(it.userId, initialTab = returning.profileTab).also(backStack::add) }
        return returning.copy(
            entryId = java.util.UUID.randomUUID().toString(),
            profileEntryId = if (directProfilePost) origin?.entryId else null,
        ).also(backStack::add)
    }

    fun rejectLoginReturn() {
        while (current is AppRoute.PostDetail && canPop) pop()
    }

    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    fun resetForSite() {
        backStack.clear()
        backStack.add(AppRoute.Browse)
    }

}

internal fun AppRoute.visiblePostId(): Long? = (this as? AppRoute.PostDetail)?.postId

private val AppRoute.isReadingOverlay: Boolean
    get() = this is AppRoute.PostDetail || this is AppRoute.PoolDetail || this is AppRoute.PoolReader
