package net.exyz.app.model

import java.util.Locale

/** A locally stored, Site-scoped subscription to an artist tag. */
data class ArtistSubscription(
    val site: Site,
    val artistTag: String,
    val createdAt: Long,
    val lastSeenPostId: Long? = null,
)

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
            previous.copy(createdAt = minOf(previous.createdAt, item.createdAt), lastSeenPostId = latest)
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
 * Computes unseen Posts and per-artist unread counts against persisted [ArtistSubscription.lastSeenPostId]
 * watermarks. Subscriptions without an established baseline (`lastSeenPostId == null`) never mark backlog
 * Posts as unread.
 */
fun computeSubscriptionUnread(
    subscriptions: List<ArtistSubscription>,
    visiblePosts: List<Post>,
    seenPostIds: Set<Long> = emptySet(),
): SubscriptionUnreadState {
    if (subscriptions.isEmpty() || visiblePosts.isEmpty()) return SubscriptionUnreadState()
    val watermarks = HashMap<String, Long>(subscriptions.size)
    for (sub in subscriptions) {
        val lastSeen = sub.lastSeenPostId ?: continue
        watermarks[sub.artistTag] = lastSeen
    }
    if (watermarks.isEmpty()) return SubscriptionUnreadState()

    val newPosts = LinkedHashSet<Long>()
    val counts = HashMap<String, Int>()
    for (post in visiblePosts) {
        if (post.id in seenPostIds) continue
        for (artist in eligibleArtistTags(post.artists)) {
            val lastSeen = watermarks[artist] ?: continue
            if (post.id > lastSeen) {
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

/**
 * Advances each matching artist's persisted watermark as far as possible across contiguous seen Posts
 * above `lastSeenPostId`, leaving still-unopened newer Posts marked NEW.
 */
fun watermarksForOpenedPost(
    post: Post,
    subscriptions: List<ArtistSubscription>,
    loadedPosts: List<Post>,
    seenPostIds: Set<Long>,
): Map<String, Long> {
    val subByTag = subscriptions.associateBy { it.artistTag }
    val postArtists = eligibleArtistTags(post.artists).filter { it in subByTag }
    if (postArtists.isEmpty()) return emptyMap()

    val effectiveSeen = seenPostIds + post.id
    val updates = LinkedHashMap<String, Long>()
    for (artist in postArtists) {
        val lastSeen = subByTag[artist]?.lastSeenPostId ?: continue
        val above = loadedPosts.asSequence()
            .filter { it.id > lastSeen && artist in eligibleArtistTags(it.artists) }
            .map { it.id }
            .distinct()
            .sorted()
            .toList()
        var candidate = lastSeen
        if (above.isEmpty()) {
            if (post.id > candidate) candidate = post.id
        } else {
            for (id in above) {
                if (id in effectiveSeen) candidate = id else break
            }
        }
        if (candidate > lastSeen) updates[artist] = candidate
    }
    return updates
}

/** Advances the given subscribed artists' watermarks to their highest observed Post ID. */
fun watermarksForArtistsRead(
    artists: Collection<String>,
    subscriptions: List<ArtistSubscription>,
    loadedPosts: List<Post>,
): Map<String, Long> {
    if (artists.isEmpty() || loadedPosts.isEmpty()) return emptyMap()
    val targetSet = artists.toSet()
    val maxByArtist = maxPostIdByArtist(loadedPosts)
    val updates = LinkedHashMap<String, Long>()
    for (sub in subscriptions) {
        if (sub.artistTag !in targetSet) continue
        val maxId = maxByArtist[sub.artistTag] ?: continue
        val current = sub.lastSeenPostId
        if (current == null || maxId > current) {
            updates[sub.artistTag] = maxId
        }
    }
    return updates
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
