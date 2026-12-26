package net.exyz.app.model

import kotlinx.serialization.Serializable

internal enum class GalleryLayoutMode {
    MASONRY,
    GRID,
    LIST,
}

internal enum class ThumbnailTitleMode {
    ARTIST,
    ID,
    HIDDEN,
}

internal data class GalleryDisplaySettings(
    val layoutMode: GalleryLayoutMode = GalleryLayoutMode.MASONRY,
    val columns: Int = AUTO_COLUMNS,
    val imageHeightPercent: Int = DEFAULT_IMAGE_HEIGHT_PERCENT,
    val uniformImageHeight: Boolean = false,
    val pageSize: Int = DEFAULT_PAGE_SIZE,
    val paginated: Boolean = false,
    val autoHideHeader: Boolean = true,
    val animateGifs: Boolean = false,
    val titleMode: ThumbnailTitleMode = ThumbnailTitleMode.ARTIST,
    val showUploader: Boolean = false,
    val showArtist: Boolean = true,
    val showTags: Boolean = false,
    val showScore: Boolean = true,
    val bookmarkPlacement: ActionPlacement = ActionPlacement.TITLE,
    val favoritePlacement: ActionPlacement = ActionPlacement.TITLE,
) {
    fun normalized() = copy(
        columns = columns.coerceIn(AUTO_COLUMNS, MAX_COLUMNS),
        imageHeightPercent = imageHeightPercent.coerceIn(MIN_IMAGE_HEIGHT_PERCENT, MAX_IMAGE_HEIGHT_PERCENT),
        pageSize = pageSize.coerceIn(MIN_PAGE_SIZE, MAX_PAGE_SIZE),
    )

    companion object {
        const val AUTO_COLUMNS = 0
        const val MAX_COLUMNS = 8
        const val DEFAULT_IMAGE_HEIGHT_PERCENT = 110
        const val DEFAULT_PAGE_SIZE = 40
        const val MIN_IMAGE_HEIGHT_PERCENT = 70
        const val MAX_IMAGE_HEIGHT_PERCENT = 180
        const val MIN_PAGE_SIZE = 20
        const val MAX_PAGE_SIZE = 100
    }
}

@Serializable
internal enum class GalleryPage {
    BROWSE,
    SEARCH,
    POPULAR,
    SUBSCRIPTIONS,
    BOOKMARKS,
    HISTORY,
    FAVORITES;

    val supportsPaging: Boolean
        get() = this == BROWSE || this == SEARCH || this == FAVORITES

    val supportsPageSize: Boolean
        get() = supportsPaging || this == SUBSCRIPTIONS

    val supportsAutoHideHeader: Boolean
        get() = this == BROWSE || this == POPULAR
}

internal data class GalleryPageDisplay(
    val useGlobal: Boolean = true,
    val custom: GalleryDisplaySettings? = null,
)

internal data class GalleryDisplayState(
    val global: GalleryDisplaySettings = GalleryDisplaySettings(),
    val pages: Map<GalleryPage, GalleryPageDisplay> = emptyMap(),
) {
    fun normalized() = copy(
        global = global.normalized(),
        pages = pages.mapValues { (_, entry) -> entry.copy(custom = entry.custom?.normalized()) },
    )

    fun entry(page: GalleryPage): GalleryPageDisplay = pages[page] ?: GalleryPageDisplay()

    fun usesGlobal(page: GalleryPage): Boolean = entry(page).useGlobal

    fun forPage(page: GalleryPage): GalleryDisplaySettings {
        val value = pages[page]
        val custom = value?.custom
        return if (value == null || value.useGlobal || custom == null) global
        else custom
    }
}
