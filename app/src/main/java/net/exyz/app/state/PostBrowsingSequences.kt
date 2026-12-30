package net.exyz.app.state

import androidx.lifecycle.ViewModel
import net.exyz.app.data.SessionLruCache
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import java.util.UUID

internal fun SiteSession.visibleList(posts: List<Post>): List<Post> {
    val prefs = preferences.state.value
    if (!prefs.filterReady || posts.isEmpty()) return emptyList()
    val safe = prefs.effectiveSafe(safeOnly.value)
    val revoked = postCache.revokedIds.value
    return posts.filter { it.site == site && it.id !in revoked &&
        it.passesContentFilter(safe, prefs.value.rules, prefs.value.blockAuthors) }
}

internal fun SiteSession.listNeighbors(posts: List<Post>, postId: Long, uploadOwner: Long? = null): Pair<Post?, Post?> {
    val prefs = preferences.state.value
    if (!prefs.filterReady) return null to null
    val safe = prefs.effectiveSafe(safeOnly.value)
    val revoked = postCache.revokedIds.value
    fun allowed(listed: Post): Post? {
        if (listed.site != site || listed.id in revoked) return null
        val post = currentPost(postCache.get(listed.id, requireSite = true) ?: listed) ?: return null
        return post.takeIf { it.passesContentFilter(safe, prefs.value.rules, prefs.value.blockAuthors, uploadOwner) }
    }
    val index = posts.indexOfFirst { it.id == postId }
    if (index < 0 || allowed(posts[index]) == null) return null to null
    return adjacent(index, posts.size) { allowed(posts[it]) }
}

private fun adjacent(index: Int, size: Int, lookup: (Int) -> Post?): Pair<Post?, Post?> {
    if (index < 0) return null to null
    fun find(step: Int): Post? {
        var i = index + step
        while (i in 0 until size) {
            lookup(i)?.let { return it }
            i += step
        }
        return null
    }
    return find(-1) to find(1)
}

/** Site store lifetime. A refresh replaces the grid list, so sharing its immutable rows freezes
 * the exact ID order even for continuous results larger than the hot Post cache. */
internal class PostBrowsingSequences(private val session: SiteSession) : ViewModel() {
    private sealed interface Opening
    private class Search(val posts: List<Post>, val epoch: Long) : Opening
    private class History(val ids: LongArray) : Opening
    private val openings = SessionLruCache<String, Opening>(8)

    fun search(displayed: List<Post>, epoch: Long) = freeze(Search(displayed, epoch))

    fun history(displayed: List<Post>) = freeze(History(LongArray(displayed.size) { displayed[it].id }))

    private fun freeze(opening: Opening) = UUID.randomUUID().toString().also { openings.put(it, opening) }

    fun retain(stack: List<AppRoute>) {
        openings.mutate { entries ->
            entries.entries.removeAll { (id, opening) ->
                (opening is Search && opening.epoch != session.epoch.get()) ||
                    stack.none { it is AppRoute.PostDetail && it.sequenceId == id }
            }
        }
    }

    fun neighbors(route: AppRoute.PostDetail, history: List<Post>): Pair<Post?, Post?> {
        return when (val opening = route.sequenceId?.let(openings::get)) {
            is Search -> {
                if (route.source != PostDetailSource.SEARCH || opening.epoch != session.epoch.get()) return null to null
                val index = opening.posts.indexOfFirst { it.id == route.postId }
                adjacent(index, opening.posts.size) { permitted(opening.posts[it]) }
            }
            is History -> {
                if (route.source != PostDetailSource.HISTORY) return null to null
                // A Login can reuse local IDs only while the current library still supplies them.
                val byId = history.associateBy { it.id }
                if (route.postId !in byId) return null to null
                adjacent(opening.ids.indexOf(route.postId), opening.ids.size) { byId[opening.ids[it]]?.let(::permitted) }
            }
            null -> null to null
        }
    }

    fun permitted(listed: Post): Post? {
        val prefs = session.preferences.state.value
        if (!prefs.filterReady || listed.site != session.site || listed.id in session.postCache.revokedIds.value) return null
        val post = session.currentPost(session.postCache.get(listed.id, requireSite = true) ?: listed) ?: return null
        return post.takeIf { it.passesContentFilter(prefs.effectiveSafe(session.safeOnly.value), prefs.value.rules, prefs.value.blockAuthors) }
    }
}
