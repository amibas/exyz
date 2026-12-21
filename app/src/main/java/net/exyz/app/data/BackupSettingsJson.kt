package net.exyz.app.data

import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.TagDisplay

internal fun BackupSettings.toBackupJson() = backupObject(
    "activeSite" to activeSite.id,
    "themeMode" to themeMode,
    "demoTheme" to demoTheme,
    "cornerRadiusScale" to cornerRadiusScale,
    "bottomBarBlur" to bottomBarBlur,
    "bottomBarShowLabels" to bottomBarShowLabels,
    "showBottomBar" to showBottomBar,
    "showNotes" to showNotes,
    "recordBrowsingHistory" to recordBrowsingHistory,
    "checkUpdatesOnStartup" to checkUpdatesOnStartup,
    "galleryDisplays" to backupObject(
        "global" to galleryDisplays.global.toBackupJson(),
        "pages" to BackupJsonObject(galleryDisplays.pages.entries.associate { (page, entry) ->
            page.name to backupObject("useGlobal" to entry.useGlobal, "custom" to entry.custom?.toBackupJson())
        }),
    ),
    "media" to media.toBackupJson(),
    "download" to download.toBackupJson(),
    "playbackLoop" to playbackLoop,
    "playbackVolume" to playbackVolume,
    "playbackLastVolume" to playbackLastVolume,
    "siteContent" to BackupJsonObject(siteContent.entries.associate { (site, content) -> site.id to content.toBackupJson() }),
    "guestPreferences" to BackupJsonObject(guestPreferences.entries.associate { (site, guest) -> site.id to guest.toBackupJson() }),
)

internal fun BackupJsonObject.toBackupSettings() = BackupSettings(
    activeSite = Site.fromId(string("activeSite")) ?: malformedBackup(),
    themeMode = int("themeMode"),
    demoTheme = string("demoTheme"),
    cornerRadiusScale = float("cornerRadiusScale"),
    bottomBarBlur = boolean("bottomBarBlur"),
    bottomBarShowLabels = boolean("bottomBarShowLabels"),
    showBottomBar = boolean("showBottomBar"),
    showNotes = boolean("showNotes"),
    recordBrowsingHistory = boolean("recordBrowsingHistory"),
    checkUpdatesOnStartup = boolean("checkUpdatesOnStartup"),
    galleryDisplays = objectField("galleryDisplays").toGalleryDisplayState(),
    media = objectField("media").toMediaPreferences(),
    download = objectField("download").toDownloadPreferences(),
    playbackLoop = boolean("playbackLoop"),
    playbackVolume = float("playbackVolume"),
    playbackLastVolume = float("playbackLastVolume"),
    siteContent = objectField("siteContent").readSiteValues { it.toSiteContentSettings() },
    guestPreferences = objectField("guestPreferences").readSiteValues { it.toSitePreferences() },
)

private fun BackupJsonObject.toGalleryDisplayState() = GalleryDisplayState(
    global = objectField("global").toGalleryDisplaySettings(),
    pages = objectField("pages").entries.entries.associate { (name, value) ->
        val page = GalleryPage.entries.firstOrNull { it.name == name } ?: malformedBackup()
        val entry = value.asBackupObject()
        page to GalleryPageDisplay(
            useGlobal = entry.boolean("useGlobal"),
            custom = entry.field("custom")?.asBackupObject()?.toGalleryDisplaySettings(),
        )
    },
)

private inline fun <T> BackupJsonObject.readSiteValues(decode: (BackupJsonObject) -> T): Map<Site, T> =
    entries.entries.associate { (id, value) ->
        val site = Site.fromId(id) ?: malformedBackup()
        site to decode(value.asBackupObject())
    }

private fun GalleryDisplaySettings.toBackupJson() = backupObject(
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

private fun BackupJsonObject.toGalleryDisplaySettings() = GalleryDisplaySettings(
    layoutMode = enum("layoutMode"),
    columns = int("columns"),
    imageHeightPercent = int("imageHeightPercent"),
    uniformImageHeight = boolean("uniformImageHeight"),
    pageSize = int("pageSize"),
    paginated = boolean("paginated"),
    autoHideHeader = boolean("autoHideHeader"),
    animateGifs = boolean("animateGifs"),
    titleMode = enum("titleMode"),
    showUploader = boolean("showUploader"),
    showArtist = boolean("showArtist"),
    showTags = boolean("showTags"),
    showScore = boolean("showScore"),
    bookmarkPlacement = enum("bookmarkPlacement"),
    favoritePlacement = enum("favoritePlacement"),
)

private fun MediaPreferences.toBackupJson() = backupObject(
    "image" to image.name,
    "video" to video.name,
    "fullscreenOrientation" to fullscreenOrientation.name,
)

private fun BackupJsonObject.toMediaPreferences() = MediaPreferences(
    image = enum("image"),
    video = enum("video"),
    fullscreenOrientation = enum("fullscreenOrientation"),
)

private fun DownloadPreferences.toBackupJson() = backupObject(
    "maxConcurrent" to maxConcurrent,
    "location" to location.name,
    "wifiOnly" to wifiOnly,
    "showNotification" to showNotification,
    "saveNotes" to saveNotes,
)

private fun BackupJsonObject.toDownloadPreferences() = DownloadPreferences(
    maxConcurrent = int("maxConcurrent"),
    location = enum("location"),
    wifiOnly = boolean("wifiOnly"),
    showNotification = boolean("showNotification"),
    saveNotes = boolean("saveNotes"),
)

private fun SiteContentSettings.toBackupJson() = backupObject(
    "safeOnly" to safeOnly,
    "tagDisplay" to tagDisplay.toBackupJson(),
)

private fun BackupJsonObject.toSiteContentSettings() = SiteContentSettings(
    safeOnly = boolean("safeOnly"),
    tagDisplay = objectField("tagDisplay").toTagDisplay(),
)

private fun TagDisplay.toBackupJson() = backupObject(
    "grouped" to grouped,
    "expanded" to expanded,
    "counts" to counts,
    "actions" to actions,
    "colors" to colors,
)

private fun BackupJsonObject.toTagDisplay() = TagDisplay(
    grouped = boolean("grouped"),
    expanded = boolean("expanded"),
    counts = boolean("counts"),
    actions = boolean("actions"),
    colors = boolean("colors"),
)

private fun SitePreferences.toBackupJson() = backupObject(
    "id" to id,
    "name" to name,
    "avatar" to avatar,
    "about" to about,
    "artInfo" to artInfo,
    "blocked" to blocked,
    "blockAuthors" to blockAuthors,
    "safe" to safe,
    "threshold" to threshold,
    "hideComments" to hideComments,
    "collapseDescription" to collapseDescription,
    "showStats" to showStats,
)

private fun BackupJsonObject.toSitePreferences() = SitePreferences(
    id = long("id"),
    name = string("name"),
    avatar = nullableLong("avatar"),
    about = string("about"),
    artInfo = string("artInfo"),
    blocked = string("blocked"),
    blockAuthors = boolean("blockAuthors"),
    safe = boolean("safe"),
    threshold = int("threshold"),
    hideComments = boolean("hideComments"),
    collapseDescription = boolean("collapseDescription"),
    showStats = boolean("showStats"),
)
