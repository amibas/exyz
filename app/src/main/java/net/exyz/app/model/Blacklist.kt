package net.exyz.app.model

import java.security.MessageDigest

/**
 * Parser and matcher for e621-style post blacklists.
 *
 * Each non-empty line is an independent search query: a post is hidden when any line matches.
 * Lines are conjunctions of terms. The terms support:
 *  - plain tags: `tag`
 *  - exclusion: `-tag`
 *  - grouped OR alternatives: `~tag ~other`
 *  - explicit positive: `+tag` (same as `tag`)
 *  - tag wildcards: `*` (any run of characters)
 *  - metatags: rating, id, score, favcount, width, height, tagcount, type,
 *    uploader, username, userid, user (see [parseMeta]).
 *
 * Lines whose terms contain unsupported metatags are treated as disabled so they
 * cannot accidentally hide content.
 */
internal class Blacklist(raw: String) {
    private val source = raw
    private val canonicalRules: List<String>
    val fingerprint: String by lazy {
        if (isEmpty) "" else MessageDigest.getInstance("SHA-256")
            .digest(canonicalRules.joinToString("\n").encodeToByteArray()).toHexString()
    }
    private val rules: List<Rule>
    private val authorRules: List<AuthorRule>

    val isEmpty: Boolean
    var unsupported = false
        private set

    init {
        val parsedRules = ArrayList<Rule>()
        val canonical = ArrayList<String>()
        val parsedAuthors = ArrayList<AuthorRule>()

        for (line in raw.split('\n')) {
            val comment = line.indexOf('#')
            val content = if (comment >= 0) line.substring(0, comment) else line
            val tokens = splitTokens(content)
            if (tokens.isEmpty()) continue

            val terms = ArrayList<ParsedTerm>(tokens.size)
            var valid = true
            for (token in tokens) {
                val parsed = parseTerm(token)
                if (parsed == null) {
                    valid = false
                    break
                }
                terms.add(parsed)
            }
            if (!valid) {
                unsupported = true
                continue
            }

            val pos = ArrayList<Term>(terms.size)
            val neg = ArrayList<Term>()
            val ors = ArrayList<Term>()
            for (term in terms) {
                when (term.op) {
                    TermOp.AND -> pos.add(term.term)
                    TermOp.NOT -> neg.add(term.term)
                    TermOp.OR -> ors.add(term.term)
                }
            }
            parsedRules.add(Rule(pos, neg, ors))
            canonical += tokens.sorted().joinToString(" ")

            // The site only treats a user as globally blacklisted when the line
            // consists solely of a plain userid/username equality.
            if (terms.size == 1) {
                val only = terms[0]
                if (only.op == TermOp.AND) {
                    if (only.authorId != null) {
                        parsedAuthors.add(AuthorRule(only.authorId, null))
                    } else if (only.authorName != null) {
                        parsedAuthors.add(AuthorRule(null, only.authorName))
                    }
                }
            }
        }

        canonicalRules = canonical.distinct().sorted()
        rules = parsedRules
        authorRules = parsedAuthors
        isEmpty = parsedRules.isEmpty()
    }

    fun hides(post: Post): Boolean = hides(post, download = false)

    /** Missing download fields can't disprove a rule. Known terms can still rule it out. */
    fun hidesDownload(post: Post): Boolean = hides(post, download = true)

    private fun hides(post: Post, download: Boolean): Boolean {
        if (rules.isEmpty()) return false
        val context = PostContext(post)
        return rules.any { it.matches(context, download) }
    }

    fun hidesAuthor(id: Long, name: String): Boolean {
        if (authorRules.isEmpty()) return false
        val normalizedName = normalizeUser(name)
        for (rule in authorRules) {
            if (rule.matches(id, normalizedName)) return true
        }
        return false
    }

    override fun equals(other: Any?): Boolean = other is Blacklist && other.source == source

    override fun hashCode(): Int = source.hashCode()
}

private enum class TermOp { AND, NOT, OR }

private interface Term {
    fun matches(context: PostContext): Boolean
    fun missingFromDownload(post: Post): Boolean = false
}

private class Rule(
    private val positive: List<Term>,
    private val negative: List<Term>,
    private val alternatives: List<Term>,
) {
    fun matches(context: PostContext, download: Boolean): Boolean {
        fun unknown(term: Term) = download && term.missingFromDownload(context.post)
        for (term in positive) if (!unknown(term) && !term.matches(context)) return false
        for (term in negative) if (!unknown(term) && term.matches(context)) return false
        return alternatives.isEmpty() || alternatives.any { unknown(it) || it.matches(context) }
    }
}

private class AuthorRule(val id: Long?, val name: String?) {
    fun matches(authorId: Long, authorName: String): Boolean {
        if (id != null) return authorId > 0L && id == authorId
        return name != null && name == authorName
    }
}

private class PostContext(val post: Post) {
    val tags: HashSet<String>
    val uploaderName: String
    val rating: String
    val type: String

