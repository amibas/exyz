package net.exyz.app.model

/** Stable site identity for persisted records and the native bridge. */
enum class Site(
    val id: String,
    val title: String,
    val origin: String,
    val revision: String,
    val supportsRemotePreferences: Boolean,
    val supportsAvatars: Boolean,
) {
    E621("e621", "e621", "https://e621.net", "2026-11-02", true, true),
    BLEP("blep", "Blep", "https://blep.art", "2026-11-04", false, false);

    val host: String get() = origin.removePrefix("https://")
    val apiKeyHelp: String get() = "$origin/help/api#basics"
    fun postUrl(id: Long): String = "$origin/posts/$id"

    companion object {
        fun fromId(id: String): Site? = entries.firstOrNull { it.id == id }
    }
}
