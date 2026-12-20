package net.exyz.app.model

import java.util.Locale

/** A locally stored, Site-scoped subscription to an artist tag. */
data class ArtistSubscription(
    val site: Site,
    val artistTag: String,
    val createdAt: Long,
)

enum class ArtistTagError {
    EMPTY,
    PLACEHOLDER,
    INVALID,
}

sealed interface ArtistTagValidation {
    data class Valid(val tag: String) : ArtistTagValidation
    data class Invalid(val error: ArtistTagError) : ArtistTagValidation
}

private val whitespace = Regex("\\s+")
private val placeholderArtistTags = setOf(
    "unknown_artist",
    "anonymous_artist",
    "unknown_artist_signature",
    "conditional_dnp",
    "avoid_posting",
    "third-party_edit",
    "sound_warning",
    "epilepsy_warning",
)

/** Trims, lowercases, and converts whitespace runs to single underscores. */
fun normalizeArtistTag(raw: String): String =
    raw.trim().lowercase(Locale.ROOT).replace(whitespace, "_")

/** Validates and normalizes an artist tag for manual entry and persisted subscriptions. */
fun validateArtistTag(raw: String): ArtistTagValidation {
    val tag = normalizeArtistTag(raw)
    return when {
        tag.isEmpty() -> ArtistTagValidation.Invalid(ArtistTagError.EMPTY)
        tag in placeholderArtistTags -> ArtistTagValidation.Invalid(ArtistTagError.PLACEHOLDER)
        tag.startsWith("-") || tag.startsWith("~") ||
            ':' in tag || '*' in tag || tag.any { it.isISOControl() } ->
            ArtistTagValidation.Invalid(ArtistTagError.INVALID)
        else -> ArtistTagValidation.Valid(tag)
    }
}

fun isEligibleArtistTag(raw: String): Boolean = validateArtistTag(raw) is ArtistTagValidation.Valid

/** Returns normalized, deduplicated eligible artist tags in original order. */
fun eligibleArtistTags(artists: List<String>): List<String> =
    artists.asSequence().filter(::isEligibleArtistTag).map(::normalizeArtistTag).distinct().toList()

/** Filters out non-artist meta/placeholder tags for display when real artist tags are present. */
fun displayArtists(artists: List<String>): List<String> =
    artists.filter(::isEligibleArtistTag).ifEmpty { artists }
