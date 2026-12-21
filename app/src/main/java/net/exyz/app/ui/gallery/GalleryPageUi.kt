package net.exyz.app.ui.gallery

import net.exyz.app.R
import net.exyz.app.model.GalleryPage
import net.exyz.app.ui.navigation.Destination

internal val Destination.galleryPage: GalleryPage?
    get() = when (this) {
        Destination.Browse -> GalleryPage.BROWSE
        Destination.Search -> GalleryPage.SEARCH
        Destination.Popular -> GalleryPage.POPULAR
        Destination.Subscriptions -> GalleryPage.SUBSCRIPTIONS
        Destination.Bookmarks -> GalleryPage.BOOKMARKS
        Destination.History -> GalleryPage.HISTORY
        Destination.Favorites -> GalleryPage.FAVORITES
        Destination.Pools, Destination.Downloads,
        Destination.Account, Destination.Login -> null
    }

internal val GalleryPage.titleRes: Int
    get() = when (this) {
        GalleryPage.BROWSE -> R.string.browse
        GalleryPage.SEARCH -> R.string.search_page
        GalleryPage.POPULAR -> R.string.popular
        GalleryPage.SUBSCRIPTIONS -> R.string.subscriptions
        GalleryPage.BOOKMARKS -> R.string.bookmarks
        GalleryPage.HISTORY -> R.string.history
        GalleryPage.FAVORITES -> R.string.favorites
    }
