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
    "activeSite" to (activeSite?.id ?: malformedBackup()),
    "themeMode" to themeMode,
    "demoTheme" to demoTheme,
    "cornerRadiusScale" to cornerRadiusScale,
    "bottomBarBlur" to bottomBarBlur,
    "bottomBarShowLabels" to bottomBarShowLabels,
    "showBottomBar" to showBottomBar,
    "predictiveBackAnimation" to predictiveBackAnimation,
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

internal fun BackupJsonObject.toBackupSettings(resolveSite: (String) -> Site?) = BackupSettings(
    activeSite = resolveSite(string("activeSite")),
    themeMode = int("themeMode"),
    demoTheme = string("demoTheme"),
    cornerRadiusScale = float("cornerRadiusScale"),
    bottomBarBlur = boolean("bottomBarBlur"),
    bottomBarShowLabels = boolean("bottomBarShowLabels"),
    showBottomBar = boolean("showBottomBar"),
    predictiveBackAnimation = if ("predictiveBackAnimation" in entries) boolean("predictiveBackAnimation") else true,
    showNotes = boolean("showNotes"),
    recordBrowsingHistory = boolean("recordBrowsingHistory"),
    checkUpdatesOnStartup = boolean("checkUpdatesOnStartup"),
    galleryDisplays = objectField("galleryDisplays").toGalleryDisplayState(),
    media = objectField("media").toMediaPreferences(),
    download = objectField("download").toDownloadPreferences(),
    playbackLoop = boolean("playbackLoop"),
    playbackVolume = float("playbackVolume"),
    playbackLastVolume = float("playbackLastVolume"),
    siteContent = objectField("siteContent").readSiteValues(resolveSite) { _, content -> content.toSiteContentSettings() },
    guestPreferences = objectField("guestPreferences").readSiteValues(resolveSite) { _, guest -> guest.toSitePreferences() },
).normalized()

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

private fun GalleryDisplaySettings.toBackupJson() = BackupJsonObject(toJsonFields())

private fun BackupJsonObject.toGalleryDisplaySettings() = decodeGalleryDisplay(
    readString = { key, _ -> string(key) },
    readInt = { key, _ -> int(key) },
    readBoolean = { key, _ -> boolean(key) },
    unknownEnum = ::malformedBackup,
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
