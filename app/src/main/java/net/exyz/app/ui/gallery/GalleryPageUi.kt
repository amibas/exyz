package net.exyz.app.ui.gallery

import net.exyz.app.R
import net.exyz.app.model.GalleryPage
import net.exyz.app.ui.navigation.Destination

internal val Destination.galleryPage: GalleryPage?
    get() = when (this) {
        Destination.Browse -> GalleryPage.BROWSE
        Destination.Search -> GalleryPage.SEARCH
        Destination.Popular -> GalleryPage.POPULAR
        Destination.Bookmarks -> GalleryPage.BOOKMARKS
        Destination.Favorites -> GalleryPage.FAVORITES
        Destination.Pools, Destination.Subscriptions, Destination.Downloads,
        Destination.Account, Destination.Login -> null
    }

internal val GalleryPage.titleRes: Int
    get() = when (this) {
        GalleryPage.BROWSE -> R.string.browse
        GalleryPage.SEARCH -> R.string.search_page
        GalleryPage.POPULAR -> R.string.popular
        GalleryPage.BOOKMARKS -> R.string.bookmarks
        GalleryPage.FAVORITES -> R.string.favorites
    }
