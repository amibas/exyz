package net.exyz.app.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.CardActions
import net.exyz.app.model.DEFAULT_CORNER_RADIUS_SCALE
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.VideoQuality
import net.exyz.app.model.Post
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.normalizeCornerRadiusScale
import org.json.JSONArray

class LocalStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadBookmarks(): List<Post> = PostJson.decodeList(prefs.getString(KEY_BOOKMARKS, null))

    fun saveBookmarks(posts: List<Post>) {
        prefs.edit().putString(KEY_BOOKMARKS, PostJson.encodeList(posts)).apply()
    }

    fun loadRecentSearches(): List<String> = loadSearches(KEY_RECENT_SEARCHES)

    fun saveRecentSearches(queries: List<String>) = saveSearches(KEY_RECENT_SEARCHES, queries)

    internal fun loadSavedSearches(): List<String> = loadSearches(KEY_SAVED_SEARCHES)

    internal fun saveSavedSearches(queries: List<String>) = saveSearches(KEY_SAVED_SEARCHES, queries)

    private fun loadSearches(key: String): List<String> {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            PostJson.parseStrings(raw)
        } catch (_: org.json.JSONException) {
            emptyList()
        }
    }

    private fun saveSearches(key: String, queries: List<String>) {
        prefs.edit().putString(key, JSONArray(queries).toString()).apply()
    }

    internal fun loadCardActions(): CardActions {
        fun placement(key: String): ActionPlacement {
            val value = prefs.getString(key, null)
            return ActionPlacement.entries.firstOrNull { it.name == value } ?: ActionPlacement.TITLE
        }
        return CardActions(placement(KEY_BOOKMARK_ACTION), placement(KEY_FAVORITE_ACTION))
    }

    internal fun saveCardActions(actions: CardActions) {
        prefs.edit().putString(KEY_BOOKMARK_ACTION, actions.bookmark.name)
            .putString(KEY_FAVORITE_ACTION, actions.favorite.name).apply()
    }

    internal fun loadDownloadPreferences(): DownloadPreferences {
        val storedMax = prefs.getInt(KEY_DOWNLOAD_MAX_CONCURRENT, DownloadPreferences.DEFAULT_MAX_CONCURRENT)
        val maxConcurrent = DownloadPreferences.MAX_CONCURRENT_OPTIONS.firstOrNull { it == storedMax }
            ?: DownloadPreferences.DEFAULT_MAX_CONCURRENT
        return DownloadPreferences(
            maxConcurrent = maxConcurrent,
            location = prefs.getString(KEY_DOWNLOAD_LOCATION, null)
                ?.let { stored -> DownloadLocation.entries.firstOrNull { it.name == stored } }
                ?: DownloadLocation.DOWNLOADS,
            wifiOnly = prefs.getBoolean(KEY_DOWNLOAD_WIFI_ONLY, false),
            showNotification = prefs.getBoolean(KEY_DOWNLOAD_NOTIFICATION, true),
        )
    }

    internal fun saveDownloadPreferences(preferences: DownloadPreferences) {
        prefs.edit()
            .putInt(KEY_DOWNLOAD_MAX_CONCURRENT, preferences.maxConcurrent)
            .putString(KEY_DOWNLOAD_LOCATION, preferences.location.name)
            .putBoolean(KEY_DOWNLOAD_WIFI_ONLY, preferences.wifiOnly)
            .putBoolean(KEY_DOWNLOAD_NOTIFICATION, preferences.showNotification)
            .apply()
    }

    internal fun loadTagDisplay() = TagDisplay(
        grouped = prefs.getBoolean("group_tags", true),
        expanded = prefs.getBoolean("expand_tags", true),
        counts = prefs.getBoolean("tag_counts", true),
        actions = prefs.getBoolean("tag_actions", true),
        colors = prefs.getBoolean("tag_colors", true),
    )

    internal fun saveTagDisplay(display: TagDisplay) {
        prefs.edit().putBoolean("group_tags", display.grouped)
            .putBoolean("expand_tags", display.expanded)
            .putBoolean("tag_counts", display.counts)
            .putBoolean("tag_actions", display.actions)
            .putBoolean("tag_colors", display.colors).apply()
    }

    fun loadMediaPreferences(): MediaPreferences = MediaPreferences(
        image = prefs.getString(KEY_IMAGE_QUALITY, null)
            ?.let { stored -> ImageQuality.entries.firstOrNull { it.name == stored } }
            ?: ImageQuality.SAMPLE,
        video = prefs.getString(KEY_VIDEO_QUALITY, null)
            ?.let { stored -> VideoQuality.entries.firstOrNull { it.name == stored } }
            ?: VideoQuality.AUTO,
        fullscreenOrientation = prefs.getString(KEY_FULLSCREEN_ORIENTATION, null)
            ?.let { stored -> FullscreenOrientation.entries.firstOrNull { it.name == stored } }
            ?: FullscreenOrientation.LANDSCAPE,
    )

    fun saveMediaPreferences(preferences: MediaPreferences) {
        prefs.edit()
            .putString(KEY_IMAGE_QUALITY, preferences.image.name)
            .putString(KEY_VIDEO_QUALITY, preferences.video.name)
            .putString(KEY_FULLSCREEN_ORIENTATION, preferences.fullscreenOrientation.name)
            .apply()
    }

    internal fun checkForUpdatesOnStartup(): Boolean = prefs.getBoolean(KEY_CHECK_UPDATES_ON_STARTUP, false)

    internal fun setCheckForUpdatesOnStartup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHECK_UPDATES_ON_STARTUP, enabled).apply()
    }

    fun themeMode(): Int = prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_YES)

    fun cornerRadiusScale(): Float = normalizeCornerRadiusScale(
        prefs.getFloat(KEY_CORNER_RADIUS_SCALE, DEFAULT_CORNER_RADIUS_SCALE)
    )

    fun setCornerRadiusScale(scale: Float) {
        prefs.edit().putFloat(KEY_CORNER_RADIUS_SCALE, normalizeCornerRadiusScale(scale)).apply()
    }

    fun demoTheme(): String = prefs.getString(KEY_DEMO_THEME, null) ?: "E621"

    fun setDemoTheme(theme: String) {
        prefs.edit().putString(KEY_DEMO_THEME, theme).apply()
    }

    fun bottomBarBlur(): Boolean = prefs.getBoolean(KEY_BOTTOM_BAR_BLUR, false)

    fun setBottomBarBlur(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BOTTOM_BAR_BLUR, enabled).apply()
    }

    fun setThemeMode(mode: Int) {
        prefs.edit().putInt("theme_mode", mode).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun loadSafeOnly(): Boolean = prefs.getBoolean(KEY_SAFE_ONLY, true)

    fun saveSafeOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SAFE_ONLY, enabled).apply()
    }

    private companion object {
        const val PREFS_NAME = "e621_local"
        const val KEY_BOOKMARKS = "bookmarks"
        const val KEY_RECENT_SEARCHES = "recent_searches"
        const val KEY_SAVED_SEARCHES = "saved_searches"
        const val KEY_SAFE_ONLY = "safe_only"
        const val KEY_CHECK_UPDATES_ON_STARTUP = "check_updates_on_startup"
        const val KEY_DEMO_THEME = "demo_theme"
        const val KEY_CORNER_RADIUS_SCALE = "corner_radius_scale"
        const val KEY_BOTTOM_BAR_BLUR = "bottom_bar_blur"
        const val KEY_BOOKMARK_ACTION = "card_bookmark"
        const val KEY_FAVORITE_ACTION = "card_favorite"
        const val KEY_IMAGE_QUALITY = "image_quality"
        const val KEY_VIDEO_QUALITY = "video_quality"
        const val KEY_FULLSCREEN_ORIENTATION = "fullscreen_orientation"
        const val KEY_DOWNLOAD_MAX_CONCURRENT = "download_max_concurrent"
        const val KEY_DOWNLOAD_LOCATION = "download_location"
        const val KEY_DOWNLOAD_WIFI_ONLY = "download_wifi_only"
        const val KEY_DOWNLOAD_NOTIFICATION = "download_notification"
    }
}
