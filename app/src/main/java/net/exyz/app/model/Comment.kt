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
    val warningType: String? = null,
    val updatedAt: String? = null,
    val vote: VoteDirection = VoteDirection.Unknown,
) {
    val canQuote: Boolean get() = !hidden && !isSticky && authorId > 0 && author.isNotBlank()
    fun isOwnedBy(viewerId: Long?): Boolean = viewerId != null && viewerId > 0 && authorId > 0 && authorId == viewerId
    fun canEditOrHide(viewerId: Long?): Boolean = isOwnedBy(viewerId) && !hidden && warningType == null
    fun canVote(viewerId: Long?): Boolean = id > 0 && viewerId != null && viewerId > 0 && authorId > 0 && !isOwnedBy(viewerId) &&
        !hidden && (!isSticky || vote == VoteDirection.Up || vote == VoteDirection.Down)
}
