package net.exyz.app.data

import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.normalizeCornerRadiusScale
import net.exyz.app.model.normalizePlaybackLastVolume
import net.exyz.app.model.normalizePlaybackVolume

/** Portable settings, including guest preferences from each Site's guest scope. */
internal data class BackupSettings(
    val activeSite: Site?,
    val themeMode: Int,
    val demoTheme: String,
    val cornerRadiusScale: Float,
    val bottomBarBlur: Boolean,
    val bottomBarShowLabels: Boolean,
    val showBottomBar: Boolean,
    val predictiveBackAnimation: Boolean,
    val showNotes: Boolean,
    val recordBrowsingHistory: Boolean,
    val checkUpdatesOnStartup: Boolean,
    val galleryDisplays: GalleryDisplayState,
    val media: MediaPreferences,
    // DownloadLocation is a portable enum. Device file paths and SAF grants are outside this model.
    val download: DownloadPreferences,
    val playbackLoop: Boolean,
    val playbackVolume: Float,
    val playbackLastVolume: Float,
    val siteContent: Map<Site, SiteContentSettings>,
    val guestPreferences: Map<Site, SitePreferences>,
) {
    fun normalized(): BackupSettings = copy(
        cornerRadiusScale = normalizeCornerRadiusScale(cornerRadiusScale),
        galleryDisplays = galleryDisplays.normalized(),
        download = download.normalized(),
        playbackVolume = normalizePlaybackVolume(playbackVolume),
        playbackLastVolume = normalizePlaybackLastVolume(playbackLastVolume),
    )

    /** Applies portable app settings while preserving local-only fields and legacy scopes. */
    fun applyTo(local: AppSettings, includedSites: Set<Site> = siteContent.keys): AppSettings =
        normalized().applyNormalizedTo(local, includedSites)

    private fun applyNormalizedTo(local: AppSettings, includedSites: Set<Site>): AppSettings = local.copy(
        activeSite = activeSite ?: local.activeSite,
        themeMode = themeMode,
        demoTheme = demoTheme,
        cornerRadiusScale = cornerRadiusScale,
        bottomBarBlur = bottomBarBlur,
        bottomBarShowLabels = bottomBarShowLabels,
        showBottomBar = showBottomBar,
        predictiveBackAnimation = predictiveBackAnimation,
        showNotes = showNotes,
        recordBrowsingHistory = recordBrowsingHistory,
        checkUpdatesOnStartup = checkUpdatesOnStartup,
        galleryDisplay = galleryDisplays.global,
        galleryPageDisplays = galleryDisplays.pages,
        mediaPreferences = media,
        downloadPreferences = download,
        playbackLoop = playbackLoop,
        playbackVolume = playbackVolume,
        playbackLastVolume = playbackLastVolume,
        siteContent = local.siteContent + siteContent.filterKeys { it in includedSites },
    )

    companion object {
        fun fromAppSettings(settings: AppSettings, guestPreferences: Map<Site, SitePreferences> = emptyMap()) = BackupSettings(
            activeSite = settings.activeSite,
            themeMode = settings.themeMode,
            demoTheme = settings.demoTheme,
            cornerRadiusScale = settings.cornerRadiusScale,
            bottomBarBlur = settings.bottomBarBlur,
            bottomBarShowLabels = settings.bottomBarShowLabels,
            showBottomBar = settings.showBottomBar,
            predictiveBackAnimation = settings.predictiveBackAnimation,
            showNotes = settings.showNotes,
            recordBrowsingHistory = settings.recordBrowsingHistory,
            checkUpdatesOnStartup = settings.checkUpdatesOnStartup,
            galleryDisplays = GalleryDisplayState(settings.galleryDisplay, settings.galleryPageDisplays),
            media = settings.mediaPreferences,
            download = settings.downloadPreferences,
            playbackLoop = settings.playbackLoop,
            playbackVolume = settings.playbackVolume,
            playbackLastVolume = settings.playbackLastVolume,
            siteContent = settings.siteContent,
            guestPreferences = guestPreferences,
        )
    }
}
