package net.exyz.app.state

import net.exyz.app.model.Site

private val QUERY_TERMS = Regex("""(?:[^\s"]+|"(?:\\.|[^"\\])*")+|\S+""")

internal fun isMetatagPrefix(tag: String, site: Site = Site.DEFAULT): Boolean =
    tag in site.searchDialect.metatagPrefixes

internal fun metatagSuggestions(
    token: String,
    safeOnly: Boolean,
    site: Site = Site.DEFAULT,
): List<String> {
    val separator = token.indexOf(':')
    if (separator < 0) {
        if (token.length < 2) return emptyList()
        return site.searchDialect.metatagPrefixes.filter { it.startsWith(token, ignoreCase = true) }
    }
    val key = token.substring(0, separator).lowercase()
    val prefix = token.substring(separator + 1)
    val values = metatagValues(key, safeOnly, site)
    return values.filter { it.startsWith(prefix, ignoreCase = true) }.map { "$key:$it" }
}

internal fun metatagValues(
    key: String,
    safeOnly: Boolean = false,
    site: Site = Site.DEFAULT,
): List<String> {
    if (key == "rating" && safeOnly) return listOf("s")
    return site.searchDialect.metatagValues[key].orEmpty()
}

internal fun metatagKeys(site: Site = Site.DEFAULT): List<String> =
    site.searchDialect.metatagValues.keys.toList()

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
    site: Site = Site.DEFAULT,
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
            SortMode.NEWEST -> site.searchDialect.explicitNewestOrder?.let(tokens::add)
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
