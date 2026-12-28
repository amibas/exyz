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

    fun openSearch(rawQuery: String) {
        val query = normalizeSearchQuery(rawQuery)
        val top = current
        when {
            top is AppRoute.Search && top.query == query -> return
            top is AppRoute.Search && top.query.isEmpty() && query.isNotEmpty() -> {
                backStack[backStack.lastIndex] = AppRoute.Search(query)
            }
            else -> backStack.add(AppRoute.Search(query))
        }
    }

    fun openPost(
        postId: Long,
        source: PostDetailSource = PostDetailSource.from(activeDestination()),
    ) {
        val next = AppRoute.PostDetail(postId, source)
        if (current != next) {
            backStack.add(next)
        }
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
        val source = (current as? AppRoute.PostDetail)?.source
            ?: PostDetailSource.from(activeDestination())
        backStack.add(AppRoute.PostDetail(postId, source))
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
        if (!switched) return
        val top = current
        val dest = activeDestination()
        if (!signedIn) {
            if (top == AppRoute.Login) return
            if (dest == Destination.Favorites) {
                openDestination(Destination.Browse)
                return
            }
            if (dest == Destination.Account &&
                (top == AppRoute.Account || top is AppRoute.Settings || top is AppRoute.GalleryDisplaySettings)
            ) {
                return
            }
            if (top is AppRoute.PostDetail || top is AppRoute.PoolDetail || top is AppRoute.PoolReader) {
                popToTopLevelRoot()
            }
            return
        }
        if (top == AppRoute.Login) {
            onSignedIn()
            return
        }
        if (top is AppRoute.PostDetail || top is AppRoute.PoolDetail || top is AppRoute.PoolReader) {
            popToTopLevelRoot()
        }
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

    private fun popToTopLevelRoot() {
        while (backStack.size > 1 && !backStack.last().isTopLevel) {
            backStack.removeAt(backStack.lastIndex)
        }
        if (backStack.isEmpty()) {
            backStack.add(AppRoute.Browse)
        }
    }
}

internal fun AppRoute.visiblePostId(): Long? = (this as? AppRoute.PostDetail)?.postId
