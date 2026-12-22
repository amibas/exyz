package net.exyz.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.exyz.app.NativeClient
import net.exyz.app.model.Site
import net.exyz.app.model.SiteCapabilities
import net.exyz.app.model.SitePreferences
import org.json.JSONObject
import java.io.IOException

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
        if (settings.id <= 0 || auth.accountId?.let { it != settings.id.toString() } == true) throw IOException("auth")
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
    decodeRemote(JSONObject(NativeClient.request(site, "settings", "", 0, auth.username, auth.key)))

private suspend fun saveRemotePreferences(
    site: Site,
    auth: Credentials,
    before: SitePreferences,
    updated: SitePreferences,
): SitePreferences {
    val old = encodeSitePreferences(before)
    val values = encodeSitePreferences(updated)
    val changes = JSONObject()
    for (field in values.keys()) {
        if (values.get(field) != old.get(field)) changes.put(field, values.get(field))
    }
    currentCoroutineContext().ensureActive()
    val body = JSONObject().put("id", before.id).put("changes", changes)
    val saved = decodeRemote(
        JSONObject(NativeClient.request(site, "save_settings", body.toString(), 0, auth.username, auth.key)),
    )
    val confirmed = encodeSitePreferences(saved)
    if (changes.keys().asSequence().any { confirmed.get(it) != changes.get(it) }) {
        throw IOException("bad_request")
    }
    return saved
}

private fun decodeRemote(json: JSONObject) = SitePreferences(
    id = json.optLong("id"), name = json.optString("name"),
    avatar = json.optLong("avatar_id").takeIf { it > 0 },
    about = json.getString("profile_about"), artInfo = json.getString("profile_artinfo"),
    blocked = json.getString("blacklisted_tags"), blockAuthors = json.getBoolean("blacklist_users"),
    safe = json.getBoolean("enable_safe_mode"), threshold = json.getInt("comment_threshold"),
    hideComments = json.getBoolean("hide_comments"),
    collapseDescription = json.getBoolean("description_collapsed_initially"),
    showStats = json.getBoolean("show_post_statistics"),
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
