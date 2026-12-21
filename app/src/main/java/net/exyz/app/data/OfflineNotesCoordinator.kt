package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.supportsNotes

internal data class OfflineNotesRefreshResult(
    val updated: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
) {
    val total: Int get() = updated + failed
}

/**
 * Fetches and persists Room-only offline Notes for a single Site without blocking media downloads.
 * Remote Note and Post metadata requests are serialized so Pool downloads never issue unbounded
 * concurrent requests; Blep requests are further paced by [BlepRequestLane] through [GalleryGateway].
 */
internal class OfflineNotesCoordinator(
    private val site: Site,
    private val repository: OfflineNotesRepository,
    private val scope: CoroutineScope,
    private val loadNotes: suspend (Post) -> List<Note>,
    private val loadPostMetadata: suspend (Long) -> Post?,
    private val records: () -> List<DownloadRecord>,
    private val updateRecordMetadata: suspend (Long, Int, Int, Boolean) -> Boolean,
    private val saveNotesEnabled: () -> Boolean,
    private val cache: NotesCache? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val pacing = Mutex()

    /**
     * Starts best-effort Note persistence for posts that were just queued for download.
     * The decision to fetch is captured at download initiation time.
     */
    fun scheduleDownload(posts: Collection<Post>): Job? {
        if (!saveNotesEnabled()) return null
        val eligible = posts
            .filter { it.site == site && it.supportsNotes && it.width > 0 && it.height > 0 }
            .distinctBy { it.id }
        if (eligible.isEmpty()) return null
        return scope.launch(io) {
            for (post in eligible) {
                currentCoroutineContext().ensureActive()
                fetchAutomatic(post)
            }
        }
    }

    /** Fetches or refreshes offline Notes for one completed static image download. */
    suspend fun refreshSingle(postId: Long): OfflineNotesRefreshResult = withContext(io) {
        val record = findRecord(postId)
        if (record == null || record.state != DownloadState.DONE || !record.isImage) {
            return@withContext OfflineNotesRefreshResult(skipped = 1)
        }
        refreshRecords(listOf(record))
    }

    /** Fetches or refreshes offline Notes for completed static image downloads in one Pool. */
    suspend fun refreshPool(poolId: Long): OfflineNotesRefreshResult = withContext(io) {
        val targets = records().filter { record ->
            record.site == site.id && record.poolId == poolId &&
                record.state == DownloadState.DONE && record.isImage
        }
        if (targets.isEmpty()) return@withContext OfflineNotesRefreshResult(skipped = 1)
        refreshRecords(targets)
    }

    private suspend fun refreshRecords(targets: List<DownloadRecord>): OfflineNotesRefreshResult {
        var updated = 0
        var skipped = 0
        var failed = 0
        for (target in targets) {
            when (refreshOne(target.postId)) {
                Outcome.Updated -> updated++
                Outcome.Skipped -> skipped++
                Outcome.Failed -> failed++
            }
        }
        return OfflineNotesRefreshResult(updated = updated, skipped = skipped, failed = failed)
    }

    private suspend fun refreshOne(postId: Long): Outcome {
        val initial = findRecord(postId) ?: return Outcome.Skipped
        if (initial.state != DownloadState.DONE || !initial.isImage) return Outcome.Skipped

        var record = initial
        var metadataPost: Post? = null
        val missingMetadata = (record.width ?: 0) <= 0 ||
            (record.height ?: 0) <= 0 ||
            record.hasNotes == null
        if (missingMetadata) {
            val metadata = try {
                paced { loadPostMetadata(postId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return Outcome.Failed
            val updated = try {
                updateRecordMetadata(postId, metadata.width, metadata.height, metadata.hasNotes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!updated) return Outcome.Skipped
            record = findRecord(postId) ?: return Outcome.Skipped
            metadataPost = metadata
        }

        val notesPost = metadataPost ?: record.toNotesPost()
        if (notesPost.site != site || notesPost.width <= 0 || notesPost.height <= 0) {
            return Outcome.Failed
        }
        val staticImage = notesPost.video.isBlank() && notesPost.videoSources.isEmpty()
        if (!notesPost.supportsNotes) {
            // A static Post without Notes has refreshed metadata but no Note endpoint to call.
            if (staticImage && !notesPost.hasNotes && record.isImage) {
                if (!recordExists(postId)) return Outcome.Skipped
                return try {
                    val saved = repository.save(notesPost, emptyList())
                    cache?.put(notesPost, saved.notes)
                    Outcome.Skipped
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Outcome.Failed
                }
            }
            return Outcome.Skipped
        }

        val fetched = try {
            paced { loadNotes(notesPost) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Outcome.Failed
        }
        if (!recordExists(postId)) return Outcome.Skipped
        return try {
            val saved = repository.save(notesPost, fetched)
            cache?.put(notesPost, saved.notes)
            Outcome.Updated
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Outcome.Failed
        }
    }

    private suspend fun fetchAutomatic(post: Post) {
        if (!recordExists(post.id)) return
        val notes = try {
            paced { loadNotes(post) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A flaky Note request never fails or alters the media download.
            return
        }
        if (!recordExists(post.id)) return
        try {
            val saved = repository.save(post, notes)
            cache?.put(post, saved.notes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Offline persistence is best effort; media download state stays untouched.
        }
    }

    private suspend fun <T> paced(block: suspend () -> T): T = pacing.withLock { block() }

    private fun findRecord(postId: Long): DownloadRecord? =
        records().firstOrNull { it.site == site.id && it.postId == postId }

    private fun recordExists(postId: Long): Boolean =
        records().any { it.site == site.id && it.postId == postId }

    private fun DownloadRecord.toNotesPost(): Post = Post(
        id = postId,
        preview = "",
        sample = "",
        original = sourceUrl,
        video = "",
        ext = ext,
        width = width ?: 0,
        height = height ?: 0,
        score = 0,
        favorites = 0,
        rating = rating.orEmpty(),
        artists = artists,
        tags = tags,
        description = "",
        favorited = false,
        site = siteValue,
        hasNotes = hasNotes ?: false,
    )

    private enum class Outcome { Updated, Skipped, Failed }
}
