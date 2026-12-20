package net.exyz.app.model

import java.util.Locale

/** A local, site-scoped follow of an artist tag. */
data class ArtistSubscription(
    val site: Site,
    val artistTag: String,
    val createdAt: Long,
)

enum class ArtistTagError {
    BLANK,
    PLACEHOLDER,
    INVALID,
}

sealed interface ArtistTagValidation {
    data class Valid(val tag: String) : ArtistTagValidation
    data class Invalid(val error: ArtistTagError) : ArtistTagValidation
}

private val whitespace = Regex("\\s+")
private val validArtistTag = Regex("[a-z0-9_().'+-]+")
private val placeholderArtistTags = setOf(
    "unknown_artist",
    "anonymous_artist",
    "unknown_director",
    "anonymous_director",
)

/** Trims, lowercases, and converts whitespace runs to single underscores. */
fun normalizeArtistTag(raw: String): String =
    raw.trim().lowercase(Locale.ROOT).replace(whitespace, "_")

/** Validates and normalizes an artist tag for manual entry and persisted subscriptions. */
fun validateArtistTag(raw: String): ArtistTagValidation {
    val tag = normalizeArtistTag(raw)
    return when {
        tag.isEmpty() -> ArtistTagValidation.Invalid(ArtistTagError.BLANK)
        tag in placeholderArtistTags -> ArtistTagValidation.Invalid(ArtistTagError.PLACEHOLDER)
        !validArtistTag.matches(tag) || tag.startsWith("-") || tag.startsWith("+") ||
            tag.none { it.isLetterOrDigit() } -> ArtistTagValidation.Invalid(ArtistTagError.INVALID)
        else -> ArtistTagValidation.Valid(tag)
    }
}

fun isEligibleArtistTag(raw: String): Boolean = validateArtistTag(raw) is ArtistTagValidation.Valid
