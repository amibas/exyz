package net.exyz.app.model

import java.util.Locale

/** A locally stored, Site-scoped subscription to an artist tag. */
data class ArtistSubscription(
    val site: Site,
    val artistTag: String,
    val createdAt: Long,
    val lastSeenPostId: Long? = null,
    val readPostIds: Set<Long> = emptySet(),
) {
    // Local write identity only. Backup content and UI equality are independent of this token.
    internal var generation: String = ""
}

/** Unread Post IDs and per-artist unread counts derived from currently visible subscription Posts. */
data class SubscriptionUnreadState(
    val newPostIds: Set<Long> = emptySet(),
    val countsByArtist: Map<String, Int> = emptyMap(),
) {
    val totalNewPosts: Int get() = newPostIds.size
}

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

internal val artistSubscriptionOrder = compareByDescending<ArtistSubscription> { it.createdAt }.thenBy { it.artistTag }

/** Combines a single Site's subscriptions by normalized tag, preserving the unread watermark. */
internal fun mergeArtistSubscriptionSnapshots(items: Sequence<ArtistSubscription>): List<ArtistSubscription> {
    val byTag = HashMap<String, ArtistSubscription>()
    for (item in items) {
        val tag = normalizeArtistTag(item.artistTag)
        val previous = byTag[tag]
        val next = if (previous == null) {
            if (tag == item.artistTag) item else item.copy(artistTag = tag)
        } else {
            val watermark = previous.lastSeenPostId
            val candidate = item.lastSeenPostId
            val latest = if (watermark == null || candidate != null && candidate > watermark) candidate else watermark
            previous.copy(createdAt = minOf(previous.createdAt, item.createdAt), lastSeenPostId = latest,
                readPostIds = (previous.readPostIds + item.readPostIds).filterTo(mutableSetOf()) { latest == null || it > latest })
        }
        byTag[tag] = next
    }
    return byTag.values.sortedWith(artistSubscriptionOrder)
}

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

fun formatUnreadCount(count: Int): String = if (count > 99) "99+" else count.toString()

/**
 * Computes unread Posts and per-artist counts from the persisted baseline and individual read IDs.
 * Subscriptions without an established baseline never mark backlog Posts as unread.
 */
fun computeSubscriptionUnread(
    subscriptions: List<ArtistSubscription>,
    visiblePosts: List<Post>,
): SubscriptionUnreadState {
    if (subscriptions.isEmpty() || visiblePosts.isEmpty()) return SubscriptionUnreadState()
    val records = subscriptions.associateBy { it.artistTag }

    val newPosts = LinkedHashSet<Long>()
    val counts = HashMap<String, Int>()
    for (post in visiblePosts) {
        for (artist in eligibleArtistTags(post.artists)) {
            val record = records[artist] ?: continue
            val lastSeen = record.lastSeenPostId ?: continue
            if (post.site == record.site && post.id > lastSeen && post.id !in record.readPostIds) {
                newPosts.add(post.id)
                counts[artist] = (counts[artist] ?: 0) + 1
            }
        }
    }
    return SubscriptionUnreadState(newPosts, counts)
}

/**
 * Computes initial `lastSeenPostId` seeds for newly subscribed artists whose baseline is still `null`.
 * On the All feed, quiet artists with no Posts on the first page inherit the site-wide `feedMaxId` so
 * older works never falsely light up while any newly published Post (`id > feedMaxId`) is marked NEW.
 */
fun baselineSeedsForLoadedFeed(
    subscriptions: List<ArtistSubscription>,
    loadedPosts: List<Post>,
    selectedArtist: String?,
): Map<String, Long> {
    if (loadedPosts.isEmpty()) return emptyMap()
    val unseeded = subscriptions.filter { it.lastSeenPostId == null }
    if (unseeded.isEmpty()) return emptyMap()

    val maxByArtist = maxPostIdByArtist(loadedPosts)
    if (selectedArtist != null) {
        val target = unseeded.firstOrNull { it.artistTag == selectedArtist } ?: return emptyMap()
        val artistMax = maxByArtist[target.artistTag] ?: return emptyMap()
        return mapOf(target.artistTag to artistMax)
    }

    val feedMaxId = loadedPosts.maxOf { it.id }
    val seeds = LinkedHashMap<String, Long>(unseeded.size)
    for (sub in unseeded) {
        seeds[sub.artistTag] = maxByArtist[sub.artistTag] ?: feedMaxId
    }
    return seeds
}

private fun maxPostIdByArtist(posts: List<Post>): Map<String, Long> {
    val result = HashMap<String, Long>()
    for (post in posts) {
        for (artist in eligibleArtistTags(post.artists)) {
            val prev = result[artist]
            if (prev == null || post.id > prev) result[artist] = post.id
        }
    }
    return result
}
