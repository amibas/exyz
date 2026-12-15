package net.exyz.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.Native
import net.exyz.app.model.SitePreferences
import org.json.JSONObject
import java.io.IOException

internal class PreferencesGateway(context: Context) {
    private val local = context.getSharedPreferences("e621_preferences", Context.MODE_PRIVATE)

    fun guest(): SitePreferences = local.getString("guest", null)?.let { decode(JSONObject(it)) } ?: SitePreferences()

    suspend fun fetch(auth: Credentials): SitePreferences = withContext(Dispatchers.IO) {
        decode(JSONObject(Native.request("settings", "", 0, auth.username, auth.key)))
    }

    suspend fun save(auth: Credentials, before: SitePreferences, updated: SitePreferences): SitePreferences =
        withContext(Dispatchers.IO) {
            val values = encode(updated)
            if (!auth.isSignedIn) {
                if (!local.edit().putString("guest", values.toString()).commit()) throw IOException("storage")
                return@withContext updated
            }
            require(before.id > 0 && before.id == updated.id)
            val old = encode(before)
            val changes = JSONObject()
            for (field in values.keys()) {
                if (values.get(field) != old.get(field)) changes.put(field, values.get(field))
            }
            val body = JSONObject().put("id", before.id).put("changes", changes)
            val saved = decode(JSONObject(Native.request("save_settings", body.toString(), 0, auth.username, auth.key)))
            val confirmed = encode(saved)
            if (changes.keys().asSequence().any { confirmed.get(it) != changes.get(it) }) throw IOException("bad_request")
            saved
        }

    private fun encode(p: SitePreferences) = JSONObject()
        .put("avatar_id", p.avatar ?: JSONObject.NULL)
        .put("profile_about", p.about).put("profile_artinfo", p.artInfo)
        .put("blacklisted_tags", p.blocked).put("blacklist_users", p.blockAuthors)
        .put("enable_safe_mode", p.safe).put("comment_threshold", p.threshold)
        .put("hide_comments", p.hideComments).put("description_collapsed_initially", p.collapseDescription)
        .put("show_post_statistics", p.showStats)

    private fun decode(json: JSONObject) = SitePreferences(
        id = json.optLong("id"), name = json.optString("name"),
        avatar = json.optLong("avatar_id").takeIf { it > 0 },
        about = json.getString("profile_about"), artInfo = json.getString("profile_artinfo"),
        blocked = json.getString("blacklisted_tags"), blockAuthors = json.getBoolean("blacklist_users"),
        safe = json.getBoolean("enable_safe_mode"), threshold = json.getInt("comment_threshold"),
        hideComments = json.getBoolean("hide_comments"), collapseDescription = json.getBoolean("description_collapsed_initially"),
        showStats = json.getBoolean("show_post_statistics"),
    )
}