    init {
        val sourceTags = post.tags
        val normalized = HashSet<String>(sourceTags.size * 2 + 1)
        for (tag in sourceTags) normalized.add(normalizeTag(tag))
        tags = normalized
        uploaderName = normalizeUser(post.uploaderName)
        rating = normalizeRating(post.rating) ?: post.rating.trim().lowercase()
        type = postType(post.ext)
    }
}

private class ParsedTerm(
    val op: TermOp,
    val term: Term,
    val authorId: Long?,
    val authorName: String?,
)

private class TagTerm(private val pattern: String) : Term {
    private val wildcard = pattern.indexOf('*') >= 0

    override fun matches(context: PostContext): Boolean {
        if (!wildcard) return pattern in context.tags
        for (tag in context.tags) {
            if (globMatches(pattern, tag)) return true
        }
        return false
    }
}

private class NameTerm(private val pattern: String) : Term {
    private val wildcard = pattern.indexOf('*') >= 0

    override fun matches(context: PostContext): Boolean =
        if (wildcard) globMatches(pattern, context.uploaderName)
        else pattern == context.uploaderName
    override fun missingFromDownload(post: Post) = true
}

private class RatingTerm(private val expected: String) : Term {
    override fun matches(context: PostContext): Boolean = expected == context.rating
}

private class TypeTerm(private val expected: String) : Term {
    override fun missingFromDownload(post: Post) = post.ext.isBlank()
    override fun matches(context: PostContext): Boolean = expected == context.type
}

private enum class LongField { ID, SCORE, FAVCOUNT, WIDTH, HEIGHT, TAGCOUNT, UPLOADER_ID }

private enum class NumOp { EQ, LT, LE, GT, GE, RANGE }

private class NumericCondition(private val op: NumOp, private val a: Long, private val b: Long) {
    fun test(value: Long): Boolean = when (op) {
        NumOp.EQ -> value == a
        NumOp.LT -> value < a
        NumOp.LE -> value <= a
        NumOp.GT -> value > a
        NumOp.GE -> value >= a
        NumOp.RANGE -> value >= a && value <= b
    }
}

private class NumericTerm(
    private val field: LongField,
    private val condition: NumericCondition,
) : Term {
    override fun missingFromDownload(post: Post) = when (field) {
        LongField.SCORE, LongField.FAVCOUNT, LongField.UPLOADER_ID -> true
        LongField.WIDTH -> post.width <= 0
        LongField.HEIGHT -> post.height <= 0
        LongField.ID, LongField.TAGCOUNT -> false
    }

    override fun matches(context: PostContext): Boolean {
        val post = context.post
        val value = when (field) {
            LongField.ID -> post.id
            LongField.SCORE -> post.score.toLong()
            LongField.FAVCOUNT -> post.favorites.toLong()
            LongField.WIDTH -> post.width.toLong()
            LongField.HEIGHT -> post.height.toLong()
            LongField.TAGCOUNT -> post.tags.size.toLong()
            LongField.UPLOADER_ID -> {
                if (post.uploaderId <= 0L) return false
                post.uploaderId
            }
        }
        return condition.test(value)
    }
}

private fun splitTokens(line: String): List<String> {
    val result = ArrayList<String>(4)
    var i = 0
    val length = line.length
    while (i < length) {
        while (i < length && line[i].isWhitespace()) i++
        if (i >= length) break
        val start = i
        while (i < length && !line[i].isWhitespace()) i++
        result.add(line.substring(start, i))
    }
    return result
}

private fun parseTerm(token: String): ParsedTerm? {
    if (token.isEmpty()) return null

    var op = TermOp.AND
    var rest = token
    when (token[0]) {
        '-' -> {
            op = TermOp.NOT
            rest = token.substring(1)
        }
        '~' -> {
            op = TermOp.OR
            rest = token.substring(1)
        }
        '+' -> rest = token.substring(1)
    }
    if (rest.isEmpty()) return null
    if (rest[0] == '-' || rest[0] == '~' || rest[0] == '+') return null

    val colon = rest.indexOf(':')
    if (colon < 0) {
        val tag = normalizeTag(rest)
        if (tag.isEmpty()) return null
        return ParsedTerm(op, TagTerm(tag), null, null)
    }
    if (colon == 0) return null

    val key = rest.substring(0, colon).lowercase()
    val value = rest.substring(colon + 1)
    if (value.isEmpty()) return null
    return parseMeta(op, key, value)
}

