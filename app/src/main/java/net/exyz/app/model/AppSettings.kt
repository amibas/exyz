package net.exyz.app.model

import androidx.appcompat.app.AppCompatDelegate

internal fun normalizePlaybackVolume(value: Float): Float = if (value.isNaN()) 1f else value.coerceIn(0f, 1f)

internal fun normalizePlaybackLastVolume(value: Float): Float = if (value.isNaN()) 1f else value.coerceIn(0.01f, 1f)

internal data class SiteContentSettings(
    val safeOnly: Boolean = true,
    val tagDisplay: TagDisplay = TagDisplay(grouped = true, expanded = true, counts = true, actions = true, colors = true),
)

internal data class AppSettings(
    val activeSite: Site = Site.DEFAULT,
    val themeMode: Int = AppCompatDelegate.MODE_NIGHT_YES,
    val demoTheme: String = "E621",
    val cornerRadiusScale: Float = DEFAULT_CORNER_RADIUS_SCALE,
    val bottomBarBlur: Boolean = false,
    val bottomBarShowLabels: Boolean = true,
    val showBottomBar: Boolean = true,
    val predictiveBackAnimation: Boolean = true,
    val showNotes: Boolean = true,
    val recordBrowsingHistory: Boolean = true,
    val siteContent: Map<Site, SiteContentSettings> = emptyMap(),
    val checkUpdatesOnStartup: Boolean = false,
    val downloadPreferences: DownloadPreferences = DownloadPreferences(),
    val mediaPreferences: MediaPreferences = MediaPreferences(),
    val galleryDisplay: GalleryDisplaySettings = GalleryDisplaySettings(),
    val galleryPageDisplays: Map<GalleryPage, GalleryPageDisplay> = emptyMap(),
    val recentSearches: List<String> = emptyList(),
    val savedSearches: List<String> = emptyList(),
    val guestPreferences: String? = null,
    val playbackLoop: Boolean = false,
    val playbackVolume: Float = 1f,
    val playbackLastVolume: Float = 1f,
    val siteRevisions: Map<String, String> = emptyMap(),
) {
    fun contentFor(site: Site) = siteContent[site] ?: SiteContentSettings()

    fun updateContent(site: Site, change: (SiteContentSettings) -> SiteContentSettings): AppSettings =
        copy(siteContent = siteContent + (site to change(contentFor(site))))
}
