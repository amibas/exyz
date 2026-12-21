package net.exyz.app.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.json.JSONObject

internal class BookmarkRepository(context: Context, private val site: Site) {
    private val appContext = context.applicationContext
    private val dao = AppDatabase.get(appContext).bookmarkDao()
    private val mutex = locks.getValue(site)

    suspend fun load(): List<Post> = withContext(Dispatchers.IO) {
        mutex.withLock {
            migrateLegacy()
            dao.loadAll(site.id).mapNotNull { entity ->
                runCatching { PostJson.fromJson(JSONObject(entity.payload), site).copy(favorited = false) }.getOrNull()
            }
        }
    }

    fun replaceAll(posts: List<Post>) {
        check(posts.all { it.site == site })
        // Persist user edits even if the originating screen closes before Room is available.
        writes.launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    migrateLegacy()
                    dao.replaceAll(site.id, posts.mapIndexed { index, post -> entity(index, post) })
                }
            }
        }
    }

    private fun entity(index: Int, post: Post) = BookmarkEntity(
        site = site.id,
        postId = post.id,
        position = index,
        payload = PostJson.toJson(post.copy(favorited = false)).toString(),
    )

    private suspend fun migrateLegacy() {
        if (site != Site.E621) return
        val prefs = appContext.getSharedPreferences("e621_local", Context.MODE_PRIVATE)
        val raw = prefs.getString("bookmarks", null)
        if (raw == null) return
        val posts = PostJson.decodeList(raw, Site.E621)
        if (posts.isNotEmpty() && dao.count(Site.E621.id) == 0) {
            dao.replaceAll(
                Site.E621.id,
                posts.mapIndexed(::entity),
            )
        }
        // Persist the removal before Room can become empty and trigger legacy reimport on restart.
        prefs.edit(commit = true) { remove("bookmarks") }
    }

    private companion object {
        val locks = Site.entries.associateWith { Mutex() }
        val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
