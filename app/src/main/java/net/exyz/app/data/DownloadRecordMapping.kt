package net.exyz.app.data

import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Site
import org.json.JSONArray

internal data class DownloadSnapshot(
    val downloads: List<DownloadEntity>,
    val pools: List<DownloadPoolEntity>,
) {
    fun toRecords(): LinkedHashMap<DownloadKey, DownloadRecord> {
        val memberships = pools.groupBy({ DownloadKey(it.site, it.postId) }, { it.membership })
        val records = LinkedHashMap<DownloadKey, DownloadRecord>()
        for (download in downloads) {
            val key = DownloadKey(download.site, download.postId)
            val record = download.toRecord(memberships[key].orEmpty()) ?: continue
            records[record.key] = record
        }
        return records
    }
}

internal fun DownloadRecord.toEntity(): DownloadEntity = DownloadEntity(
    site = site,
    postId = postId,
    filename = filename,
    mime = mime,
    sourceUrl = sourceUrl,
    artists = JSONArray(artists).toString(),
    ext = ext,
    location = location.name,
    state = state.name,
    progress = progress,
    bytesDownloaded = bytesDownloaded,
    totalBytes = totalBytes,
    downloadId = downloadId,
    localUri = localUri,
    relativePath = relativePath,
    permissionDenied = permissionDenied,
    createdAt = createdAt,
    updatedAt = updatedAt,
    standalone = standalone,
    rating = rating,
    tags = JSONArray(tags).toString(),
    width = width,
    height = height,
    hasNotes = hasNotes,
)

private fun decodeStringList(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                if (value != null && value !== org.json.JSONObject.NULL) add(value.toString())
            }
        }
    }.getOrDefault(emptyList())
}

private fun DownloadEntity.toRecord(memberships: List<PoolMembership>): DownloadRecord? {
    if (postId <= 0L || filename.isBlank()) return null
    val pool = if (standalone) null else memberships.firstOrNull()
    return DownloadRecord(
        site = site.ifBlank { Site.E621.id },
        postId = postId,
        filename = filename,
        mime = mime,
        sourceUrl = sourceUrl,
        artists = decodeStringList(artists),
        rating = rating?.takeIf { it.isNotBlank() },
        tags = decodeStringList(tags),
        ext = ext,
        location = DownloadLocation.entries.firstOrNull { it.name == location } ?: DownloadLocation.DOWNLOADS,
        state = DownloadState.entries.firstOrNull { it.name == state } ?: DownloadState.FAILED,
        progress = progress,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        downloadId = downloadId,
        localUri = localUri,
        relativePath = relativePath,
        permissionDenied = permissionDenied,
        createdAt = createdAt,
        updatedAt = updatedAt,
        standalone = standalone,
        memberships = memberships,
        poolId = pool?.poolId,
        poolName = pool?.poolName,
        poolPosition = pool?.poolPosition,
        poolPostCount = pool?.poolPostCount,
        width = width,
        height = height,
        hasNotes = hasNotes,
    )
}
