package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeClient
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.Site
import net.exyz.app.model.SiteCapabilities
import net.exyz.app.model.SitePreferences
import org.json.JSONObject
import java.io.IOException

internal fun Throwable.isAccessRefusal(): Boolean =
    this is BridgeException.Auth || this is BridgeException.Denied ||
        (this is IOException && this !is BridgeException && (message == "auth" || message == "denied"))

internal data class FetchedPreferences(
    val value: SitePreferences,
    val origin: FilterPolicyOrigin,
) {
    val filterOnly: Boolean get() = origin == FilterPolicyOrigin.CONFIRMED_CACHE
}

internal class PreferencesGateway(
    private val site: Site,
    private val readLocal: suspend (Site) -> SitePreferences,
    private val writeLocal: suspend (Site, SitePreferences) -> Unit,
    private val capabilities: SiteCapabilities = site.capabilities,
    private val fetchRemote: suspend (Site, Credentials) -> SitePreferences,
    private val saveRemote: suspend (Site, Credentials, SitePreferences, SitePreferences) -> SitePreferences,
    private val readConfirmed: suspend (Site, Credentials) -> SitePreferences? = { _, _ -> null },
    private val writeConfirmed: suspend (Site, Credentials, SitePreferences?, Long) -> Unit = { _, _, _, _ -> },
) {
    constructor(site: Site, store: SettingsRepository, nativeClient: NativeClient) : this(
        site = site,
        readLocal = { localSite ->
            store.localPreferences(localSite)?.let { decodeLocalSitePreferences(it, localSite) } ?: SitePreferences()
        },
        writeLocal = { localSite, updated ->
            store.setLocalPreferences(localSite, raw = encodeSitePreferences(updated).toString())
        },
        fetchRemote = { remoteSite, auth -> fetchRemotePreferences(nativeClient, remoteSite, auth) },
        saveRemote = { remoteSite, auth, before, updated ->
            saveRemotePreferences(nativeClient, remoteSite, auth, before, updated)
        },
        readConfirmed = { localSite, auth ->
            val scope = auth.accountScope()
            val raw = scope?.let { store.confirmedFilters(localSite, it) }
            raw?.let {
                try {
                    val json = Json.parseToJsonElement(it).jsonObject
                    val id = json["id"]?.jsonPrimitive?.longOrNull
                    val safe = json["safe"]?.jsonPrimitive?.booleanOrNull
                    val blocked = json["blocked"]?.jsonPrimitive?.contentOrNull
                    val rawBlockAuthors = json["blockAuthors"]
                    val blockAuthors = if (rawBlockAuthors == null) false
                    else rawBlockAuthors.jsonPrimitive.booleanOrNull ?: return@let null
                    if (id == null || safe == null || blocked == null) null
                    else SitePreferences(id = id, safe = safe, blocked = blocked, blockAuthors = blockAuthors)
                } catch (_: Exception) { null }
            }
        },
        writeConfirmed = { localSite, auth, value, request ->
            auth.accountScope()?.let { scope ->
                val raw = if (value == null) null else buildJsonObject {
                    put("id", JsonPrimitive(value.id))
                    put("safe", JsonPrimitive(value.safe))
                    put("blocked", JsonPrimitive(value.blocked))
                    put("blockAuthors", JsonPrimitive(value.blockAuthors))
                }.toString()
                store.setConfirmedFilters(localSite, scope, raw, request)
            }
        },
    )

    suspend fun fetch(auth: Credentials, allowOfflineFallback: Boolean = true): SitePreferences =
        fetchWithOrigin(auth, allowOfflineFallback).value

    suspend fun fetchWithOrigin(auth: Credentials, allowOfflineFallback: Boolean = true): FetchedPreferences =
        withContext(Dispatchers.IO) {
            if (!usesRemotePreferences(auth)) {
                return@withContext FetchedPreferences(
                    value = readLocal(site).withSupportedAvatar(),
                    origin = FilterPolicyOrigin.GUEST_LOCAL,
                )
            }
            val request = SettingsRepository.nextFilterRequest()
            val settings = try {
                remotePreferences(auth, request) { fetchRemote(site, auth) }
            } catch (error: IOException) {
                if (
                    !allowOfflineFallback ||
                    (error is BridgeException && error !is BridgeException.Network) ||
                    error.isPermanentBridgeError()
                ) {
                    throw error
                }
                val cached = readConfirmed(site, auth)
                    ?.takeIf { it.id > 0 && (auth.accountId == null || auth.accountId == it.id.toString()) }
                    ?: throw error
                return@withContext FetchedPreferences(
                    value = cached.filterPolicy(),
                    origin = FilterPolicyOrigin.CONFIRMED_CACHE,
                )
            }
            writeConfirmed(site, auth, settings.filterPolicy(), request)
            FetchedPreferences(value = settings, origin = FilterPolicyOrigin.REMOTE_CONFIRMED)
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
            val request = SettingsRepository.nextFilterRequest()
            val confirmed = remotePreferences(auth, request) {
                val saved = saveRemote(site, auth, before.withSupportedAvatar(), normalized)
                if (saved.id != before.id) throw BridgeException.Auth()
                saved
            }
            writeConfirmed(site, auth, confirmed.filterPolicy(), request)
            confirmed
        }

    private suspend inline fun remotePreferences(auth: Credentials, request: Long, load: () -> SitePreferences): SitePreferences {
        try {
            val settings = load()
            currentCoroutineContext().ensureActive()
            if (settings.id <= 0 || auth.accountId?.let { it != settings.id.toString() } == true) {
                throw BridgeException.Auth()
            }
            return settings.withSupportedAvatar()
        } catch (error: IOException) {
            if (error.isAccessRefusal()) {
                currentCoroutineContext().ensureActive()
                // Finish a received refusal even if the session closes during the disk edit.
                try {
                    withContext(NonCancellable) { writeConfirmed(site, auth, null, request) }
                } catch (storage: IOException) {
                    error.addSuppressed(storage)
                }
            }
            throw error
        }
    }

    private fun SitePreferences.filterPolicy() =
        SitePreferences(id = id, safe = safe, blocked = blocked, blockAuthors = blockAuthors)

    private fun usesRemotePreferences(auth: Credentials) = auth.isSignedIn && capabilities.remotePreferences

    private fun SitePreferences.withSupportedAvatar() =
        if (capabilities.avatars || avatar == null) this else copy(avatar = null)
}

private suspend fun fetchRemotePreferences(
    nativeClient: NativeClient,
    site: Site,
    auth: Credentials,
): SitePreferences =
    BridgeJson.decodeFromJsonElement<WireSettingsDto>(
        nativeClient.request(site, wireOperation("settings"), auth.username, auth.key),
    ).toPreferences()

private suspend fun saveRemotePreferences(
    nativeClient: NativeClient,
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
    val op = wireOperation("save_settings", wireFields(
        "id" to JsonPrimitive(before.id),
        "changes" to changes,
    ))
    val saved = BridgeJson.decodeFromJsonElement<WireSettingsDto>(
        nativeClient.request(site, op, auth.username, auth.key),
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
    val json = JSONObject(raw)
    require(!json.has("blacklisted_tags") || json.opt("blacklisted_tags") is String)
    require(!json.has("blacklist_users") || json.opt("blacklist_users") is Boolean)
    require(!json.has("enable_safe_mode") || json.opt("enable_safe_mode") is Boolean)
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
