package net.exyz.app.model

internal data class UserProfile(
    val id: Long,
    val name: String,
    val createdAt: String? = null,
    val isBanned: Boolean = false,
    val avatarId: Long? = null,
    val about: String = "",
    val artInfo: String = "",
    val uploadCount: Long? = null,
    val commentCount: Long? = null,
    val favoriteCount: Long? = null,
)
