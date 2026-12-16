package net.exyz.app.state

private val QUERY_TERMS = Regex("""(?:[^\s"]+|"(?:\\.|[^"\\])*")+|\S+""")

// Canonical values from the sorting section of https://e621.net/help/cheatsheet.
private val ORDER_TAGS = listOf(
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

private val BOOLEAN_VALUES = listOf("true", "false")
private val METATAG_VALUES = mapOf(
    "order" to ORDER_TAGS,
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
private val METATAG_PREFIXES = (METATAG_VALUES.keys + listOf(
    "age", "score", "favcount", "comment_count", "tagcount", "id", "width", "height", "ratio", "mpixels",
    "filesize", "duration", "user", "user_id", "favoritedby", "pool", "set", "description", "note", "randseed",
)).map { "$it:" }

internal fun isMetatagPrefix(tag: String): Boolean = tag in METATAG_PREFIXES

internal fun metatagSuggestions(token: String, safeOnly: Boolean): List<String> {
    val separator = token.indexOf(':')
    if (separator < 0) {
        if (token.length < 2) return emptyList()
        return METATAG_PREFIXES.filter { it.startsWith(token, ignoreCase = true) }
    }
    val key = token.substring(0, separator).lowercase()
    val prefix = token.substring(separator + 1)
    val values = metatagValues(key, safeOnly)
    return values.filter { it.startsWith(prefix, ignoreCase = true) }.map { "$key:$it" }
}

internal fun metatagValues(key: String, safeOnly: Boolean = false): List<String> =
    if (key == "rating" && safeOnly) listOf("s") else METATAG_VALUES[key].orEmpty()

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
    if ("order" !in explicit && "order" !in filters) when (sort) {
        SortMode.NEWEST -> Unit
        SortMode.HOT -> tokens.add("order:hot")
        SortMode.TOP_SCORE -> {
            tokens.add("order:score")
            val days = rankingPeriod.days
            if (days != null && "date" !in explicit && "date" !in filters) tokens.add("age:<${days}d")
        }
        SortMode.FAVORITES -> tokens.add("order:favcount")
    }
    return tokens.joinToString(" ")
}

internal fun currentTagToken(text: String): String {
    val start = text.indexOfLast { it.isWhitespace() } + 1
    return text.substring(start).trimStart('-', '~')
}
