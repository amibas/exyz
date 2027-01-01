package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.supportsNotes

internal class NotesCache {
    private data class Key(val site: Site, val postId: Long)
    private val values = object : LinkedHashMap<Key, List<Note>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, List<Note>>?) = size > 256
    }
    private val inFlight = mutableMapOf<Key, CompletableDeferred<List<Note>>>()

    suspend fun get(post: Post, load: suspend () -> List<Note>): List<Note> =
        getWithFallback(post, load, null)

    suspend fun getWithFallback(
        post: Post,
        load: suspend () -> List<Note>,
        fallback: (suspend () -> List<Note>?)?,
    ): List<Note> {
        if (!post.supportsNotes || post.width <= 0 || post.height <= 0) return emptyList()
        val key = Key(post.site, post.id)
        val (deferred, owner) = synchronized(values) {
            values[key]?.let { return it }
            inFlight[key]?.let { return@synchronized it to false }
            CompletableDeferred<List<Note>>().also { inFlight[key] = it } to true
        }
        if (!owner) return deferred.await()
        try {
            val loaded = normalizeNotes(post.width, post.height, load().filter { it.postId == 0L || it.postId == post.id })
            synchronized(values) {
                if (!inFlight.remove(key, deferred)) throw CancellationException()
                values[key] = loaded
            }
            deferred.complete(loaded)
            return loaded
        } catch (error: Throwable) {
            if (fallback != null && error is Exception && error !is CancellationException) {
                val fallbackNotes = try {
                    fallback()
                } catch (cancelled: CancellationException) {
                    synchronized(values) { inFlight.remove(key, deferred) }
                    deferred.completeExceptionally(cancelled)
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (fallbackNotes != null) {
                    val normalized = normalizeNotes(
                        post.width,
                        post.height,
                        fallbackNotes.filter { it.postId == 0L || it.postId == post.id },
                    )
                    synchronized(values) { inFlight.remove(key, deferred) }
                    deferred.complete(normalized)
                    return normalized
                }
            }
            synchronized(values) { inFlight.remove(key, deferred) }
            deferred.completeExceptionally(error)
            throw error
        }
    }

    fun put(post: Post, notes: List<Note>) {
        if (!post.supportsNotes || post.width <= 0 || post.height <= 0) return
        val normalized = normalizeNotes(post.width, post.height, notes.filter { it.postId == 0L || it.postId == post.id })
        synchronized(values) { values[Key(post.site, post.id)] = normalized }
    }

    fun remove(site: Site, postId: Long) {
        synchronized(values) { values.remove(Key(site, postId)) }
    }

    fun clearAll() {
        val pending = synchronized(values) {
            values.clear()
            inFlight.values.toList().also { inFlight.clear() }
        }
        pending.forEach { it.cancel() }
    }
}
