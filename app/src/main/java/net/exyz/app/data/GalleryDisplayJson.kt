package net.exyz.app.data

import net.exyz.app.model.GalleryDisplaySettings

internal fun GalleryDisplaySettings.toJsonFields(): Map<String, Any> = mapOf(
    "layoutMode" to layoutMode.name,
    "columns" to columns,
    "imageHeightPercent" to imageHeightPercent,
    "uniformImageHeight" to uniformImageHeight,
    "pageSize" to pageSize,
    "paginated" to paginated,
    "autoHideHeader" to autoHideHeader,
    "animateGifs" to animateGifs,
    "titleMode" to titleMode.name,
    "showUploader" to showUploader,
    "showArtist" to showArtist,
    "showTags" to showTags,
    "showScore" to showScore,
    "bookmarkPlacement" to bookmarkPlacement.name,
    "favoritePlacement" to favoritePlacement.name,
)

private val galleryDefaults = GalleryDisplaySettings()

internal fun decodeGalleryDisplay(
    readString: (String, String) -> String,
    readInt: (String, Int) -> Int,
    readBoolean: (String, Boolean) -> Boolean,
    unknownEnum: () -> Unit = {},
): GalleryDisplaySettings = with(galleryDefaults) {
    GalleryDisplaySettings(
        layoutMode = galleryEnum(readString("layoutMode", layoutMode.name), layoutMode, unknownEnum),
        columns = readInt("columns", columns),
        imageHeightPercent = readInt("imageHeightPercent", imageHeightPercent),
        uniformImageHeight = readBoolean("uniformImageHeight", uniformImageHeight),
        pageSize = readInt("pageSize", pageSize),
        paginated = readBoolean("paginated", paginated),
        autoHideHeader = readBoolean("autoHideHeader", autoHideHeader),
        animateGifs = readBoolean("animateGifs", animateGifs),
        titleMode = galleryEnum(readString("titleMode", titleMode.name), titleMode, unknownEnum),
        showUploader = readBoolean("showUploader", showUploader),
        showArtist = readBoolean("showArtist", showArtist),
        showTags = readBoolean("showTags", showTags),
        showScore = readBoolean("showScore", showScore),
        bookmarkPlacement = galleryEnum(readString("bookmarkPlacement", bookmarkPlacement.name), bookmarkPlacement, unknownEnum),
        favoritePlacement = galleryEnum(readString("favoritePlacement", favoritePlacement.name), favoritePlacement, unknownEnum),
    )
}

private inline fun <reified T : Enum<T>> galleryEnum(name: String, default: T, unknown: () -> Unit): T {
    return kotlin.enums.enumEntries<T>().firstOrNull { it.name == name } ?: default.also { unknown() }
}
