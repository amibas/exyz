package net.exyz.app.ui.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.saveable.listSaver
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
import net.exyz.app.state.FeedViewModel
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.gallery.PostGridScrollStates

/** Saved by the NavEntry decorator. A position is meaningful only within the page that supplied it. */
internal class SearchViewport(
    restoredPage: Int? = null,
    private var pendingPost: Long? = null,
    private val pendingOffset: Int = 0,
) {
    var restoredPage: Int? = restoredPage
        private set
    val grid = PostGridScrollStates(LazyStaggeredGridState(), LazyGridState(), LazyListState())
    private var mode = GalleryLayoutMode.MASONRY
    private var page = restoredPage ?: 1
    private var lastPost: Long? = pendingPost
    private var lastOffset = pendingOffset

    private fun anchor(): Long? {
        val index = grid.position(mode).first
        return when (mode) {
            GalleryLayoutMode.MASONRY -> grid.masonry.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            GalleryLayoutMode.GRID -> grid.grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            GalleryLayoutMode.LIST -> grid.list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
        } as? Long
    }

    fun start(model: FeedViewModel, route: AppRoute.Search) {
        if (route.isBlank) return
        val page = restoredPage
        if (page == null) model.submit(route.query, route.filters, route.sort, route.rankingPeriod)
        else model.restoreSearch(route.query, route.filters, route.sort, route.rankingPeriod, page)
    }

    fun submit(model: FeedViewModel, navigator: AppNavigator, terms: String, filters: Map<String, String>): Boolean {
        val previous = navigator.current as? AppRoute.Search
        val next = navigator.openSearch(terms, filters)
        val inPlace = next.entryId == previous?.entryId
        if (inPlace) {
            reset()
            model.submit(next.query, next.filters, next.sort, next.rankingPeriod)
        }
        return inPlace
    }

    fun record() {
        val post = anchor() ?: return
        lastPost = post
        lastOffset = grid.position(mode).second
    }

    fun reset() {
        restoredPage = null
        pendingPost = null
        lastPost = null
        lastOffset = 0
        page = 1
        grid.reset()
    }

    fun present(display: GalleryDisplaySettings, loadedPage: Int, posts: List<Post>, refreshed: Boolean) {
        if (loadedPage == 0) return
        val nextPage = if (display.paginated) loadedPage else 1
        if (nextPage != page) {
            if (pendingPost == null && !refreshed) {
                lastPost = null
                lastOffset = 0
                grid.reset()
            }
            page = nextPage
        }
        val post = pendingPost ?: if (mode != display.layoutMode) anchor() else null
        mode = display.layoutMode
        if (post != null) {
            val index = posts.indexOfFirst { it.id == post }
            grid.restorePosition(mode, index.coerceAtLeast(0), if (index >= 0 && pendingPost != null) pendingOffset else 0)
            pendingPost = null
            lastPost = if (index >= 0) post else null
            lastOffset = if (index >= 0) pendingOffset else 0
        }
    }

    companion object {
        val Saver = listSaver<SearchViewport, Any?>(
            save = { viewport ->
                with(viewport) {
                    listOf(page, pendingPost ?: anchor() ?: lastPost, if (pendingPost != null) pendingOffset else if (anchor() != null) grid.position(mode).second else lastOffset)
                }
            },
            restore = { SearchViewport(it[0] as Int, it[1] as Long?, it[2] as Int) },
        )
    }
}
