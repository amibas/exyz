package net.exyz.app.ui.media

import androidx.activity.compose.LocalActivity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import kotlin.math.roundToInt
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.VideoSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.LocalCornerScale
import net.exyz.app.ui.theme.appCornerShape
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.data.SettingsRepository
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import net.exyz.app.R

// Owned by the detail screen, not by the recyclable LazyColumn item.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberVideoPlayer(key: Any?, url: String, visible: Boolean): ExoPlayer {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { SettingsRepository.get(context) }
    var position by rememberSaveable(key) { mutableLongStateOf(0L) }
    val player = remember(key) {
        ExoPlayer.Builder(context).build().apply {
            volume = store.settings.value.playbackVolume.coerceIn(0f, 1f)
            repeatMode = if (store.settings.value.playbackLoop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setMediaItem(MediaItem.fromUri(url), position)
        }
    }
    var currentUrl by remember(key) { mutableStateOf(url) }
    LaunchedEffect(player, url) {
        if (url != currentUrl) {
            val resumeAt = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
            val shouldResume = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            currentUrl = url
            player.setMediaItem(MediaItem.fromUri(url), resumeAt)
            player.prepareOnVideoSurface()
            player.playWhenReady = shouldResume
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleResumeEffect(player) {
        onPauseOrDispose {
            position = player.currentPosition
            player.pause()
        }
    }
    LaunchedEffect(player, visible) {
        if (!visible) player.pause()
    }
    return player
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoPlayer(
    player: ExoPlayer,
    modifier: Modifier,
    fullscreen: Boolean,
    preview: String = "",
    previewBitmap: ImageBitmap? = null,
    changeScreen: ((Boolean) -> Unit)? = null,
) {
    var failed by remember(player) { mutableStateOf(player.playerError != null) }
    var buffering by remember(player) { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
            }
            override fun onSurfaceSizeChanged(width: Int, height: Int) {
                if (player.playbackState == Player.STATE_IDLE && player.playerError == null) {
                    player.prepareOnVideoSurface()
                }
            }
        }
        player.addListener(listener)
        if (player.playbackState == Player.STATE_IDLE && !failed) player.prepareOnVideoSurface()
        onDispose { player.removeListener(listener) }
    }

    Box(modifier, contentAlignment = Alignment.Center) {
        PlayerSurface(player, fullscreen, preview, previewBitmap, changeScreen)
        if (failed) {
            TextButton({ failed = false; player.prepare() }) {
                Text(stringResource(R.string.playback_failed) + " " + stringResource(R.string.retry))
            }
        } else if (buffering) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface.copy(alpha = .92f)) {
                ExpressiveLoadingIndicator(Modifier.padding(14.dp).size(24.dp))
            }
        }
    }
}

