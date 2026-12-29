package net.exyz.app.ui.gallery

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.intercept.Interceptor
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.Options
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import net.exyz.app.R
import net.exyz.app.data.Credentials
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.LocalMediaCacheScope
import net.exyz.app.ui.media.MediaCacheScope
import net.exyz.app.ui.pools.PoolCard
import net.exyz.app.ui.post.CommentAvatar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ThumbnailRetryTest {
    @get:Rule val compose = createComposeRule()

    private val thumbnailUrl = "https://example.invalid/42/preview.png"
    private val post = Post(
        id = 42, preview = thumbnailUrl, sample = "", original = "", video = "", ext = "png",
        width = 300, height = 300, score = 0, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false,
    )
    private val display = GalleryDisplaySettings(
        titleMode = ThumbnailTitleMode.ID,
        bookmarkPlacement = ActionPlacement.HIDDEN,
        favoritePlacement = ActionPlacement.HIDDEN,
    )
    private lateinit var imageLoader: ImageLoader

    @After fun shutDownImageLoader() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as? ImageLoaderFactory
        if (app != null) Coil.setImageLoader(app)
        if (::imageLoader.isInitialized) imageLoader.shutdown()
    }

    @Test fun gridThumbnailRetryReloadsWhileTitleRemainsClickable() = assertRetryAndOpen { open ->
        Box(Modifier.width(112.dp)) {
            PostCard(
                post = post, saved = false, rank = null, display = display, previewSize = null,
                favoritePending = false, showStats = false, enabled = true,
                open = open, bookmark = {}, favorite = {},
            )
        }
    }

    @Test fun listThumbnailRetryReloadsWhileTitleRemainsClickable() = assertRetryAndOpen { open ->
        PostListRow(
            post = post, saved = false, rank = null, display = display,
            favoritePending = false, showStats = false, enabled = true,
            open = open, bookmark = {}, favorite = {},
        )
    }

    @Test fun retryAfterFallbackReloadsThePrimaryUrl() {
        val urls = listOf("https://example.invalid/42/original.png", thumbnailUrl)
        assertRetryAndOpen(urls) { open ->
            Surface(onClick = open) {
                Column {
                    ArtworkImage(urls, post.id, Modifier.size(120.dp))
                    Text("#42")
                }
            }
        }
    }

    @Test fun profileAvatarAndPoolCoverUseTheActiveAccountsMemoryAndDiskKeys() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val requests = CopyOnWriteArrayList<ImageRequest>()
        imageLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    requests.add(chain.request)
                    throw IOException("Offline")
                }
            })
        }.build()
        Coil.setImageLoader(imageLoader)
        val active = mutableStateOf(MediaCacheScope(Site.BLEP, Credentials("reader", "old", "7")))
        val pool = PoolSummary(1, "Test", "", "series", true, 1, listOf(post.id))
        val cover = "https://example.invalid/cover.png"
        compose.setContent {
            CompositionLocalProvider(LocalMediaCacheScope provides active.value) {
                Column {
                    CommentAvatar(thumbnailUrl, "Author")
                    PoolCard(pool, cover, onOpenPool = {})
                }
            }
        }
        fun checkRequests() {
            compose.waitUntil(5_000) { requests.map { it.data }.containsAll(listOf(cover, thumbnailUrl)) }
            for (request in requests) {
                val key = active.value.key(request.data.toString())
                assertEquals(key, request.memoryCacheKey?.key)
                assertEquals(key, request.diskCacheKey)
            }
        }
        checkRequests()
        compose.runOnIdle {
            requests.clear()
            active.value = MediaCacheScope(Site.BLEP, Credentials("reader", "new", "8"))
        }
        checkRequests()
    }

    private fun assertRetryAndOpen(
        urls: List<String> = listOf(thumbnailUrl),
        content: @Composable (() -> Unit) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val requests = CopyOnWriteArrayList<String>()
        val failingFetcher = object : Fetcher.Factory<Uri> {
            override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher =
                object : Fetcher {
                    override suspend fun fetch(): FetchResult {
                        requests.add(data.toString())
                        throw IOException("Thumbnail unavailable")
                    }
                }
        }
        imageLoader = ImageLoader.Builder(context)
            .components { add(failingFetcher) }
            .build()
        Coil.setImageLoader(imageLoader)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                content { opened++ }
            }
        }

        val description = context.getString(R.string.retry_image)
        val retryNodes = compose.onAllNodesWithContentDescription(description)
        compose.waitUntil(timeoutMillis = 5_000) { retryNodes.fetchSemanticsNodes().isNotEmpty() }
        assertEquals(urls, requests.toList())
        compose.onNodeWithContentDescription(description)
            .assertIsDisplayed()
            .assertHasClickAction()
            .performTouchInput { click() }

        val expectedRequests = urls + urls
        compose.waitUntil(timeoutMillis = 5_000) {
            requests.size >= expectedRequests.size && retryNodes.fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(expectedRequests, requests.toList())
        compose.runOnIdle { assertEquals(0, opened) }

        compose.onNodeWithText("#42", useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, opened) }
    }
}
