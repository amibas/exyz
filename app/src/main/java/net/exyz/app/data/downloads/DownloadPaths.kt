package net.exyz.app.data

import java.util.Locale

internal object DownloadPaths {
    const val ROOT = "Exyz"
    const val SINGLES = "singles"
    const val POOLS = "pools"
    const val MIN_INDEX_WIDTH = 3
    const val MAX_POOL_NAME_LENGTH = 40
    private const val MAX_ARTIST_LENGTH = 40
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    data class Plan(val filename: String, val relativePath: String)

    fun slug(value: String): String =
        value.lowercase(Locale.ROOT).replace(NON_ALNUM, "_").trim('_').take(MAX_ARTIST_LENGTH).trim('_')

    fun sanitizePoolName(name: String?): String {
        if (name.isNullOrBlank()) return ""
        val result = StringBuilder()
        var index = 0
        var lastSeparator = false
        while (index < name.length && result.length < MAX_POOL_NAME_LENGTH) {
            val codePoint = name.codePointAt(index)
            index += Character.charCount(codePoint)
            if (Character.isLetterOrDigit(codePoint)) {
                val chars = Character.charCount(codePoint)
                if (result.length + chars > MAX_POOL_NAME_LENGTH) break
                result.appendCodePoint(codePoint)
                lastSeparator = false
            } else if (!lastSeparator && result.isNotEmpty()) {
                result.append('_')
                lastSeparator = true
            }
        }
        return result.toString().trim('_')
    }

    fun poolFolder(site: String, poolId: Long, poolName: String?): String {
        val base = "${slug(site)}_$poolId"
        val name = sanitizePoolName(poolName)
        return if (name.isEmpty()) base else "${base}_$name"
    }

    fun poolDirectory(site: String, poolId: Long, poolName: String?): String =
        "$POOLS/${poolFolder(site, poolId, poolName)}"

    fun indexWidth(total: Int): Int =
        maxOf(MIN_INDEX_WIDTH, total.coerceAtLeast(1).toString().length)

    fun paddedIndex(index: Int, width: Int): String =
        index.coerceAtLeast(1).toString().padStart(maxOf(MIN_INDEX_WIDTH, width), '0')

    fun singleFilename(site: String, postId: Long, artist: String?, ext: String): String =
        "${baseName(site, postId, artist)}.${normalizeExt(ext)}"

    fun singleRelativePath(site: String, postId: Long, artist: String?, ext: String): String =
        "$SINGLES/${singleFilename(site, postId, artist, ext)}"

    fun singlePlan(site: String, postId: Long, artist: String?, ext: String): Plan {
        val filename = singleFilename(site, postId, artist, ext)
        return Plan(filename, "$SINGLES/$filename")
    }

    fun poolFilename(
        site: String,
        postId: Long,
        artist: String?,
        ext: String,
        index: Int,
        indexWidth: Int,
    ): String = "${paddedIndex(index, indexWidth)}_${baseName(site, postId, artist)}.${normalizeExt(ext)}"

    fun poolPlan(
        site: String,
        postId: Long,
        artist: String?,
        ext: String,
        poolId: Long,
        poolName: String?,
        index: Int,
        indexWidth: Int,
    ): Plan {
        val directory = poolDirectory(site, poolId, poolName)
        val filename = poolFilename(site, postId, artist, ext, index, indexWidth)
        return Plan(filename, "$directory/$filename")
    }

    private fun baseName(site: String, postId: Long, artist: String?): String {
        val artistSlug = artist?.takeIf { it.isNotBlank() }?.let(::slug).orEmpty()
        return if (artistSlug.isEmpty()) "${slug(site)}_$postId" else "${slug(site)}_${postId}_$artistSlug"
    }

    private fun normalizeExt(ext: String): String {
        val clean = ext.trim().lowercase(Locale.ROOT).removePrefix(".")
        return clean.ifBlank { "bin" }
    }
}
