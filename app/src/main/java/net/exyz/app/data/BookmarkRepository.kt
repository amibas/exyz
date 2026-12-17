package net.exyz.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Post
import org.json.JSONObject

internal class BookmarkRepository(context: Context) {
    private val appContext = context.applicationContext
    private val dao = AppDatabase.get(appContext).bookmarkDao()
    private val mutex = Mutex()

    suspend fun load(): List<Post> = withContext(Dispatchers.IO) {
        mutex.withLock {
            migrateLegacy()
            dao.loadAll().mapNotNull { entity ->
                runCatching { PostJson.fromJson(JSONObject(entity.payload)) }.getOrNull()
            }
        }
    }

    suspend fun replaceAll(posts: List<Post>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            dao.replaceAll(posts.mapIndexed { index, post ->
                BookmarkEntity(postId = post.id, position = index, payload = PostJson.toJson(post).toString())
            })
        }
    }

    private suspend fun migrateLegacy() {
        val prefs = appContext.getSharedPreferences("e621_local", Context.MODE_PRIVATE)
        val raw = prefs.getString("bookmarks", null)
        if (raw == null) return
        val posts = PostJson.decodeList(raw)
        if (posts.isNotEmpty() && dao.count() == 0) {
            dao.replaceAll(posts.mapIndexed { index, post ->
                BookmarkEntity(postId = post.id, position = index, payload = PostJson.toJson(post).toString())
            })
        }
        prefs.edit().remove("bookmarks").commit()
        if (prefs.all.isEmpty()) {
            appContext.getSharedPreferences("e621_local", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
