package net.exyz.app.state

private val WHITESPACE = Regex("\\s+")

internal fun buildSearchTags(
    query: String,
    safeOnly: Boolean,
    sort: SortMode,
    rankingPeriod: RankingPeriod,
): String {
    val tokens = query.trim().split(WHITESPACE).filter { it.isNotEmpty() }.toMutableList()
    tokens.removeAll { it.startsWith("order:", ignoreCase = true) }
    if (safeOnly) {
        tokens.removeAll { it.startsWith("rating:", ignoreCase = true) }
        tokens.add("rating:s")
    }
    when (sort) {
        SortMode.NEWEST -> Unit
        SortMode.HOT -> tokens.add("order:hot")
        SortMode.TOP_SCORE -> {
            tokens.add("order:score")
            rankingPeriod.days?.let { days ->
                tokens.removeAll { it.startsWith("age:", ignoreCase = true) }
                tokens.add("age:<${days}d")
            }
        }
        SortMode.FAVORITES -> tokens.add("order:favcount")
    }
    return tokens.joinToString(" ")
}

internal fun currentTagPrefix(text: String): String {
    if (text.isEmpty() || text.last().isWhitespace()) return ""
    val start = text.indexOfLast { it.isWhitespace() } + 1
    val token = text.substring(start).trimStart('-', '~')
    return if (token.isEmpty() || token.contains(':')) "" else token
}
