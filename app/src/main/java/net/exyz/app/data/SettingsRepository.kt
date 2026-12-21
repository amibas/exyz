package net.exyz.app.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DEFAULT_CORNER_RADIUS_SCALE
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.model.VideoQuality
import net.exyz.app.model.normalizeCornerRadiusScale
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val LEGACY_LOCAL_PREFS = "e621_local"
private const val LEGACY_PLAYBACK_PREFS = "playback"
private const val LEGACY_SITE_PREFS = "site_terms"
private const val LEGACY_GUEST_PREFS = "e621_preferences"
private const val SITE_KEY_PREFIX = "site:"
private const val LEGACY_BOOKMARK_KEY = "bookmarks"

private val THEME_MODE = intPreferencesKey("theme_mode")
private val DEMO_THEME = stringPreferencesKey("demo_theme")
private val CORNER_RADIUS_SCALE = floatPreferencesKey("corner_radius_scale")
private val BOTTOM_BAR_BLUR = booleanPreferencesKey("bottom_bar_blur")
private val BOTTOM_BAR_SHOW_LABELS = booleanPreferencesKey("bottom_bar_show_labels")
private val SHOW_BOTTOM_BAR = booleanPreferencesKey("show_bottom_bar")
private val SHOW_NOTES = booleanPreferencesKey("show_notes")
private val RECORD_BROWSING_HISTORY = booleanPreferencesKey("record_browsing_history")
private val CHECK_UPDATES = booleanPreferencesKey("check_updates_on_startup")
private val CARD_BOOKMARK = stringPreferencesKey("card_bookmark")
private val CARD_FAVORITE = stringPreferencesKey("card_favorite")
private val DOWNLOAD_MAX_CONCURRENT = intPreferencesKey("download_max_concurrent")
private val DOWNLOAD_LOCATION = stringPreferencesKey("download_location")
private val DOWNLOAD_WIFI_ONLY = booleanPreferencesKey("download_wifi_only")
private val DOWNLOAD_NOTIFICATION = booleanPreferencesKey("download_notification")
private val DOWNLOAD_SAVE_NOTES = booleanPreferencesKey("download_save_notes")
private val IMAGE_QUALITY = stringPreferencesKey("image_quality")
private val VIDEO_QUALITY = stringPreferencesKey("video_quality")
private val FULLSCREEN_ORIENTATION = stringPreferencesKey("fullscreen_orientation")
private val GALLERY_LAYOUT_MODE = stringPreferencesKey("gallery_layout_mode")
private val GALLERY_COLUMNS = intPreferencesKey("gallery_columns")
private val GALLERY_IMAGE_HEIGHT = intPreferencesKey("gallery_image_height")
private val GALLERY_UNIFORM_HEIGHT = booleanPreferencesKey("gallery_uniform_height")
private val GALLERY_PAGE_SIZE = intPreferencesKey("gallery_page_size")
private val GALLERY_PAGINATED = booleanPreferencesKey("gallery_paginated")
private val GALLERY_AUTO_HIDE_HEADER = booleanPreferencesKey("gallery_auto_hide_header")
private val GALLERY_ANIMATE_GIFS = booleanPreferencesKey("gallery_animate_gifs")
private val GALLERY_TITLE_MODE = stringPreferencesKey("gallery_title_mode")
private val GALLERY_SHOW_UPLOADER = booleanPreferencesKey("gallery_show_uploader")
private val GALLERY_SHOW_ARTIST = booleanPreferencesKey("gallery_show_artist")
private val GALLERY_SHOW_TAGS = booleanPreferencesKey("gallery_show_tags")
private val GALLERY_SHOW_SCORE = booleanPreferencesKey("gallery_show_score")
private val GALLERY_SHOW_BOOKMARK = booleanPreferencesKey("gallery_show_bookmark")
private val GALLERY_SHOW_FAVORITE = booleanPreferencesKey("gallery_show_favorite")
private val GALLERY_BOOKMARK_PLACEMENT = stringPreferencesKey("gallery_bookmark_placement")
private val GALLERY_FAVORITE_PLACEMENT = stringPreferencesKey("gallery_favorite_placement")
private val GALLERY_PAGE_DISPLAYS = stringPreferencesKey("gallery_page_displays")
private val RECENT_SEARCHES = stringPreferencesKey("recent_searches")
private val SAVED_SEARCHES = stringPreferencesKey("saved_searches")
private val GUEST_PREFERENCES = stringPreferencesKey("guest_preferences")
private val PLAYBACK_LOOP = booleanPreferencesKey("playback_loop")
private val PLAYBACK_VOLUME = floatPreferencesKey("playback_volume")
private val PLAYBACK_LAST_VOLUME = floatPreferencesKey("playback_last_volume")
private val LEGACY_MIGRATED = booleanPreferencesKey("legacy_settings_migrated")
private val ACTIVE_SITE = stringPreferencesKey("active_site")
private val SCOPED_SETTINGS_MIGRATED = booleanPreferencesKey("scoped_settings_migrated_v1")

