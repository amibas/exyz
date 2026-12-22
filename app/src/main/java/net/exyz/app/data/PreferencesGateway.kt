package net.exyz.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeClient
import net.exyz.app.model.Site
import net.exyz.app.model.SiteCapabilities
import net.exyz.app.model.SitePreferences
import org.json.JSONObject

internal class PreferencesGateway(
    private val site: Site,
    private val readLocal: suspend (Site) -> SitePreferences,
    private val writeLocal: suspend (Site, SitePreferences) -> Unit,
    private val capabilities: SiteCapabilities = site.capabilities,
    private val fetchRemote: suspend (Site, Credentials) -> SitePreferences = ::fetchRemotePreferences,
    private val saveRemote: suspend (Site, Credentials, SitePreferences, SitePreferences) -> SitePreferences =
        ::saveRemotePreferences,
) {
    constructor(context: Context, site: Site) : this(site, SettingsRepository.get(context))

    private constructor(site: Site, store: SettingsRepository) : this(
        site = site,
        readLocal = { localSite ->
            store.localPreferences(localSite)?.let { decodeLocalSitePreferences(it, localSite) } ?: SitePreferences()
        },
        writeLocal = { localSite, updated ->
            store.setLocalPreferences(localSite, raw = encodeSitePreferences(updated).toString())
        },
    )

    suspend fun fetch(auth: Credentials): SitePreferences = withContext(Dispatchers.IO) {
        if (!usesRemotePreferences(auth)) return@withContext readLocal(site).withSupportedAvatar()
        val settings = fetchRemote(site, auth)
        if (settings.id <= 0 || auth.accountId?.let { it != settings.id.toString() } == true) throw BridgeException.Auth()
        settings.withSupportedAvatar()
    }

    suspend fun save(auth: Credentials, before: SitePreferences, updated: SitePreferences): SitePreferences =
        withContext(Dispatchers.IO) {
            val normalized = updated.withSupportedAvatar()
            if (!usesRemotePreferences(auth)) {
                currentCoroutineContext().ensureActive()
                writeLocal(site, normalized)
                return@withContext normalized
            }
            require(before.id > 0 && before.id == normalized.id)
            saveRemote(site, auth, before.withSupportedAvatar(), normalized).withSupportedAvatar()
        }

    private fun usesRemotePreferences(auth: Credentials) = auth.isSignedIn && capabilities.remotePreferences

    private fun SitePreferences.withSupportedAvatar() =
        if (capabilities.avatars || avatar == null) this else copy(avatar = null)
}

private suspend fun fetchRemotePreferences(site: Site, auth: Credentials): SitePreferences =
    BridgeJson.decodeFromString<WireSettingsDto>(NativeClient.request(site, "settings", "", 0, auth.username, auth.key))
        .toPreferences()

private suspend fun saveRemotePreferences(
    site: Site,
    auth: Credentials,
    before: SitePreferences,
    updated: SitePreferences,
): SitePreferences {
    val old = encodeSitePreferences(before)
    val values = encodeSitePreferences(updated)
    val changes = buildJsonObject {
        for (field in values.keys()) {
            if (values.get(field) != old.get(field)) {
                val value = values.get(field)
                put(field, when (value) {
                    null, JSONObject.NULL -> JsonNull
                    is Boolean -> JsonPrimitive(value)
                    is Number -> JsonPrimitive(value)
                    else -> JsonPrimitive(value.toString())
                })
            }
        }
    }
    currentCoroutineContext().ensureActive()
    val body = buildJsonObject {
        put("id", kotlinx.serialization.json.JsonPrimitive(before.id))
        put("changes", changes)
    }
    val saved = BridgeJson.decodeFromString<WireSettingsDto>(
        NativeClient.request(site, "save_settings", body.toString(), 0, auth.username, auth.key),
    ).toPreferences()
    val confirmed = encodeSitePreferences(saved)
    if (changes.keys.any { key ->
            val expected = changes.getValue(key)
            val actual = confirmed.opt(key)?.takeUnless { it === JSONObject.NULL }
            val expectedValue = if (expected == JsonNull) null else expected.jsonPrimitive.content
            expectedValue != actual?.toString()
        }) {
        throw BridgeException.BadRequest("Site did not accept preference changes")
    }
    return saved
}

private fun WireSettingsDto.toPreferences() = SitePreferences(
    id = id,
    name = name,
    avatar = avatarId?.takeIf { it > 0 },
    about = profileAbout,
    artInfo = profileArtinfo,
    blocked = blacklistedTags,
    blockAuthors = blacklistUsers,
    safe = enableSafeMode,
    threshold = commentThreshold,
    hideComments = hideComments,
    collapseDescription = descriptionCollapsedInitially,
    showStats = showPostStatistics,
)

internal fun encodeSitePreferences(p: SitePreferences) = JSONObject()
    .put("avatar_id", p.avatar ?: JSONObject.NULL)
    .put("profile_about", p.about).put("profile_artinfo", p.artInfo)
    .put("blacklisted_tags", p.blocked).put("blacklist_users", p.blockAuthors)
    .put("enable_safe_mode", p.safe).put("comment_threshold", p.threshold)
    .put("hide_comments", p.hideComments).put("description_collapsed_initially", p.collapseDescription)
    .put("show_post_statistics", p.showStats)

internal fun decodeLocalSitePreferences(raw: String, site: Site): SitePreferences {
    val defaults = SitePreferences()
    val json = try {
        JSONObject(raw)
    } catch (_: org.json.JSONException) {
        return defaults
    }
    return SitePreferences(
        id = 0,
        name = json.optString("name", ""),
        avatar = if (site.capabilities.avatars) json.optLong("avatar_id", 0).takeIf { it > 0 } else null,
        about = json.optString("profile_about", defaults.about),
        artInfo = json.optString("profile_artinfo", defaults.artInfo),
        blocked = json.optString("blacklisted_tags", defaults.blocked),
        blockAuthors = json.optBoolean("blacklist_users", defaults.blockAuthors),
        safe = json.optBoolean("enable_safe_mode", defaults.safe),
        threshold = json.optInt("comment_threshold", defaults.threshold),
        hideComments = json.optBoolean("hide_comments", defaults.hideComments),
        collapseDescription = json.optBoolean(
            "description_collapsed_initially",
            defaults.collapseDescription,
        ),
        showStats = json.optBoolean("show_post_statistics", defaults.showStats),
    )
}
