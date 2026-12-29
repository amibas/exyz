package net.exyz.app.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import net.exyz.app.data.Credentials
import net.exyz.app.data.identityFor
import net.exyz.app.model.Site

/** Viewer state and cached HTTP media may be reused only within the originating account. */
@ConsistentCopyVisibility
internal data class MediaCacheScope private constructor(val site: Site, val account: String) {
    constructor(site: Site, auth: Credentials) : this(site, auth.identityFor(site))

    fun key(url: String): String = "media:${site.id}:${account.length}:$account:$url"
}

internal val LocalMediaCacheScope = staticCompositionLocalOf { MediaCacheScope(Site.DEFAULT, Credentials.ANONYMOUS) }

internal fun ImageRequest.Builder.scopedMedia(url: String, scope: MediaCacheScope, staticFrame: Boolean = false) =
    data(url).apply {
        if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            val key = scope.key(url)
            diskCacheKey(key)
            memoryCacheKey(if (staticFrame) "static:$key" else key)
        }
    }

@Composable
internal fun rememberMediaRequest(url: String): ImageRequest {
    val context = LocalContext.current
    val scope = LocalMediaCacheScope.current
    return remember(context, scope, url) { ImageRequest.Builder(context).scopedMedia(url, scope).build() }
}