private const val RECENT_SEARCHES_SCOPE = "recent_searches"
private const val SAVED_SEARCHES_SCOPE = "saved_searches"
private const val LOCAL_PREFERENCES_SCOPE = "local_preferences"

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "exyz_preferences",
    produceMigrations = { context ->
        listOf(LegacySettingsMigration(context), ScopedSettingsMigration(context), SiteContentMigration)
    },
)

private fun scopedKey(prefix: String, site: Site, account: String?): Preferences.Key<String> =
    stringPreferencesKey("$prefix:${site.id}:${account?.trim().orEmpty()}")

private class LegacySettingsMigration(private val context: Context) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[LEGACY_MIGRATED] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mutable = currentData.toMutablePreferences()
        val existing = mutable.asMap().keys.map { it.name }.toMutableSet()
        copyLocal(mutable, existing)
        copyPrefixed(mutable, existing, LEGACY_PLAYBACK_PREFS, "playback_")
        copyPrefixed(mutable, existing, LEGACY_SITE_PREFS, SITE_KEY_PREFIX)
        context.getSharedPreferences(LEGACY_GUEST_PREFS, Context.MODE_PRIVATE)
            .getString("guest", null)
            ?.let { putString(mutable, existing, GUEST_PREFERENCES.name, it) }
        mutable[LEGACY_MIGRATED] = true
        return mutable.toPreferences()
    }

    override suspend fun cleanUp() {
        if (legacyPrefsFile(LEGACY_LOCAL_PREFS).exists()) {
            val local = context.getSharedPreferences(LEGACY_LOCAL_PREFS, Context.MODE_PRIVATE)
            local.edit {
                local.all.keys
                    .filter { it != LEGACY_BOOKMARK_KEY }
                    .forEach(::remove)
            }
        }
        clearLegacyPrefs(LEGACY_PLAYBACK_PREFS)
        clearLegacyPrefs(LEGACY_SITE_PREFS)
        clearLegacyPrefs(LEGACY_GUEST_PREFS)
    }

    private fun legacyPrefsFile(name: String): File =
        File(context.applicationContext.dataDir, "shared_prefs/$name.xml")

    private fun clearLegacyPrefs(name: String) {
        if (legacyPrefsFile(name).exists()) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit { clear() }
        }
    }

    private fun copyLocal(target: MutablePreferences, existing: MutableSet<String>) {
        val source = context.getSharedPreferences(LEGACY_LOCAL_PREFS, Context.MODE_PRIVATE)
        for ((name, value) in source.all) {
            if (name == LEGACY_BOOKMARK_KEY || name in existing) continue
            when (value) {
                is Boolean -> putBoolean(target, existing, name, value)
                is Float -> putFloat(target, existing, name, value)
                is Int -> putInt(target, existing, name, value)
                is Long -> putInt(target, existing, name, value.toInt())
                is String -> putString(target, existing, name, value)
            }
        }
    }

    private fun copyPrefixed(
        target: MutablePreferences,
        existing: MutableSet<String>,
        prefsName: String,
        prefix: String,
    ) {
        val source = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        for ((name, value) in source.all) {
            val key = prefix + name
            if (key in existing) continue
            when (value) {
                is Boolean -> putBoolean(target, existing, key, value)
                is Float -> putFloat(target, existing, key, value)
                is Int -> putInt(target, existing, key, value)
                is Long -> putInt(target, existing, key, value.toInt())
                is String -> putString(target, existing, key, value)
            }
        }
    }

    private fun putBoolean(target: MutablePreferences, existing: MutableSet<String>, name: String, value: Boolean) {
        target[booleanPreferencesKey(name)] = value
        existing += name
    }

    private fun putFloat(target: MutablePreferences, existing: MutableSet<String>, name: String, value: Float) {
        target[floatPreferencesKey(name)] = value
        existing += name
    }

    private fun putInt(target: MutablePreferences, existing: MutableSet<String>, name: String, value: Int) {
        target[intPreferencesKey(name)] = value
        existing += name
    }

    private fun putString(target: MutablePreferences, existing: MutableSet<String>, name: String, value: String) {
        target[stringPreferencesKey(name)] = value
        existing += name
    }
}

