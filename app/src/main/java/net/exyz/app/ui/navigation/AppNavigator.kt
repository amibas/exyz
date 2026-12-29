package net.exyz.app.ui.navigation

import net.exyz.app.model.GalleryPage
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.ui.account.SettingsSection

/**
 * Pure-JVM navigator over a single [AppRoute] back stack.
 *
 * Works identically on a plain `MutableList<AppRoute>` in unit tests and on
 * Navigation 3's `NavBackStack<AppRoute>` in Compose.
 */
internal class AppNavigator(
    private val backStack: MutableList<AppRoute>,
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

    fun activeReadingDestination(): Destination? {
        for (i in backStack.lastIndex downTo 0) {
            val route = backStack[i]
            if (route.isReadingOverlay) continue
            return route.topLevelDestination
        }
        return null
    }

    fun activeSearchEntryId(): String? {
        for (i in backStack.lastIndex downTo 0) {
            val route = backStack[i]
            if (route.isReadingOverlay) continue
            return (route as? AppRoute.Search)?.entryId
        }
        return null
    }

    fun isSearchEntryActive(entryId: String): Boolean = activeSearchEntryId() == entryId

    fun activeSearchQuery(): String {
        for (i in backStack.lastIndex downTo 0) {
            val route = backStack[i]
            if (route is AppRoute.Search) return route.query
        }
        return ""
    }

    fun openDestination(target: Destination) {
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

    fun openSearch(rawQuery: String, filters: Map<String, String> = emptyMap()) {
        val query = normalizeSearchQuery(rawQuery)
        val top = current
        when {
            top is AppRoute.Search && top.query == query && top.filters == filters -> return
            top is AppRoute.Search && top.query.isEmpty() && top.filters.isEmpty() -> {
                backStack[backStack.lastIndex] = AppRoute.Search(query, filters)
            }
            else -> backStack.add(AppRoute.Search(query, filters))
        }
    }

    fun updateSearch(entryId: String, query: String, filters: Map<String, String>) {
        val index = backStack.indexOfLast { it is AppRoute.Search && it.entryId == entryId }
        if (index < 0) return
        val current = backStack[index] as AppRoute.Search
        if (current.query != query || current.filters != filters) {
            backStack[index] = current.copy(query = query, filters = filters)
        }
    }

    fun openPost(
        postId: Long,
        source: PostDetailSource = PostDetailSource.from(activeDestination()),
        profileTab: ProfileTab = ProfileTab.UPLOADS,
    ) {
        val profileEntryId = if (source == PostDetailSource.PROFILE) (current as? AppRoute.UserProfile)?.entryId else null
        val next = AppRoute.PostDetail(postId, source, profileEntryId, profileTab)
        if (current != next) {
            backStack.add(next)
        }
    }

    fun uploadOwner(route: AppRoute.PostDetail): Long? {
        if (route.source != PostDetailSource.PROFILE || route.profileTab != ProfileTab.UPLOADS) return null
        // A related Post inherits navigation context, but not the original uploader's identity.
        val profile = backStack.getOrNull(backStack.indexOf(route) - 1) as? AppRoute.UserProfile ?: return null
        return profile.userId.takeIf { profile.entryId == route.profileEntryId && it > 0 }
    }

    fun openRelatedPost(postId: Long) {
        val trailingStart = trailingPostDetailStartIndex()
        if (trailingStart >= 0) {
            for (i in trailingStart..backStack.lastIndex) {
                val entry = backStack[i] as AppRoute.PostDetail
                if (entry.postId == postId) {
                    while (backStack.lastIndex > i) {
                        backStack.removeAt(backStack.lastIndex)
                    }
                    return
                }
            }
        }
        val origin = current as? AppRoute.PostDetail
        val source = origin?.source ?: PostDetailSource.from(activeDestination())
        backStack.add(AppRoute.PostDetail(postId, source, origin?.profileEntryId, origin?.profileTab ?: ProfileTab.UPLOADS))
    }

    fun replaceTopPost(postId: Long) {
        val top = current
        if (top is AppRoute.PostDetail) {
            if (top.postId != postId) {
                backStack[backStack.lastIndex] = top.copy(postId = postId)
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

    fun onAccountChanged(signedIn: Boolean, switched: Boolean) {
        if (!switched) {
            if (signedIn) onSignedIn()
            return
        }
        val top = current
        val dest = activeDestination()
        val communityStart = backStack.indexOfFirst {
            it is AppRoute.PostDetail || it is AppRoute.UserProfile || it is AppRoute.PoolDetail || it is AppRoute.PoolReader
        }
        if (communityStart >= 0) {
            val keepLogin = top == AppRoute.Login && !signedIn
            val root = backStack.lastOrNull { it is AppRoute.Search }
                ?: backStack.subList(0, communityStart).lastOrNull { it.isTopLevel }
                ?: AppRoute.Browse
            backStack.clear()
            backStack.add(AppRoute.Browse)
            if (root != AppRoute.Browse && (signedIn || root != AppRoute.Favorites)) backStack.add(root)
            if (keepLogin) openLogin()
            return
        }
        if (!signedIn) {
            if (top == AppRoute.Login) return
            if (dest == Destination.Favorites) openDestination(Destination.Browse)
        } else if (top == AppRoute.Login) onSignedIn()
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

    private fun trailingPostDetailStartIndex(): Int {
        var idx = backStack.lastIndex
        if (idx < 0 || backStack[idx] !is AppRoute.PostDetail) return -1
        while (idx > 0 && backStack[idx - 1] is AppRoute.PostDetail) {
            idx -= 1
        }
        return idx
    }

}

internal fun AppRoute.visiblePostId(): Long? = (this as? AppRoute.PostDetail)?.postId

private val AppRoute.isReadingOverlay: Boolean
    get() = this is AppRoute.PostDetail || this is AppRoute.PoolDetail || this is AppRoute.PoolReader
