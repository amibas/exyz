package net.exyz.app.model

internal enum class FilterPolicyOrigin {
    UNKNOWN,
    GUEST_LOCAL,
    CONFIRMED_CACHE,
    REMOTE_CONFIRMED,
}

internal data class PostFilterPolicy(
    val safe: Boolean = false,
    val blocked: String = "",
    val blockAuthors: Boolean = false,
)

internal data class SitePreferences(
    val id: Long = 0,
    val name: String = "",
    val avatar: Long? = null,
    val about: String = "",
    val artInfo: String = "",
    val blocked: String = "",
    val blockAuthors: Boolean = false,
    val safe: Boolean = false,
    val threshold: Int = -10000,
    val hideComments: Boolean = false,
    val collapseDescription: Boolean = false,
    val showStats: Boolean = true,
) {
    val rules by lazy { Blacklist(blocked) }
}

internal fun SitePreferences.toFilterPolicy() = PostFilterPolicy(
    safe = safe,
    blocked = blocked,
    blockAuthors = blockAuthors,
)