private class ScopedSettingsMigration(private val context: Context) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[SCOPED_SETTINGS_MIGRATED] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mutable = currentData.toMutablePreferences()
        val legacyAccount = runCatching {
            CredentialStore(context.applicationContext, Site.E621).load()
        }.getOrNull()?.takeIf { it.isSignedIn }?.scopeId()?.takeIf { it.isNotEmpty() }

        val recentKey = scopedKey(RECENT_SEARCHES_SCOPE, Site.E621, legacyAccount)
        val savedKey = scopedKey(SAVED_SEARCHES_SCOPE, Site.E621, legacyAccount)
        val guestKey = scopedKey(LOCAL_PREFERENCES_SCOPE, Site.E621, null)
        currentData[RECENT_SEARCHES]?.let { if (mutable[recentKey] == null) mutable[recentKey] = it }
        currentData[SAVED_SEARCHES]?.let { if (mutable[savedKey] == null) mutable[savedKey] = it }
        currentData[GUEST_PREFERENCES]?.let { if (mutable[guestKey] == null) mutable[guestKey] = it }
        mutable[SCOPED_SETTINGS_MIGRATED] = true
        return mutable.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

private class ContentKeys(private val site: Site?) {
    fun key(name: String) = booleanPreferencesKey(if (site == null) name else "$name:${site.id}")
    val safe = key("safe_only")
    val grouped = key("group_tags")
    val expanded = key("expand_tags")
    val counts = key("tag_counts")
    val actions = key("tag_actions")
    val colors = key("tag_colors")
}

private val contentKeys = Site.entries.associateWith(::ContentKeys)

internal object SiteContentMigration : DataMigration<Preferences> {
    private val legacy = with(ContentKeys(null)) { listOf(safe, grouped, expanded, counts, actions, colors) }

    override suspend fun shouldMigrate(currentData: Preferences) = legacy.any { it in currentData }

