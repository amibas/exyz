package net.exyz.app.ui.media

import androidx.activity.compose.LocalActivity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import kotlin.math.roundToInt
import coil.compose.AsyncImage
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.VideoSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import net.exyz.app.ui.navigation.ImmersiveUi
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.compose.material3.Player as Media3Player
import androidx.media3.ui.compose.material3.PlayerDefaults
import androidx.media3.ui.compose.material3.buttons.PlaybackSpeedToggleButton
import androidx.media3.ui.compose.material3.buttons.SeekBackButton
import androidx.media3.ui.compose.material3.buttons.SeekForwardButton
import androidx.media3.ui.compose.material3.indicator.ProgressSlider
import net.exyz.app.EXYZ_USER_AGENT
import kotlinx.coroutines.delay
import net.exyz.app.R

// Owned by the detail screen, not by the recyclable LazyColumn item.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberVideoPlayer(
    key: Any?,
    url: String,
    initialVolume: Float,
    initialLoop: Boolean,
): ExoPlayer {
    val context = LocalContext.current.applicationContext
    var position by rememberSaveable(key) { mutableLongStateOf(0L) }
    val player = remember(key) {
        val http = DefaultHttpDataSource.Factory().setUserAgent(EXYZ_USER_AGENT)
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
        ExoPlayer.Builder(context).setMediaSourceFactory(sources).build().apply {
            volume = initialVolume.coerceIn(0f, 1f)
            repeatMode = if (initialLoop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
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
    return player
}

@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
internal fun VideoPlayer(
    player: ExoPlayer,
    modifier: Modifier,
    fullscreen: Boolean,
    preview: String = "",
    previewBitmap: ImageBitmap? = null,
    onOpened: (() -> Unit)? = null,
    onOpenFailed: (() -> Unit)? = null,
    changeScreen: ((Boolean) -> Unit)? = null,
) {
    val opened = androidx.compose.runtime.rememberUpdatedState(onOpened)
    val failed = androidx.compose.runtime.rememberUpdatedState(onOpenFailed)
    var showControls by remember(player) { mutableStateOf(true) }
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var surfaceReady by remember(player) { mutableStateOf(player.hasVideoSurface()) }
    val progressInteractions = remember { MutableInteractionSource() }
    val seeking by progressInteractions.collectIsDraggedAsState()
    val speedInteractions = remember { MutableInteractionSource() }
    val changingSpeed by speedInteractions.collectIsPressedAsState()
    DisposableEffect(player) {
        fun prepareIfIdle() {
            if (surfaceReady && player.playbackState == Player.STATE_IDLE && player.playerError == null) {
                player.prepareOnVideoSurface()
            }
        }
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { opened.value?.invoke() }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed.value?.invoke() }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (!isPlaying) showControls = true
            }

            override fun onSurfaceSizeChanged(width: Int, height: Int) {
                surfaceReady = width > 0 && height > 0
                prepareIfIdle()
            }
        }
        player.addListener(listener)
        prepareIfIdle()
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(playing, showControls, seeking, changingSpeed) {
        if (playing && showControls && !seeking && !changingSpeed) {
            delay(3_500)
            showControls = false
        }
    }

    val background = if (fullscreen) Color.Black else MaterialTheme.colorScheme.surfaceContainer
    val controlsLabel = stringResource(if (showControls) R.string.video_hide_controls else R.string.video_show_controls)
    val controlShape = appFullShape()
    val controlBackground = Color.Black.copy(alpha = .72f)
    val controlInset = if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout) else Modifier
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Media3Player(
            player = player,
            modifier = modifier.background(background).clickable(
                interactionSource = null,
                indication = null,
                onClickLabel = controlsLabel,
                onClick = { showControls = !showControls },
            ),
            keepContentOnReset = true,
            shutter = {
                Box(Modifier.fillMaxSize().background(background)) {
                    if (previewBitmap != null) {
                        Image(previewBitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else if (preview.isNotBlank()) {
                        AsyncImage(rememberMediaRequest(preview), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            },
            showControls = showControls,
            topControls = { current, visible ->
                PlayerDefaults.TopControls(current, visible, Modifier.fillMaxWidth().then(controlInset).padding(8.dp)) {
                    Row(
                        Modifier.align(Alignment.TopEnd).clip(controlShape).background(controlBackground),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlaybackSpeedToggleButton(
                            current,
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            interactionSource = speedInteractions,
                        )
                        if (changeScreen != null) {
                            IconButton(onClick = { changeScreen(!fullscreen) }) {
                                Icon(
                                    painterResource(if (fullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen),
                                    stringResource(if (fullscreen) R.string.video_exit_fullscreen else R.string.video_enter_fullscreen),
                                )
                            }
                        }
                    }
                }
            },
            centerControls = { current, visible ->
                PlayerDefaults.CenterControls(
                    player = current.takeIf { surfaceReady },
                    visible = visible,
                    backSecondary = {},
                    back = {
                        SeekBackButton(
                            it,
                            modifier = Modifier.size(48.dp).background(controlBackground, controlShape),
                            contentDescription = { stringResource(R.string.video_seek_back, seekBackAmountMs / 1_000) },
                        )
                    },
                    forward = {
                        SeekForwardButton(
                            it,
                            modifier = Modifier.size(48.dp).background(controlBackground, controlShape),
                            contentDescription = { stringResource(R.string.video_seek_forward, seekForwardAmountMs / 1_000) },
                        )
                    },
                    forwardSecondary = {},
                )
            },
            bottomControls = { current, visible ->
                PlayerDefaults.BottomControls(current, visible, controlInset) {
                    ProgressSlider(it, interactionSource = progressInteractions)
                }
            },
        )
    }
}

// Preparing without a display surface can flicker on Android 15 (androidx/media#2059).
@androidx.annotation.OptIn(UnstableApi::class)
private fun ExoPlayer.hasVideoSurface(): Boolean {
    val size = surfaceSize
    return size.width > 0 && size.height > 0
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun ExoPlayer.prepareOnVideoSurface() {
    if (hasVideoSurface()) prepare()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackActions(
    player: ExoPlayer,
    sources: List<VideoSource>,
    selected: VideoSource?,
    onSelect: (VideoSource) -> Unit,
    initialLastVolume: Float = 1f,
    onLoopChanged: (Boolean) -> Unit = {},
    onVolumeChanged: (Float, Float) -> Unit = { _, _ -> },
) {
    var loop by remember(player) { mutableStateOf(player.repeatMode == Player.REPEAT_MODE_ONE) }
    FlowRow(
        Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.align(Alignment.CenterVertically)) {
            QualityMenu(sources, selected, onSelect)
        }
        Row(
            Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp)
                .toggleable(loop, role = Role.Switch) { enabled ->
                    loop = enabled
                    player.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    onLoopChanged(enabled)
                    if (enabled && player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0)
                        player.play()
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = loop, onCheckedChange = null)
            Text(stringResource(R.string.video_loop), Modifier.padding(start = 4.dp, end = 12.dp))
        }
        Box(Modifier.align(Alignment.CenterVertically)) {
            VolumeMenu(player, initialLastVolume, onVolumeChanged)
        }
    }
}

@Composable
private fun VolumeMenu(
    player: ExoPlayer,
    initialLastVolume: Float,
    onVolumeChanged: (Float, Float) -> Unit,
) {
    var open by remember(player) { mutableStateOf(false) }
    val volumeState = remember(player) { SliderState(value = player.volume) }
    val volume = volumeState.value
    var lastVolume by remember(player) {
        mutableFloatStateOf(initialLastVolume.coerceIn(0.01f, 1f))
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
        onVolumeChanged(currentVolume, lastVolume)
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
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = label
                        stateDescription = percent
                    },
                )
                Text(
                    percent,
                    modifier = Modifier.widthIn(min = 52.dp).clearAndSetSemantics {},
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
                contentDescription = null,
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
    ImmersiveUi {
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
}
