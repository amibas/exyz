package net.exyz.app.model

internal data class Comment(
    val id: Long,
    val author: String,
    val authorId: Long,
    val avatarUrl: String? = null,
    val body: String,
    val createdAt: String,
    val score: Int,
    val hidden: Boolean,
    val isSticky: Boolean = false,
) {
    val canQuote: Boolean get() = !hidden && !isSticky && authorId > 0 && author.isNotBlank()
}
