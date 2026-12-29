package net.exyz.app.ui.post

import android.Manifest
import android.content.res.Resources
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.PoolDownloadFeedback
import net.exyz.app.data.PoolDownloadPreparation
import net.exyz.app.data.PoolDownloadReady
import net.exyz.app.data.PoolStartResult
import net.exyz.app.data.PoolDownloads
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post

internal fun PoolDownloadFeedback.text(resources: Resources): String = when {
    quantity != null -> resources.getQuantityString(messageRes, quantity, *args.toTypedArray())
    args.isEmpty() -> resources.getString(messageRes)
    else -> resources.getString(messageRes, *args.toTypedArray())
}

@Stable
internal class PoolDownloadAction(
    private val scope: CoroutineScope,
    private val loadPool: suspend (Long) -> ArtworkPool?,
    private val loadRelated: suspend (String) -> List<Post>,
    private val safe: () -> Boolean,
    private val rules: () -> Blacklist,
    private val needsStoragePermission: suspend (List<Post>) -> Boolean,
    private val startPool: suspend (PoolDownloadReady) -> PoolStartResult,
    private val requestStoragePermission: ((Boolean) -> Unit) -> Unit,
    private val report: (PoolDownloadFeedback) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val onPoolStarted: (List<Post>) -> Unit = {},
    private val blockAuthors: () -> Boolean = { false },
) {
    var loading by mutableStateOf(false)
        private set

    fun download(poolId: Long, knownPool: ArtworkPool? = null) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val preparation = withContext(io) {
                    PoolDownloads.prepare(
                        poolId = poolId,
                        knownPool = knownPool,
                        loadPool = loadPool,
                        loadRelated = loadRelated,
                        safe = safe(),
                        rules = rules(),
                        blockAuthors = blockAuthors(),
                    )
                }
                when (preparation) {
                    is PoolDownloadPreparation.Failed -> {
                        loading = false
                        report(preparation.feedback)
                    }
                    is PoolDownloadPreparation.Ready -> {
                        val ready = preparation.ready
                        val needsPermission = withContext(io) { needsStoragePermission(ready.posts) }
                        if (needsPermission) {
                            requestStoragePermission { granted ->
                                scope.launch { enqueue(ready, granted) }
                            }
                        } else {
                            enqueue(ready, permissionGranted = true)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                loading = false
                throw cancelled
            } catch (_: Exception) {
                loading = false
                report(PoolDownloadFeedback(R.string.download_pool_load_failed))
            }
        }
    }

    private suspend fun enqueue(ready: PoolDownloadReady, permissionGranted: Boolean) {
        try {
            val result = withContext(io) { startPool(ready) }
            loading = false
            report(PoolDownloads.queuedFeedback(ready, permissionGranted, result))
            if (result.queued > 0 || result.reused > 0) onPoolStarted(ready.posts)
        } catch (cancelled: CancellationException) {
            loading = false
            throw cancelled
        } catch (_: Exception) {
            loading = false
            report(PoolDownloadFeedback(R.string.download_failed))
        }
    }
}

@Composable
internal fun rememberPoolDownloadAction(
    loadPool: suspend (Long) -> ArtworkPool?,
    loadRelated: suspend (String) -> List<Post>,
    safe: Boolean,
    rules: Blacklist,
    downloads: DownloadCoordinator? = null,
    report: ((PoolDownloadFeedback) -> Unit)? = null,
    onPoolStarted: (List<Post>) -> Unit = {},
    blockAuthors: Boolean = false,
): PoolDownloadAction {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var pendingPermission by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingPermission
        pendingPermission = null
        pending?.invoke(granted)
    }
    val currentLoadPool by rememberUpdatedState(loadPool)
    val currentLoadRelated by rememberUpdatedState(loadRelated)
    val currentSafe by rememberUpdatedState(safe)
    val currentRules by rememberUpdatedState(rules)
    val currentBlockAuthors by rememberUpdatedState(blockAuthors)
    val currentReport by rememberUpdatedState(report)
    val currentOnPoolStarted by rememberUpdatedState(onPoolStarted)
    return remember(scope, context, resources, downloads) {
        PoolDownloadAction(
            scope = scope,
            loadPool = { currentLoadPool(it) },
            loadRelated = { currentLoadRelated(it) },
            safe = { currentSafe },
            rules = { currentRules },
            blockAuthors = { currentBlockAuthors },
            needsStoragePermission = { posts -> downloads?.poolNeedsStoragePermission(posts) ?: false },
            startPool = { ready ->
                downloads?.startPool(ready.poolId, ready.pool.name, ready.posts, ready.pool.postIds) ?: PoolStartResult(0, 0)
            },
            requestStoragePermission = { result ->
                pendingPermission = result
                permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            },
            report = { feedback ->
                val custom = currentReport
                if (custom != null) custom(feedback)
                else Toast.makeText(context, feedback.text(resources), Toast.LENGTH_SHORT).show()
            },
            onPoolStarted = { posts -> currentOnPoolStarted(posts) },
        )
    }
}
