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

internal suspend fun runOfflineNotesRefresh(
    block: suspend () -> OfflineNotesRefreshResult,
): OfflineNotesRefreshResult = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    OfflineNotesRefreshResult(failed = 1)
}

/**
 * Fetches and persists Room-only offline Notes for a single Site without blocking media downloads.
 * Remote Note and Post metadata requests are serialized so Pool downloads never issue unbounded
 * concurrent requests; Site-specific pacing and cancellation are owned by the native bridge.
 */
internal class OfflineNotesCoordinator(
    private val site: Site,
    private val repository: OfflineNotesRepository,
    private val scope: CoroutineScope,
    private val loadNotes: suspend (Post) -> List<Note>,
    private val loadPostMetadata: suspend (Long) -> Post?,
    private val records: () -> List<DownloadRecord>,
    private val updateRecordMetadata: suspend (Long, PostNoteMetadata) -> Boolean,
    private val saveNotesEnabled: suspend () -> Boolean,
    private val cache: NotesCache? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val pacing = Mutex()

    /**
     * Starts best-effort Note persistence for posts that were just queued for download.
     * The decision to fetch is captured at download initiation time.
     */
    fun scheduleDownload(posts: Collection<Post>): Job? {
        val eligible = posts
            .filter { it.site == site && it.supportsNotes && it.width > 0 && it.height > 0 }
            .distinctBy { it.id }
        if (eligible.isEmpty()) return null
        return scope.launch(io) {
            if (!saveNotesEnabled()) return@launch
            for (post in eligible) {
                currentCoroutineContext().ensureActive()
                fetchAutomatic(post)
            }
        }
    }

    /**
     * Triggers best-effort Room-only offline Note sync when a media download completes.
     * Never throws or alters the media record's DONE state on failure.
     */
    fun syncCompleted(record: DownloadRecord): Job? {
        if (record.site != site.id || !record.isCompletedImage) return null
        if (record.hasNoteProjectionMetadata && record.hasNotes == false) return null
        return scope.launch(io) {
            if (!saveNotesEnabled()) return@launch
            if (record.hasNoteProjectionMetadata && record.hasNotes == true) {
                fetchAutomatic(record.toLocalPost())
            } else {
                try {
                    refreshOne(record.postId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best-effort offline sync never fails the committed media download.
                }
            }
        }
    }

    /** Fetches or refreshes offline Notes for one completed static image download. */
    suspend fun refreshSingle(postId: Long): OfflineNotesRefreshResult = withContext(io) {
        val record = findRecord(postId)
        if (record == null || !record.isCompletedImage) {
            return@withContext OfflineNotesRefreshResult(skipped = 1)
        }
        refreshRecords(listOf(record))
    }

    /** Fetches or refreshes offline Notes for completed static image downloads in one Pool. */
    suspend fun refreshPool(poolId: Long): OfflineNotesRefreshResult = withContext(io) {
        val targets = records().filter { record ->
            record.site == site.id && record.isCompletedImage && record.memberships.any { it.poolId == poolId }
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
        if (!initial.isCompletedImage) return Outcome.Skipped

        var record = initial
        var metadataPost: Post? = null
        val missingMetadata = !record.hasNoteProjectionMetadata
        if (missingMetadata || record.hasNotes != true) {
            val metadata = try {
                paced { loadPostMetadata(postId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return Outcome.Failed
            val updated = try {
                updateRecordMetadata(
                    postId,
                    PostNoteMetadata(metadata.width, metadata.height, metadata.hasNotes),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!updated) return Outcome.Skipped
            record = findRecord(postId) ?: return Outcome.Skipped
            metadataPost = metadata
        }

        val notesPost = metadataPost ?: record.toLocalPost()
        if (notesPost.site != site || notesPost.width <= 0 || notesPost.height <= 0) {
            return Outcome.Failed
        }
        val staticImage = notesPost.video.isBlank() && notesPost.videoSources.isEmpty()
        if (!notesPost.supportsNotes) {
            cache?.remove(site, postId)
            // A static Post without Notes has refreshed metadata but no Note endpoint to call.
            if (staticImage && !notesPost.hasNotes && record.isImage) {
                if (!recordExists(postId)) return Outcome.Skipped
                return try {
                    repository.save(notesPost, emptyList())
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
            repository.save(notesPost, fetched)
            if (recordExists(postId)) cache?.put(notesPost, fetched) else cache?.remove(site, postId)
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

    private enum class Outcome { Updated, Skipped, Failed }
}
