package net.exyz.app.state

import net.exyz.app.model.Site

private val QUERY_TERMS = Regex("""(?:[^\s"]+|"(?:\\.|[^"\\])*")+|\S+""")

// Canonical values from the sorting section of https://e621.net/help/cheatsheet.
private val E621_ORDER_TAGS = listOf(
    "id", "id_desc", "id_asc",
    "hot", "score", "score_asc", "favcount", "favcount_asc",
    "comment_count", "comment_count_asc", "comment_bumped", "comment_bumped_asc", "comment", "comment_asc",
    "mpixels", "mpixels_asc", "filesize", "filesize_asc", "landscape", "portrait",
    "change", "change_asc", "duration", "duration_asc", "random",
    "created", "created_asc", "updated", "updated_asc", "note", "note_asc",
    "tagcount", "tagcount_asc", "general_tags", "general_tags_asc", "artist_tags", "artist_tags_asc",
    "contributor_tags", "contributor_tags_asc", "copyright_tags", "copyright_tags_asc",
    "character_tags", "character_tags_asc", "species_tags", "species_tags_asc",
    "invalid_tags", "invalid_tags_asc", "meta_tags", "meta_tags_asc", "lore_tags", "lore_tags_asc", "md5", "md5_asc",
)

// Canonical values from the sorting section of https://blep.art/help/cheatsheet.
private val BLEP_ORDER_TAGS = listOf(
    "random", "hot", "pending",
    "general_tags", "general_tags_asc", "artist_tags", "artist_tags_asc",
    "contributor_tags", "contributor_tags_asc", "copyright_tags", "copyright_tags_asc",
    "character_tags", "character_tags_asc", "species_tags", "species_tags_asc",
    "invalid_tags", "invalid_tags_asc", "meta_tags", "meta_tags_asc", "lore_tags", "lore_tags_asc",
    "id", "id_desc", "id_asc", "score", "score_asc", "md5", "md5_asc",
    "favcount", "favcount_asc", "note", "note_asc", "mpixels", "mpixels_asc",
    "filesize", "filesize_asc", "tagcount", "tagcount_asc", "change", "change_asc",
    "duration", "duration_asc", "created", "created_asc", "approved", "approved_asc",
    "updated", "updated_asc", "comment", "comment_asc", "comment_bumped", "comment_bumped_asc",
    "comment_count", "comment_count_asc", "deleted", "deleted_asc", "flagged", "flagged_asc",
)

private val BOOLEAN_VALUES = listOf("true", "false")

private val E621_METATAG_VALUES = mapOf(
    "order" to E621_ORDER_TAGS,
    "rating" to listOf("s", "q", "e"),
    "type" to listOf("jpg", "png", "gif", "webp", "mp4", "webm", "swf"),
    "status" to listOf("active", "pending", "deleted", "flagged", "modqueue", "any", "all"),
    "date" to listOf("today", "yesterday", "day", "week", "month", "year", "decade", "yesterweek", "yestermonth", "yesteryear"),
    "locked" to listOf("rating", "notes", "status"),
    "hasdescription" to BOOLEAN_VALUES,
    "hassource" to BOOLEAN_VALUES,
    "inpool" to BOOLEAN_VALUES,
    "parent" to listOf("any", "none"),
    "child" to listOf("any", "none"),
    "source" to listOf("none"),
)

private val BLEP_METATAG_VALUES = mapOf(
    "order" to BLEP_ORDER_TAGS,
    "rating" to listOf("s", "q", "e"),
    "type" to listOf("jpg", "png", "gif", "webp", "mp4", "webm"),
    "status" to listOf("active", "pending", "deleted", "flagged", "modqueue", "any"),
    "date" to listOf("today", "yesterday", "day", "week", "month", "year", "decade"),
    "locked" to listOf("rating", "notes", "status"),
    "hasdescription" to BOOLEAN_VALUES,
    "hassource" to BOOLEAN_VALUES,
    "parent" to listOf("any", "none"),
    "child" to listOf("any", "none"),
    "source" to listOf("none"),
)

