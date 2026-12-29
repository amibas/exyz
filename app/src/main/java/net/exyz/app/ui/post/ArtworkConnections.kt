package net.exyz.app.ui.post

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.eligibleArtistTags
import net.exyz.app.model.passesContentFilter
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.artworkCandidates
import net.exyz.app.ui.theme.appFullShape

internal class ArtworkConnectionsCache(
    scope: CoroutineScope,
    isCurrent: () -> Boolean = { true },
) {
    val searches = ConnectionRequests<String, List<Post>>(scope, isCurrent)
    val poolBatches = ConnectionRequests<List<Long>, net.exyz.app.state.PoolBatchFetchResult>(scope, isCurrent)
    val pools = ConnectionRequests<Long, ArtworkPool>(scope, isCurrent)

    fun clear() {
        searches.clear()
        poolBatches.clear()
        pools.clear()
    }
}

internal class ConnectionRequests<K, T>(
    private val scope: CoroutineScope,
    private val isCurrent: () -> Boolean = { true },
) {
    private val results = mutableStateMapOf<K, Result<T>?>()
    private val waiters = mutableMapOf<K, CompletableDeferred<Result<T>>>()
    private val generations = mutableMapOf<K, Long>()
    private var nextGeneration = 0L

    operator fun get(request: K): Result<T>? = results[request]

    fun prime(request: K, value: T) {
        generations[request] = ++nextGeneration
        val ok = Result.success(value)
        results[request] = ok
        waiters.remove(request)?.complete(ok)
    }

    fun clear() {
        nextGeneration++
        val pending = waiters.values.toList()
        waiters.clear()
        generations.clear()
        results.clear()
        val cancelled = CancellationException("Connection cache cleared")
        pending.forEach { it.completeExceptionally(cancelled) }
    }

    suspend fun await(request: K, fetch: suspend (K) -> T, retry: Boolean = false): Result<T> {
        val existing = results[request]
        if (existing != null && !retry) return existing
        return startOrJoin(request, fetch, retry).await()
    }

    fun load(request: K, fetch: suspend (K) -> T, retry: Boolean = false) {
        startOrJoin(request, fetch, retry)
    }

    private fun startOrJoin(
        request: K,
        fetch: suspend (K) -> T,
        retry: Boolean,
    ): CompletableDeferred<Result<T>> {
        val existing = results[request]
        if (existing != null && !retry) {
            return CompletableDeferred(existing)
        }
        waiters[request]?.let { if (it.isActive) return it }
        val token = ++nextGeneration
        generations[request] = token
        results[request] = null
        val deferred = CompletableDeferred<Result<T>>()
        waiters[request] = deferred
        scope.launch {
            try {
                val value = fetch(request)
                if (generations[request] != token || !isCurrent()) {
                    if (generations[request] == token) {
                        results.remove(request)
                        waiters.remove(request, deferred)
                    }
                    deferred.completeExceptionally(CancellationException("Stale connection response"))
                    return@launch
                }
                val ok = Result.success(value)
                results[request] = ok
                waiters.remove(request, deferred)
                deferred.complete(ok)
            } catch (cancelled: CancellationException) {
                if (generations[request] == token) {
                    results.remove(request)
                    waiters.remove(request, deferred)
                }
                deferred.completeExceptionally(cancelled)
                throw cancelled
            } catch (error: Exception) {
                if (generations[request] == token && isCurrent()) {
                    val fail = Result.failure<T>(error)
                    results[request] = fail
                    waiters.remove(request, deferred)
                    deferred.complete(fail)
                } else {
                    if (generations[request] == token) {
                        results.remove(request)
                        waiters.remove(request, deferred)
                    }
                    deferred.completeExceptionally(CancellationException("Stale connection failure"))
                }
            }
        }.invokeOnCompletion { cause ->
            if (cause != null) deferred.completeExceptionally(cause)
        }
        return deferred
    }
}

