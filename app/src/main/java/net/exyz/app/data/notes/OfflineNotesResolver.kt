package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.supportsNotes

/**
 * Resolves viewer Notes against live data and the Room offline Notes store.
 *
 * Live Notes stay cached normally; when a live request fails (except cancellation) the viewer
 * falls back to stored offline Notes for the same Site and Post. A successful live load refreshes
 * the stored offline Notes for downloaded Posts so the cache never drifts from Room.
 */
internal class OfflineNotesResolver(
    private val repository: OfflineNotesRepository,
    private val site: Site,
    private val shouldPersist: suspend (Post) -> Boolean = { true },
) {
    /** Loads live Notes and refreshes stored offline Notes for downloaded Posts. */
    suspend fun loadLive(post: Post, live: suspend () -> List<Note>): List<Note> {
        val notes = live()
        if (post.site == site && post.supportsNotes && post.width > 0 && post.height > 0 && shouldPersist(post)) {
            try {
                repository.save(post, notes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Persistence is best effort and never hides live Notes.
            }
        }
        return notes
    }

    suspend fun loadOffline(post: Post): List<Note>? = withContext(Dispatchers.IO) {
        if (post.site != site) return@withContext null
        val record = repository.load(post.id) ?: return@withContext null
        if (post.width > 0 && post.height > 0) {
            normalizeNotes(post.width, post.height, record.notes)
        } else {
            record.notes
        }
    }
}
