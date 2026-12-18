package net.exyz.app.model

import androidx.appcompat.app.AppCompatDelegate

internal data class AppSettings(
    val activeSite: Site = Site.E621,
    val themeMode: Int = AppCompatDelegate.MODE_NIGHT_YES,
    val demoTheme: String = "E621",
    val cornerRadiusScale: Float = DEFAULT_CORNER_RADIUS_SCALE,
    val bottomBarBlur: Boolean = false,
    val bottomBarShowLabels: Boolean = true,
    val showBottomBar: Boolean = true,
    val safeOnly: Boolean = true,
    val checkUpdatesOnStartup: Boolean = false,
    val downloadPreferences: DownloadPreferences = DownloadPreferences(),
    val tagDisplay: TagDisplay = TagDisplay(grouped = true, expanded = true, counts = true, actions = true, colors = true),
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
)