// Preparing without a display surface can flicker on Android 15 (androidx/media#2059).
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun ExoPlayer.prepareOnVideoSurface() {
    val size = surfaceSize
    if (size.width > 0 && size.height > 0) prepare()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerSurface(
    player: ExoPlayer,
    fullscreen: Boolean,
    preview: String,
    previewBitmap: ImageBitmap?,
    changeScreen: ((Boolean) -> Unit)?,
) {
    val context = LocalContext.current
    val background = if (fullscreen) Color.Black else MaterialTheme.colorScheme.surfaceContainer
    val fallback = remember(background) { ColorDrawable(background.toArgb()) }
    val localPoster = remember(context, previewBitmap) {
        previewBitmap?.let { BitmapDrawable(context.resources, it.asAndroidBitmap()) }
    }
    val remotePoster by produceState<Drawable?>(null, context, preview, localPoster) {
        value = null
        if (localPoster == null && preview.isNotBlank()) {
            val request = ImageRequest.Builder(context).data(preview).build()
            value = (context.imageLoader.execute(request) as? SuccessResult)?.drawable
        }
    }
    // Keep the poster below the touch controls. PlayerView hides its shutter when a frame renders.
    val poster = localPoster ?: remotePoster ?: fallback
    val onChangeScreen by rememberUpdatedState(changeScreen)
    AndroidView(
        factory = { viewContext ->
            (LayoutInflater.from(viewContext).inflate(R.layout.exyz_player_view, null) as PlayerView).apply {
                setKeepContentOnPlayerReset(true)
                // Media3 also notifies its listener for programmatic state changes.
                setFullscreenButtonState(fullscreen)
                if (changeScreen != null) setFullscreenButtonClickListener { onChangeScreen?.invoke(it) }
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
        update = { view ->
            val shutter = view.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)
            if (shutter.background !== poster) shutter.background = poster
            if (view.player !== player) view.player = player
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackActions(
    player: ExoPlayer,
    sources: List<VideoSource>,
    selected: VideoSource?,
    onSelect: (VideoSource) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { SettingsRepository.get(context) }
    var loop by remember(player) { mutableStateOf(player.repeatMode == Player.REPEAT_MODE_ONE) }
    FlowRow(
        Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.align(Alignment.CenterVertically)) {
            QualityMenu(sources, selected, onSelect)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(
                checked = loop,
                onCheckedChange = { enabled ->
                    loop = enabled
                    player.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    store.setPlaybackLoop(enabled)
                    if (enabled && player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0)
                        player.play()
                    }
                },
            )
            Text(stringResource(R.string.video_loop), Modifier.padding(start = 4.dp, end = 12.dp), maxLines = 1)
            VolumeMenu(player, store)
        }
    }
}

@Composable
private fun VolumeMenu(player: ExoPlayer, store: SettingsRepository) {
    var open by remember(player) { mutableStateOf(false) }
    val volumeState = remember(player) { SliderState(value = player.volume) }
    val volume = volumeState.value
    var lastVolume by remember(player) {
        mutableFloatStateOf(store.settings.value.playbackLastVolume.coerceIn(0.01f, 1f))
    }
    val muted = volume == 0f
    val icon = painterResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up)
    val label = stringResource(R.string.video_volume)
    val percent = "${(volume * 100).roundToInt()}%"

    fun setVolume(value: Float) {
        volumeState.value = value
        player.volume = value
    }

    fun saveVolume() {
        val currentVolume = volumeState.value
        if (currentVolume > 0f) lastVolume = currentVolume
        store.setPlaybackVolume(currentVolume, lastVolume)
    }

    Box {
        FilledTonalIconButton(
            onClick = { open = true },
            modifier = Modifier.semantics { stateDescription = percent },
        ) {
            Icon(icon, contentDescription = label)
        }
        PlaybackMenu(open, onDismiss = { open = false }) {
            Row(
                Modifier.width(288.dp).padding(start = 4.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    if (!muted) lastVolume = volume
                    setVolume(if (muted) lastVolume else 0f)
                    saveVolume()
                }) {
                    Icon(icon, stringResource(if (muted) R.string.video_unmute else R.string.video_mute))
                }
                Slider(
                    state = volumeState,
                    onValueChange = ::setVolume,
                    onValueChangeFinished = ::saveVolume,
                    modifier = Modifier.weight(1f).semantics { contentDescription = label },
                )
                Text(
                    percent,
                    modifier = Modifier.widthIn(min = 52.dp),
                    textAlign = TextAlign.End,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun PlaybackMenu(open: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = open,
        onDismissRequest = onDismiss,
        offset = DpOffset(0.dp, 6.dp),
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
        content = content,
    )
}

@Composable
private fun QualityMenu(sources: List<VideoSource>, currentSelection: VideoSource?, onSelect: (VideoSource) -> Unit) {
    val cornerScale = LocalCornerScale.current
    if (sources.isEmpty()) return
    val current = currentSelection ?: sources.first()
    val label = videoSourceLabel(current)
    var open by remember { mutableStateOf(false) }
    if (sources.size <= 1) {
        Text(
            stringResource(R.string.quality_menu_label, label),
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Box {
        FilledTonalButton(
            onClick = { open = true },
            contentPadding = PaddingValues(start = 12.dp, end = 6.dp),
            modifier = Modifier.height(40.dp),
            shape = appFullShape(),
        ) {
            Text(
                stringResource(R.string.quality_menu_label, label),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = stringResource(R.string.quality_video),
                modifier = Modifier.size(18.dp),
            )
        }
        PlaybackMenu(open, onDismiss = { open = false }) {
            Column(
                Modifier.widthIn(min = 248.dp).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                sources.forEach { source ->
                    val active = source.url == current.url
                    val container = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                    val content = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                    DropdownMenuItem(
                        text = {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    videoSourceLabel(source),
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                )
                                if (source.width > 0 && source.height > 0) {
                                    Text(
                                        "${source.width} × ${source.height}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) content.copy(alpha = 0.78f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        },
                        trailingIcon = {
                            if (active) {
                                Icon(Icons.Default.Check, null, Modifier.size(18.dp))
                            } else {
                                Spacer(Modifier.size(18.dp))
                            }
                        },
                        colors = MenuDefaults.itemColors(
                            textColor = content,
                            trailingIconColor = content,
                        ),
                        onClick = {
                            open = false
                            if (!active) onSelect(source)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(container, appCornerShape(cornerScale, 8.dp))
                            .semantics { selected = active },
                    )
                }
            }
        }
    }
}

@Composable
private fun videoSourceLabel(source: VideoSource): String = when (source.kind.lowercase()) {
    "original" -> stringResource(R.string.quality_video_original)
    "mp4" -> stringResource(R.string.quality_video_mp4)
    "720p" -> stringResource(R.string.quality_video_720p)
    "480p" -> stringResource(R.string.quality_video_480p)
    "video", "" -> stringResource(R.string.quality_video_fallback)
    else -> source.kind
}

@Composable
internal fun FullscreenVideo(
    player: ExoPlayer,
    orientation: FullscreenOrientation,
    exit: () -> Unit,
    preview: String = "",
    previewBitmap: ImageBitmap? = null,
) {
    val view = LocalView.current
    val activity = requireNotNull(LocalActivity.current)
    DisposableEffect(view, activity, orientation) {
        val previousOrientation = activity.requestedOrientation
        val features = activity.packageManager
        val requested = if (activity.isInMultiWindowMode) null else when (orientation) {
            FullscreenOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                .takeIf { features.hasSystemFeature(PackageManager.FEATURE_SCREEN_LANDSCAPE) }
            FullscreenOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                .takeIf { features.hasSystemFeature(PackageManager.FEATURE_SCREEN_PORTRAIT) }
            FullscreenOrientation.SYSTEM -> null
        }
        if (requested != null) activity.requestedOrientation = requested
        val bars = WindowCompat.getInsetsController(activity.window, view)
        val previous = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = previous
            if (requested != null) activity.requestedOrientation = previousOrientation
        }
    }
    VideoPlayer(
        player,
        Modifier.fillMaxSize().background(Color.Black),
        fullscreen = true,
        preview = preview,
        previewBitmap = previewBitmap,
    ) { active ->
        if (!active) exit()
    }
}