    override suspend fun migrate(currentData: Preferences): Preferences {
        // Never carry a disabled safety switch over to a second site.
        val previous = currentData[ACTIVE_SITE]?.let(Site::fromId) ?: Site.E621
        val result = currentData.toMutablePreferences()
        val target = contentKeys.getValue(previous)
        for (key in legacy) {
            val old = currentData[key] ?: continue
            val scoped = target.key(key.name)
            if (scoped !in result) result[scoped] = old
            result.remove(key)
        }
        return result.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal fun Preferences.readSiteContent(): Map<Site, SiteContentSettings> = contentKeys.mapValues { (_, keys) ->
    SiteContentSettings(
        safeOnly = this[keys.safe] ?: true,
        tagDisplay = TagDisplay(
            grouped = this[keys.grouped] ?: true,
            expanded = this[keys.expanded] ?: true,
            counts = this[keys.counts] ?: true,
            actions = this[keys.actions] ?: true,
            colors = this[keys.colors] ?: true,
        ),
    )
}

internal fun MutablePreferences.writeSiteContent(content: Map<Site, SiteContentSettings>) {
    for ((site, value) in content) {
        val keys = contentKeys.getValue(site)
        this[keys.safe] = value.safeOnly
        this[keys.grouped] = value.tagDisplay.grouped
        this[keys.expanded] = value.tagDisplay.expanded
        this[keys.counts] = value.tagDisplay.counts
        this[keys.actions] = value.tagDisplay.actions
        this[keys.colors] = value.tagDisplay.colors
    }
}

internal fun Preferences.readDownloadLocation(): DownloadLocation {
    val name = this[DOWNLOAD_LOCATION]
    return DownloadLocation.entries.firstOrNull { it.name == name } ?: DownloadLocation.PRIVATE
}

internal fun Preferences.readShowNotes(): Boolean = this[SHOW_NOTES] ?: true

internal fun Preferences.readRecordBrowsingHistory(): Boolean = this[RECORD_BROWSING_HISTORY] ?: true

internal fun Preferences.readDownloadSaveNotes(): Boolean = this[DOWNLOAD_SAVE_NOTES] ?: true

internal fun Preferences.toAppSettings(): AppSettings {
    val sites = buildMap {
        for ((key, value) in asMap()) {
            if (key.name.startsWith(SITE_KEY_PREFIX) && value is String) {
                put(key.name.removePrefix(SITE_KEY_PREFIX), value)
            }
        }
    }
    val bookmarkPlacement = resolveGalleryPlacement(
        explicit = this[GALLERY_BOOKMARK_PLACEMENT],
        legacyPlacement = this[CARD_BOOKMARK],
        legacyVisible = this[GALLERY_SHOW_BOOKMARK],
    )
    val favoritePlacement = resolveGalleryPlacement(
        explicit = this[GALLERY_FAVORITE_PLACEMENT],
        legacyPlacement = this[CARD_FAVORITE],
        legacyVisible = this[GALLERY_SHOW_FAVORITE],
    )
    return AppSettings(
        activeSite = this[ACTIVE_SITE]?.let { Site.fromId(it) } ?: Site.E621,
        themeMode = this[THEME_MODE] ?: AppCompatDelegate.MODE_NIGHT_YES,
        demoTheme = this[DEMO_THEME] ?: "E621",
        cornerRadiusScale = normalizeCornerRadiusScale(this[CORNER_RADIUS_SCALE] ?: DEFAULT_CORNER_RADIUS_SCALE),
        bottomBarBlur = this[BOTTOM_BAR_BLUR] ?: false,
        bottomBarShowLabels = this[BOTTOM_BAR_SHOW_LABELS] ?: true,
        showBottomBar = this[SHOW_BOTTOM_BAR] ?: true,
        showNotes = this[SHOW_NOTES] ?: true,
        recordBrowsingHistory = readRecordBrowsingHistory(),
        siteContent = readSiteContent(),
        checkUpdatesOnStartup = this[CHECK_UPDATES] ?: false,
        downloadPreferences = DownloadPreferences(
            maxConcurrent = this[DOWNLOAD_MAX_CONCURRENT]
                ?.takeIf { it in DownloadPreferences.MAX_CONCURRENT_OPTIONS }
                ?: DownloadPreferences.DEFAULT_MAX_CONCURRENT,
            location = readDownloadLocation(),
            wifiOnly = this[DOWNLOAD_WIFI_ONLY] ?: false,
            showNotification = this[DOWNLOAD_NOTIFICATION] ?: true,
            saveNotes = readDownloadSaveNotes(),
        ),
        mediaPreferences = MediaPreferences(
            image = ImageQuality.entries.firstOrNull { it.name == this[IMAGE_QUALITY] } ?: ImageQuality.SAMPLE,
            video = VideoQuality.entries.firstOrNull { it.name == this[VIDEO_QUALITY] } ?: VideoQuality.AUTO,
            fullscreenOrientation = FullscreenOrientation.entries.firstOrNull { it.name == this[FULLSCREEN_ORIENTATION] }
                ?: FullscreenOrientation.LANDSCAPE,
        ),
        galleryDisplay = GalleryDisplaySettings(
            layoutMode = GalleryLayoutMode.entries.firstOrNull { it.name == this[GALLERY_LAYOUT_MODE] }
                ?: GalleryLayoutMode.MASONRY,
            columns = this[GALLERY_COLUMNS] ?: GalleryDisplaySettings.AUTO_COLUMNS,
            imageHeightPercent = this[GALLERY_IMAGE_HEIGHT] ?: GalleryDisplaySettings.DEFAULT_IMAGE_HEIGHT_PERCENT,
            uniformImageHeight = this[GALLERY_UNIFORM_HEIGHT] ?: false,
            pageSize = this[GALLERY_PAGE_SIZE] ?: GalleryDisplaySettings.DEFAULT_PAGE_SIZE,
            paginated = this[GALLERY_PAGINATED] ?: false,
            autoHideHeader = this[GALLERY_AUTO_HIDE_HEADER] ?: true,
            animateGifs = this[GALLERY_ANIMATE_GIFS] ?: false,
            titleMode = ThumbnailTitleMode.entries.firstOrNull { it.name == this[GALLERY_TITLE_MODE] }
                ?: ThumbnailTitleMode.ARTIST,
            showUploader = this[GALLERY_SHOW_UPLOADER] ?: false,
            showArtist = this[GALLERY_SHOW_ARTIST] ?: true,
            showTags = this[GALLERY_SHOW_TAGS] ?: false,
            showScore = this[GALLERY_SHOW_SCORE] ?: true,
            bookmarkPlacement = bookmarkPlacement,
            favoritePlacement = favoritePlacement,
        ).normalized(),
        galleryPageDisplays = parseGalleryPageDisplays(this[GALLERY_PAGE_DISPLAYS]),
        recentSearches = parseStringList(this[RECENT_SEARCHES]),
        savedSearches = parseStringList(this[SAVED_SEARCHES]),
        guestPreferences = this[GUEST_PREFERENCES],
        playbackLoop = this[PLAYBACK_LOOP] ?: false,
        playbackVolume = this[PLAYBACK_VOLUME] ?: 1f,
        playbackLastVolume = this[PLAYBACK_LAST_VOLUME] ?: 1f,
        siteRevisions = sites,
    )
}

internal fun MutablePreferences.writeAppSettings(settings: AppSettings) {
    this[ACTIVE_SITE] = settings.activeSite.id
    this[THEME_MODE] = settings.themeMode
    this[DEMO_THEME] = settings.demoTheme
    this[CORNER_RADIUS_SCALE] = normalizeCornerRadiusScale(settings.cornerRadiusScale)
    this[BOTTOM_BAR_BLUR] = settings.bottomBarBlur
    this[BOTTOM_BAR_SHOW_LABELS] = settings.bottomBarShowLabels
    this[SHOW_BOTTOM_BAR] = settings.showBottomBar
    this[SHOW_NOTES] = settings.showNotes
    this[RECORD_BROWSING_HISTORY] = settings.recordBrowsingHistory
    writeSiteContent(settings.siteContent)
    this[CHECK_UPDATES] = settings.checkUpdatesOnStartup
    remove(CARD_BOOKMARK)
    remove(CARD_FAVORITE)
    this[DOWNLOAD_MAX_CONCURRENT] = settings.downloadPreferences.maxConcurrent
    this[DOWNLOAD_LOCATION] = settings.downloadPreferences.location.name
    this[DOWNLOAD_WIFI_ONLY] = settings.downloadPreferences.wifiOnly
    this[DOWNLOAD_NOTIFICATION] = settings.downloadPreferences.showNotification
    this[DOWNLOAD_SAVE_NOTES] = settings.downloadPreferences.saveNotes
    this[IMAGE_QUALITY] = settings.mediaPreferences.image.name
    this[VIDEO_QUALITY] = settings.mediaPreferences.video.name
    this[FULLSCREEN_ORIENTATION] = settings.mediaPreferences.fullscreenOrientation.name
    val gallery = settings.galleryDisplay
    this[GALLERY_LAYOUT_MODE] = gallery.layoutMode.name
    this[GALLERY_COLUMNS] = gallery.columns
    this[GALLERY_IMAGE_HEIGHT] = gallery.imageHeightPercent
    this[GALLERY_UNIFORM_HEIGHT] = gallery.uniformImageHeight
    this[GALLERY_PAGE_SIZE] = gallery.pageSize
    this[GALLERY_PAGINATED] = gallery.paginated
    this[GALLERY_AUTO_HIDE_HEADER] = gallery.autoHideHeader
    this[GALLERY_ANIMATE_GIFS] = gallery.animateGifs
    this[GALLERY_TITLE_MODE] = gallery.titleMode.name
    this[GALLERY_SHOW_UPLOADER] = gallery.showUploader
    this[GALLERY_SHOW_ARTIST] = gallery.showArtist
    this[GALLERY_SHOW_TAGS] = gallery.showTags
    this[GALLERY_SHOW_SCORE] = gallery.showScore
    this[GALLERY_BOOKMARK_PLACEMENT] = gallery.bookmarkPlacement.name
    this[GALLERY_FAVORITE_PLACEMENT] = gallery.favoritePlacement.name
    remove(GALLERY_SHOW_BOOKMARK)
    remove(GALLERY_SHOW_FAVORITE)
    val pageDisplays = encodeGalleryPageDisplays(settings.galleryPageDisplays)
    if (pageDisplays == null) remove(GALLERY_PAGE_DISPLAYS) else this[GALLERY_PAGE_DISPLAYS] = pageDisplays
    this[RECENT_SEARCHES] = if (settings.recentSearches.isEmpty()) "" else JSONArray(settings.recentSearches).toString()
    this[SAVED_SEARCHES] = if (settings.savedSearches.isEmpty()) "" else JSONArray(settings.savedSearches).toString()
    if (settings.guestPreferences == null) remove(GUEST_PREFERENCES) else this[GUEST_PREFERENCES] = settings.guestPreferences
    this[PLAYBACK_LOOP] = settings.playbackLoop
    this[PLAYBACK_VOLUME] = settings.playbackVolume.coerceIn(0f, 1f)
    this[PLAYBACK_LAST_VOLUME] = settings.playbackLastVolume.coerceIn(0.01f, 1f)
    asMap().keys
        .filter { it.name.startsWith(SITE_KEY_PREFIX) }
        .forEach { remove(it) }
    for ((origin, revision) in settings.siteRevisions) {
        this[stringPreferencesKey(SITE_KEY_PREFIX + origin)] = revision
    }
}

private fun placement(value: String?): ActionPlacement =
    ActionPlacement.entries.firstOrNull { it.name == value } ?: ActionPlacement.TITLE

private fun resolveGalleryPlacement(
    explicit: String?,
    legacyPlacement: String?,
    legacyVisible: Boolean?,
): ActionPlacement = when {
    explicit != null -> placement(explicit)
    legacyVisible == false -> ActionPlacement.HIDDEN
    else -> placement(legacyPlacement)
}

private fun parseStoredPlacement(value: JSONObject, placementKey: String, legacyVisibleKey: String): ActionPlacement =
    when {
        value.has(placementKey) -> placement(value.optString(placementKey))
        value.has(legacyVisibleKey) && !value.optBoolean(legacyVisibleKey, true) -> ActionPlacement.HIDDEN
        else -> ActionPlacement.TITLE
    }

private fun parseStringList(raw: String?): List<String> =
    if (raw.isNullOrEmpty()) emptyList() else runCatching { PostJson.parseStrings(raw) }.getOrDefault(emptyList())

private fun parseGalleryPageDisplays(raw: String?): Map<GalleryPage, GalleryPageDisplay> {
    if (raw.isNullOrEmpty()) return emptyMap()
    return runCatching {
        val root = JSONObject(raw)
        buildMap {
            for (page in GalleryPage.entries) {
                val value = root.optJSONObject(page.name) ?: continue
                val entry = GalleryPageDisplay(
                    useGlobal = value.optBoolean("useGlobal", true),
                    custom = value.optJSONObject("custom")?.let(::parseGalleryDisplay),
                )
                if (entry != GalleryPageDisplay()) put(page, entry)
            }
        }
    }.getOrDefault(emptyMap())
}

private fun parseGalleryDisplay(value: JSONObject): GalleryDisplaySettings = GalleryDisplaySettings(
    layoutMode = GalleryLayoutMode.entries.firstOrNull { it.name == value.optString("layoutMode") }
        ?: GalleryLayoutMode.MASONRY,
    columns = value.optInt("columns", GalleryDisplaySettings.AUTO_COLUMNS),
    imageHeightPercent = value.optInt("imageHeightPercent", GalleryDisplaySettings.DEFAULT_IMAGE_HEIGHT_PERCENT),
    uniformImageHeight = value.optBoolean("uniformImageHeight", false),
    pageSize = value.optInt("pageSize", GalleryDisplaySettings.DEFAULT_PAGE_SIZE),
    paginated = value.optBoolean("paginated", false),
    autoHideHeader = value.optBoolean("autoHideHeader", true),
    animateGifs = value.optBoolean("animateGifs", false),
    titleMode = ThumbnailTitleMode.entries.firstOrNull { it.name == value.optString("titleMode") }
        ?: ThumbnailTitleMode.ARTIST,
    showUploader = value.optBoolean("showUploader", false),
    showArtist = value.optBoolean("showArtist", true),
    showTags = value.optBoolean("showTags", false),
    showScore = value.optBoolean("showScore", true),
    bookmarkPlacement = parseStoredPlacement(value, "bookmarkPlacement", "showBookmark"),
    favoritePlacement = parseStoredPlacement(value, "favoritePlacement", "showFavorite"),
).normalized()

private fun encodeGalleryPageDisplays(pages: Map<GalleryPage, GalleryPageDisplay>): String? {
    val overrides = pages.filterValues { it != GalleryPageDisplay() }
    if (overrides.isEmpty()) return null
    val root = JSONObject()
    for ((page, entry) in overrides) {
        val value = JSONObject().put("useGlobal", entry.useGlobal)
        entry.custom?.let { value.put("custom", encodeGalleryDisplay(it)) }
        root.put(page.name, value)
    }
    return root.toString()
}

private fun encodeGalleryDisplay(display: GalleryDisplaySettings): JSONObject = JSONObject()
    .put("layoutMode", display.layoutMode.name)
    .put("columns", display.columns)
    .put("imageHeightPercent", display.imageHeightPercent)
    .put("uniformImageHeight", display.uniformImageHeight)
    .put("pageSize", display.pageSize)
    .put("paginated", display.paginated)
    .put("autoHideHeader", display.autoHideHeader)
    .put("animateGifs", display.animateGifs)
    .put("titleMode", display.titleMode.name)
    .put("showUploader", display.showUploader)
    .put("showArtist", display.showArtist)
    .put("showTags", display.showTags)
    .put("showScore", display.showScore)
    .put("bookmarkPlacement", display.bookmarkPlacement.name)
    .put("favoritePlacement", display.favoritePlacement.name)

internal class SettingsRepository private constructor(context: Context) {
    private val dataStore = context.applicationContext.settingsDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private val diskWrites = Mutex()
    private val lock = Any()
    private val _settings = MutableStateFlow(
        runBlocking { dataStore.data.first().toAppSettings() }
    )
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        scope.launch {
            for (request in writes) {
                try {
                    diskWrites.withLock { dataStore.edit { it.writeAppSettings(_settings.value) } }
                } catch (_: Exception) {
                    // Keep the in-memory settings usable if storage is temporarily unavailable.
                }
            }
        }
    }

    fun edit(transform: (AppSettings) -> AppSettings) {
        synchronized(lock) {
            val next = transform(_settings.value)
            _settings.value = next
            writes.trySend(Unit)
        }
    }

    fun setThemeMode(mode: Int) {
        edit { it.copy(themeMode = mode) }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun setActiveSite(site: Site) = edit { it.copy(activeSite = site) }

    fun setDemoTheme(theme: String) = edit { it.copy(demoTheme = theme) }

    fun setBottomBarBlur(enabled: Boolean) = edit { it.copy(bottomBarBlur = enabled) }
    fun setBottomBarShowLabels(enabled: Boolean) = edit { it.copy(bottomBarShowLabels = enabled) }
    fun setShowBottomBar(enabled: Boolean) = edit { it.copy(showBottomBar = enabled) }
    fun setShowNotes(enabled: Boolean) = edit { it.copy(showNotes = enabled) }

    fun setRecordBrowsingHistory(enabled: Boolean) = edit { it.copy(recordBrowsingHistory = enabled) }

    fun setCornerRadiusScale(scale: Float) = edit { it.copy(cornerRadiusScale = scale) }

    fun setPlaybackLoop(enabled: Boolean) = edit { it.copy(playbackLoop = enabled) }

    fun setPlaybackVolume(volume: Float, lastVolume: Float) =
        edit { it.copy(playbackVolume = volume, playbackLastVolume = lastVolume) }

    suspend fun recentSearches(site: Site, account: String? = null): List<String> =
        parseStringList(dataStore.data.first()[scopedKey(RECENT_SEARCHES_SCOPE, site, account)])

    suspend fun setRecentSearches(site: Site, account: String? = null, queries: List<String>) {
        dataStore.edit { preferences ->
            preferences[scopedKey(RECENT_SEARCHES_SCOPE, site, account)] = JSONArray(queries).toString()
        }
    }

    suspend fun savedSearches(site: Site, account: String? = null): List<String> =
        parseStringList(dataStore.data.first()[scopedKey(SAVED_SEARCHES_SCOPE, site, account)])

    suspend fun setSavedSearches(site: Site, account: String? = null, queries: List<String>) {
        dataStore.edit { preferences ->
            preferences[scopedKey(SAVED_SEARCHES_SCOPE, site, account)] = JSONArray(queries).toString()
        }
    }

    suspend fun localPreferences(site: Site, account: String? = null): String? =
        dataStore.data.first()[scopedKey(LOCAL_PREFERENCES_SCOPE, site, account)]

    suspend fun setLocalPreferences(site: Site, account: String? = null, raw: String?) {
        dataStore.edit { preferences ->
            val key = scopedKey(LOCAL_PREFERENCES_SCOPE, site, account)
            if (raw == null) preferences.remove(key) else preferences[key] = raw
        }
    }

    suspend fun allBackupSavedSearches(site: Site): List<String> {
        val prefix = scopedKey(SAVED_SEARCHES_SCOPE, site, null).name
        // A Backup has one saved-search list per Site, shared across its local scopes.
        return dataStore.data.first().asMap().entries.asSequence()
            .filter { it.key.name.startsWith(prefix) }
            .sortedBy { it.key.name }
            .flatMap { parseStringList(it.value as? String) }
            .distinct()
            .toList()
    }

    suspend fun readBackupSettings(): BackupSettings {
        val preferences = dataStore.data.first()
        val guests = buildMap {
            for (site in Site.entries) {
                val raw = preferences[scopedKey(LOCAL_PREFERENCES_SCOPE, site, null)] ?: continue
                put(site, decodeLocalSitePreferences(raw, site))
            }
        }
        return BackupSettings.fromAppSettings(_settings.value, guests)
    }

    suspend fun restoreBackupPreferences(backup: BackupSettings?, savedSearches: Map<Site, BackupSavedSearches>) {
        diskWrites.withLock {
            val before = _settings.value
            dataStore.edit { preferences ->
                if (backup != null) {
                    preferences.writeAppSettings(backup.applyTo(before))
                    for (site in Site.entries) {
                        val key = scopedKey(LOCAL_PREFERENCES_SCOPE, site, null)
                        val guest = backup.guestPreferences[site]
                        if (guest == null) preferences.remove(key)
                        else preferences[key] = encodeSitePreferences(guest).put("name", guest.name).toString()
                    }
                }
                for ((site, searches) in savedSearches) {
                    val key = scopedKey(SAVED_SEARCHES_SCOPE, site, searches.scope)
                    preferences[key] = JSONArray(searches.queries).toString()
                }
            }
            if (backup != null) synchronized(lock) {
                val current = _settings.value
                _settings.value = backup.applyTo(current)
                if (current != before) writes.trySend(Unit)
            }
        }
    }

    fun acceptSite(origin: String, revision: String) =
        edit { it.copy(siteRevisions = it.siteRevisions + (origin to revision)) }

    companion object {
        @Volatile
        private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext).also { instance = it }
            }
    }
}