private val E621_METATAG_PREFIXES = (E621_METATAG_VALUES.keys + listOf(
    "age", "score", "favcount", "comment_count", "tagcount", "id", "width", "height", "ratio", "mpixels",
    "filesize", "duration", "user", "user_id", "favoritedby", "pool", "set", "description", "note", "randseed",
)).map { "$it:" }

private val BLEP_METATAG_PREFIXES = (BLEP_METATAG_VALUES.keys + listOf(
    "filetype", "age", "score", "favcount", "comment_count", "tagcount", "id", "width", "height", "ratio",
    "mpixels", "filesize", "duration", "user", "user_id", "favoritedby", "fav", "pool", "set", "description",
    "note", "randseed", "upvote", "downvote", "voted", "voteup", "votedup", "voteddown", "upvoted", "downvoted",
)).map { "$it:" }

private fun metatagValuesFor(site: Site): Map<String, List<String>> =
    if (site == Site.BLEP) BLEP_METATAG_VALUES else E621_METATAG_VALUES

private fun metatagPrefixesFor(site: Site): List<String> =
    if (site == Site.BLEP) BLEP_METATAG_PREFIXES else E621_METATAG_PREFIXES

internal fun isMetatagPrefix(tag: String, site: Site = Site.E621): Boolean =
    tag in metatagPrefixesFor(site)

internal fun metatagSuggestions(
    token: String,
    safeOnly: Boolean,
    site: Site = Site.E621,
): List<String> {
    val separator = token.indexOf(':')
    if (separator < 0) {
        if (token.length < 2) return emptyList()
        return metatagPrefixesFor(site).filter { it.startsWith(token, ignoreCase = true) }
    }
    val key = token.substring(0, separator).lowercase()
    val prefix = token.substring(separator + 1)
    val values = metatagValues(key, safeOnly, site)
    return values.filter { it.startsWith(prefix, ignoreCase = true) }.map { "$key:$it" }
}

internal fun metatagValues(
    key: String,
    safeOnly: Boolean = false,
    site: Site = Site.E621,
): List<String> {
    if (key == "rating" && safeOnly) return listOf("s")
    return metatagValuesFor(site)[key].orEmpty()
}

internal fun metatagKeys(site: Site = Site.E621): List<String> =
    metatagValuesFor(site).keys.toList()

private fun metatagKey(term: String): String =
    when (val name = term.trimStart('-', '~').substringBefore(':', "").lowercase()) {
        "age" -> "date"
        "user_id" -> "user"
        else -> name
    }

private fun queryTerms(query: String) = QUERY_TERMS.findAll(query).map { it.value }

internal fun normalizeSearchQuery(query: String): String = queryTerms(query).joinToString(" ")

internal fun buildSearchTags(
    query: String,
    safeOnly: Boolean,
    sort: SortMode,
    rankingPeriod: RankingPeriod,
    filters: Map<String, String> = emptyMap(),
    site: Site = Site.E621,
): String {
    val tokens = queryTerms(query).toMutableList()
    val explicit = tokens.mapNotNullTo(HashSet()) { metatagKey(it).takeIf(String::isNotEmpty) }
    for ((key, value) in filters) {
        if (key !in explicit) tokens.add("$key:$value")
    }
    if (safeOnly) {
        tokens.removeAll { metatagKey(it) == "rating" }
        tokens.add("rating:s")
    }
    if ("order" !in explicit && "order" !in filters) {
        when (sort) {
            SortMode.NEWEST -> {
                if (site == Site.BLEP) tokens.add("order:id_desc")
            }
            SortMode.HOT -> tokens.add("order:hot")
            SortMode.TOP_SCORE -> {
                tokens.add("order:score")
                val days = rankingPeriod.days
                if (days != null && "date" !in explicit && "date" !in filters) {
                    tokens.add("age:<${days}d")
                }
            }
            SortMode.FAVORITES -> tokens.add("order:favcount")
        }
    }
    return tokens.joinToString(" ")
}

internal fun currentTagToken(text: String): String {
    val start = text.indexOfLast { it.isWhitespace() } + 1
    return text.substring(start).trimStart('-', '~')
}
