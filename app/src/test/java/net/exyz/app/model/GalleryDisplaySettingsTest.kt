package net.exyz.app.model

import net.exyz.app.R
import net.exyz.app.ui.gallery.galleryPage
import net.exyz.app.ui.gallery.titleRes
import net.exyz.app.ui.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDisplaySettingsTest {
    @Test
    fun subscriptionsPageSupportsPageSizeWithoutPagingOrAutoHideHeader() {
        assertEquals(GalleryPage.SUBSCRIPTIONS, Destination.Subscriptions.galleryPage)
        assertEquals(R.string.subscriptions, GalleryPage.SUBSCRIPTIONS.titleRes)
        assertFalse(GalleryPage.SUBSCRIPTIONS.supportsPaging)
        assertTrue(GalleryPage.SUBSCRIPTIONS.supportsPageSize)
        assertFalse(GalleryPage.SUBSCRIPTIONS.supportsAutoHideHeader)
    }

    @Test
    fun subscriptionsDisplayFollowsGlobalOrPerPageOverrideIndependently() {
        val global = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.MASONRY, pageSize = 40)
        val custom = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST, pageSize = 60)

        val followingGlobal = GalleryDisplayState(global = global)
        assertTrue(followingGlobal.usesGlobal(GalleryPage.SUBSCRIPTIONS))
        assertEquals(global, followingGlobal.forPage(GalleryPage.SUBSCRIPTIONS))

        val overridden = GalleryDisplayState(
            global = global,
            pages = mapOf(
                GalleryPage.SUBSCRIPTIONS to GalleryPageDisplay(useGlobal = false, custom = custom),
            ),
        )
        assertFalse(overridden.usesGlobal(GalleryPage.SUBSCRIPTIONS))
        assertEquals(custom, overridden.forPage(GalleryPage.SUBSCRIPTIONS))
        assertEquals(global, overridden.forPage(GalleryPage.BROWSE))
    }

    @Test
    fun historyPageSupportsDisplaySettingsWithoutPagingOrAutoHideHeader() {
        assertEquals(GalleryPage.HISTORY, Destination.History.galleryPage)
        assertEquals(R.string.history, GalleryPage.HISTORY.titleRes)
        assertFalse(GalleryPage.HISTORY.supportsPaging)
        assertFalse(GalleryPage.HISTORY.supportsPageSize)
        assertFalse(GalleryPage.HISTORY.supportsAutoHideHeader)

        val global = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.MASONRY)
        val custom = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST)
        val overridden = GalleryDisplayState(
            global = global,
            pages = mapOf(GalleryPage.HISTORY to GalleryPageDisplay(useGlobal = false, custom = custom)),
        )
        assertFalse(overridden.usesGlobal(GalleryPage.HISTORY))
        assertEquals(custom, overridden.forPage(GalleryPage.HISTORY))
    }
}
