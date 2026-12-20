package net.exyz.app.data

import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site

internal class NotesCache {
    private data class Key(val site: Site, val postId: Long)

    private val values = mutableMapOf<Key, List<Note>>()

    suspend fun get(post: Post, load: suspend () -> List<Note>): List<Note> {
        if (post.video.isNotBlank() || post.videoSources.isNotEmpty() || !post.hasNotes) return emptyList()
        val key = Key(post.site, post.id)
        synchronized(values) { values[key] }?.let { return it }
        val loaded = load()
            .asSequence()
            .filter { it.postId == 0L || it.postId == post.id }
            .filter { it.isActive && it.width > 0 && it.height > 0 }
            .mapNotNull { note ->
                val left = note.x.coerceIn(0, post.width)
                val top = note.y.coerceIn(0, post.height)
                val right = (note.x.toLong() + note.width).coerceIn(0L, post.width.toLong()).toInt()
                val bottom = (note.y.toLong() + note.height).coerceIn(0L, post.height.toLong()).toInt()
                if (right <= left || bottom <= top) null else note.copy(
                    x = left,
                    y = top,
                    width = right - left,
                    height = bottom - top,
                )
            }
            .sortedWith(compareBy<Note> { it.y }.thenBy { it.x }.thenBy { it.id })
            .toList()
        synchronized(values) {
            values[key]?.let { return it }
            values[key] = loaded
        }
        return loaded
    }

    fun clear(site: Site, postId: Long) {
        synchronized(values) { values.remove(Key(site, postId)) }
    }
}