@Composable
internal fun ArtworkConnections(
    post: Post,
    safe: Boolean,
    rules: Blacklist,
    showStats: Boolean,
    loadRelated: suspend (String) -> List<Post>,
    openPool: (Long) -> Unit,
    open: (Post) -> Unit,
    search: (String) -> Unit,
    cache: ArtworkConnectionsCache,
    subscribedArtists: Set<String> = emptySet(),
    onToggleArtistSubscription: (String) -> Unit = {},
    blockAuthors: Boolean = false,
) {
    val relatedIds = remember(post.parentId, post.childIds, post.id) {
        (listOfNotNull(post.parentId) + post.childIds).distinct().filter { it != post.id }
    }
    val eligibleArtists = remember(post.artists) { eligibleArtistTags(post.artists) }
    var selectedArtist by rememberSaveable(post.site, post.id) { mutableStateOf<String?>(null) }
    val artist = selectedArtist?.takeIf { it in eligibleArtists } ?: eligibleArtists.firstOrNull()
    val fromArtist = post.relationshipsKnown
    if (post.poolIds.isEmpty() && relatedIds.isEmpty() && (!fromArtist || artist == null)) return
    val visible: (Post) -> Boolean = { it.passesContentFilter(safe, rules, blockAuthors) }

    if (post.poolIds.isNotEmpty()) DetailCard {
        ConnectionHeading(stringResource(R.string.artwork_pools))
        Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
            for (id in post.poolIds.distinct()) {
                TextButton({ openPool(id) }) { Text(stringResource(R.string.artwork_pool_id, id)) }
            }
        }
    }
    if (relatedIds.isNotEmpty()) DetailCard {
        ConnectionHeading(stringResource(R.string.artwork_related))
        PagedConnections(relatedIds, post.id, post.parentId, showStats, cache.searches, loadRelated, visible, open)
    }
    if (fromArtist && artist != null) {
        val query = "$artist -id:${post.id}"
        val subscribed = artist in subscribedArtists
        DetailCard {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        top = 12.dp,
                        end = 12.dp,
                        bottom = if (eligibleArtists.size > 1) 4.dp else 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.artwork_same_artist),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (eligibleArtists.size == 1) {
                        Text(
                            artist,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (subscribed) {
                    FilledTonalButton(
                        onClick = { onToggleArtistSubscription(artist) },
                        shape = appFullShape(),
                    ) { Text(stringResource(R.string.artist_subscribed)) }
                } else {
                    OutlinedButton(
                        onClick = { onToggleArtistSubscription(artist) },
                        shape = appFullShape(),
                    ) { Text(stringResource(R.string.artist_subscribe)) }
                }
            }
            if (eligibleArtists.size > 1) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(eligibleArtists, key = { it }) { candidate ->
                        FilterChip(
                            selected = candidate == artist,
                            onClick = { selectedArtist = candidate },
                            label = { Text(candidate) },
                        )
                    }
                }
            }
            LoadConnection(query, cache.searches, loadRelated) { posts ->
                val matches = posts.asSequence().filter(visible).filter { it.id != post.id }.take(8).toList()
                if (matches.isEmpty()) ConnectionMessage(stringResource(R.string.artwork_connections_empty))
                else ArtworkRow(matches, post.id, null, showStats, open)
            }
            TextButton({ search(artist) }, Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.artwork_view_artist))
            }
        }
    }
}

@Composable
private fun PagedConnections(
    ids: List<Long>,
    current: Long,
    parent: Long?,
    showStats: Boolean,
    requests: ConnectionRequests<String, List<Post>>,
    load: suspend (String) -> List<Post>,
    visible: (Post) -> Boolean,
    open: (Post) -> Unit,
) {
    if (ids.isEmpty()) {
        ConnectionMessage(stringResource(R.string.artwork_connections_empty))
        return
    }
    val pageSize = 12
    val lastPage = (ids.size - 1) / pageSize
    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    val page = selectedPage.coerceIn(0, lastPage)
    val start = page * pageSize
    val batch = ids.subList(start, minOf(start + pageSize, ids.size))
    LoadConnection(batch.joinToString(",", prefix = "id:"), requests, load) { posts ->
        val byId = posts.filter(visible).associateBy(Post::id)
        val ordered = batch.mapNotNull(byId::get)
        if (ordered.isEmpty()) ConnectionMessage(stringResource(R.string.artwork_connections_empty))
        else ArtworkRow(ordered, current, parent, showStats, open)
    }
    if (lastPage > 0) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton({ selectedPage = page - 1 }, enabled = page > 0) {
            Text(stringResource(R.string.artwork_previous_page))
        }
        Text(stringResource(R.string.artwork_page_number, page + 1, lastPage + 1), style = MaterialTheme.typography.labelMedium)
        TextButton({ selectedPage = page + 1 }, enabled = page < lastPage) {
            Text(stringResource(R.string.artwork_next_page))
        }
    }
}

@Composable
internal fun <K, T> LoadConnection(
    request: K,
    requests: ConnectionRequests<K, T>,
    load: suspend (K) -> T,
    fallback: T? = null,
    wrap: @Composable (@Composable () -> Unit) -> Unit = { it() },
    render: @Composable (T) -> Unit,
) = key(request) {
    LaunchedEffect(requests, request) { requests.load(request, load) }
    wrap {
        val state = requests[request]
        when {
            state == null -> {
                if (fallback != null) render(fallback)
                else ConnectionMessage(stringResource(R.string.loading_art))
            }
            state.isFailure -> {
                if (fallback != null) {
                    render(fallback)
                } else {
                    ConnectionMessage(stringResource(R.string.artwork_connections_error))
                    TextButton({ requests.load(request, load, retry = true) }, Modifier.padding(horizontal = 8.dp)) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
            else -> render(state.getOrThrow())
        }
    }
}

@Composable
private fun ArtworkRow(
    posts: List<Post>, current: Long, parent: Long?, showStats: Boolean, open: (Post) -> Unit,
) {
    LazyRow(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(posts, key = Post::id) { post ->
            val title = if (post.id == parent) stringResource(R.string.artwork_parent) else "#${post.id}"
            val label = if (post.id == parent) "$title #${post.id}" else title
            Surface(onClick = { open(post) }, enabled = post.id != current,
                modifier = Modifier.width(132.dp)
                    .semantics { contentDescription = label },
                shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column {
                    ArtworkImage(artworkCandidates(post.preview.ifBlank { post.sample }), post.id,
                        Modifier.padding(6.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small),
                        ContentScale.Crop)
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                        Text("$title · ${post.ext.uppercase()} · ${post.rating.uppercase()}",
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                        if (showStats) Text(
                            stringResource(R.string.score, post.score) + " · " +
                                pluralStringResource(R.plurals.fav_count, post.favorites, post.favorites),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun ConnectionMessage(message: String) {
    Text(message, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