private fun parseMeta(op: TermOp, key: String, value: String): ParsedTerm? {
    var authorId: Long? = null
    var authorName: String? = null

    val term: Term = when (key) {
        "id" -> parseLongTerm(LongField.ID, value) ?: return null
        "score" -> parseLongTerm(LongField.SCORE, value) ?: return null
        "favcount", "favorites" -> parseLongTerm(LongField.FAVCOUNT, value) ?: return null
        "width" -> parseLongTerm(LongField.WIDTH, value) ?: return null
        "height" -> parseLongTerm(LongField.HEIGHT, value) ?: return null
        "tagcount" -> parseLongTerm(LongField.TAGCOUNT, value) ?: return null
        "userid", "uploaderid" -> {
            val pureDigits = key == "userid" && value.all { it.isDigit() }
            val numeric = if (value.startsWith("!")) value.substring(1) else value
            val result = parseLongTerm(LongField.UPLOADER_ID, numeric) ?: return null
            if (pureDigits && op == TermOp.AND) authorId = value.toLongOrNull()
            result
        }
        "rating" -> {
            val expected = normalizeRating(value) ?: return null
            RatingTerm(expected)
        }
        "type" -> {
            val normalized = value.trim().lowercase()
            if (normalized.isEmpty()) return null
            TypeTerm(if (normalized == "flash") "swf" else normalized)
        }
        "uploader", "user" -> {
            if (value.startsWith("!")) {
                val id = value.substring(1).toLongOrNull() ?: return null
                NumericTerm(LongField.UPLOADER_ID, NumericCondition(NumOp.EQ, id, id))
            } else {
                val pattern = normalizeUser(value)
                if (pattern.isEmpty()) return null
                NameTerm(pattern)
            }
        }
        "username" -> {
            if (value.startsWith("!")) return null
            val pattern = normalizeUser(value)
            if (pattern.isEmpty()) return null
            if (op == TermOp.AND && pattern.indexOf('*') < 0) authorName = pattern
            NameTerm(pattern)
        }
        else -> return null
    }
    return ParsedTerm(op, term, authorId, authorName)
}

private fun parseLongTerm(field: LongField, value: String): Term? {
    val condition = parseNumericCondition(value) ?: return null
    return NumericTerm(field, condition)
}

private fun parseNumericCondition(raw: String): NumericCondition? {
    val text = raw.trim()
    if (text.isEmpty() || text.indexOf('*') >= 0) return null

    val rangeAt = text.indexOf("..")
    if (rangeAt >= 0) {
        val lowText = text.substring(0, rangeAt)
        val highText = text.substring(rangeAt + 2)
        if (lowText.isEmpty() && highText.isEmpty()) return null
        val low = if (lowText.isEmpty()) null else lowText.toLongOrNull() ?: return null
        val high = if (highText.isEmpty()) null else highText.toLongOrNull() ?: return null
        return when {
            low == null -> NumericCondition(NumOp.LE, high!!, high)
            high == null -> NumericCondition(NumOp.GE, low, low)
            else -> NumericCondition(NumOp.RANGE, low, high)
        }
    }

    val op: NumOp
    val numberText: String
    when {
        text.startsWith("<=") -> { op = NumOp.LE; numberText = text.substring(2) }
        text.startsWith(">=") -> { op = NumOp.GE; numberText = text.substring(2) }
        text.startsWith("=<") -> { op = NumOp.LE; numberText = text.substring(2) }
        text.startsWith("=>") -> { op = NumOp.GE; numberText = text.substring(2) }
        text.startsWith("==") -> { op = NumOp.EQ; numberText = text.substring(2) }
        text.startsWith("<") -> { op = NumOp.LT; numberText = text.substring(1) }
        text.startsWith(">") -> { op = NumOp.GT; numberText = text.substring(1) }
        text.startsWith("=") -> { op = NumOp.EQ; numberText = text.substring(1) }
        else -> { op = NumOp.EQ; numberText = text }
    }
    val number = numberText.toLongOrNull() ?: return null
    return NumericCondition(op, number, number)
}

private fun normalizeTag(raw: String): String = raw.trim().lowercase().replace(' ', '_')

private fun normalizeUser(raw: String): String = raw.trim().lowercase()

private fun normalizeRating(raw: String): String? {
    val text = raw.trim().lowercase()
    if (text.isEmpty()) return null
    return when (text[0]) {
        's' -> "s"
        'q' -> "q"
        'e' -> "e"
        else -> null
    }
}

private fun postType(ext: String): String {
    val normalized = ext.trim().lowercase().removePrefix(".")
    return when (normalized) {
        "gif" -> "gif"
        "mp4", "webm", "mov", "m4v", "avi", "mkv", "flv" -> "video"
        "swf" -> "swf"
        else -> "image"
    }
}

/** Iterative glob matcher supporting only `*`; never builds or runs a regex. */
private fun globMatches(pattern: String, text: String): Boolean {
    var p = 0
    var t = 0
    var star = -1
    var matchStart = 0
    val pLen = pattern.length
    val tLen = text.length
    while (t < tLen) {
        if (p < pLen && pattern[p] == text[t]) {
            p++
            t++
        } else if (p < pLen && pattern[p] == '*') {
            star = p
            matchStart = t
            p++
        } else if (star >= 0) {
            p = star + 1
            matchStart++
            t = matchStart
        } else {
            return false
        }
    }
    while (p < pLen && pattern[p] == '*') p++
    return p == pLen
}
