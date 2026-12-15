package net.exyz.app.ui.media

import androidx.activity.compose.LocalActivity
import android.content.Context
import coil.compose.AsyncImage
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

private const val PREFS_NAME = "playback"
private const val PREF_LOOP = "loop"
private const val PREF_VOLUME = "volume"
private const val PREF_LAST_VOLUME = "last_volume"

// Owned by the detail screen, not by the recyclable LazyColumn item.
@Composable
internal fun rememberVideoPlayer(url: String, visible: Boolean): ExoPlayer {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    var position by rememberSaveable(url) { mutableLongStateOf(0L) }
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            volume = prefs.getFloat(PREF_VOLUME, 1f).coerceIn(0f, 1f)
            repeatMode = if (prefs.getBoolean(PREF_LOOP, false)) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setMediaItem(MediaItem.fromUri(url), position)
            prepare()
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
internal fun VideoPlayer(player: ExoPlayer, modifier: Modifier, fullscreen: Boolean, preview: String = "", changeScreen: (Boolean) -> Unit) {
    var failed by remember(player) { mutableStateOf(player.playerError != null) }
    var awaitingFrame by remember(player) { mutableStateOf(player.playbackState != Player.STATE_READY) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
            override fun onRenderedFirstFrame() { awaitingFrame = false }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    if (failed) Box(modifier, contentAlignment = Alignment.Center) {
        TextButton({ failed = false; player.prepare() }) {
            Text(stringResource(R.string.playback_failed) + " " + stringResource(R.string.retry))
        }
    } else Box(modifier, contentAlignment = Alignment.Center) {
        PlayerSurface(player, fullscreen, changeScreen)
        if (awaitingFrame) {
            if (preview.isNotBlank()) AsyncImage(preview, null, Modifier.fillMaxSize())
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface.copy(alpha = .92f)) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.5.dp)
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerSurface(player: ExoPlayer, fullscreen: Boolean, changeScreen: (Boolean) -> Unit) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                // Keep the loading spinner visible through the first prepare and later rebuffering.
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                // Media3 also notifies its listener for programmatic state changes.
                setFullscreenButtonState(fullscreen)
                setFullscreenButtonClickListener { changeScreen(it) }
                this.player = player
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
        update = { it.player = player },
    )
}

@Composable
internal fun PlaybackActions(player: ExoPlayer) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    var loop by remember(player) { mutableStateOf(player.repeatMode == Player.REPEAT_MODE_ONE) }
    var lastVolume by remember(player) {
        mutableFloatStateOf(prefs.getFloat(PREF_LAST_VOLUME, 1f).coerceIn(0f, 1f).coerceAtLeast(0.01f))
    }
    var volume by remember(player) {
        mutableFloatStateOf(prefs.getFloat(PREF_VOLUME, 1f).coerceIn(0f, 1f))
    }
    LaunchedEffect(player) { player.volume = volume }
    val muted = volume == 0f
    val volumeLabel = stringResource(R.string.video_volume)
    Row(
        Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).toggleable(loop, role = Role.Switch) { enabled ->
                loop = enabled
                player.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                prefs.edit().putBoolean(PREF_LOOP, enabled).apply()
                if (enabled && player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0)
                    player.play()
                }
            }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(loop, onCheckedChange = null)
            Text(stringResource(R.string.video_loop), Modifier.padding(start = 8.dp))
        }
        IconButton(onClick = {
            val next = if (volume > 0f) {
                lastVolume = volume
                prefs.edit().putFloat(PREF_LAST_VOLUME, lastVolume).apply()
                0f
            } else {
                lastVolume
            }
            volume = next
            player.volume = next
            prefs.edit().putFloat(PREF_VOLUME, next).apply()
        }) {
            Icon(
                painterResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up),
                contentDescription = stringResource(if (muted) R.string.video_unmute else R.string.video_mute),
            )
        }
        Slider(
            value = volume,
            onValueChange = { next ->
                volume = next
                if (next > 0f) lastVolume = next
                player.volume = next
            },
            onValueChangeFinished = {
                prefs.edit().putFloat(PREF_VOLUME, volume).putFloat(PREF_LAST_VOLUME, lastVolume).apply()
            },
            modifier = Modifier.weight(1f).semantics { contentDescription = volumeLabel },
            valueRange = 0f..1f,
        )
    }
}

@Composable
internal fun FullscreenVideo(player: ExoPlayer, exit: () -> Unit) {
    val view = LocalView.current
    val window = requireNotNull(LocalActivity.current).window
    DisposableEffect(view, window) {
        val bars = WindowCompat.getInsetsController(window, view)
        val previous = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = previous
        }
    }
    VideoPlayer(player, Modifier.fillMaxSize().background(Color.Black), fullscreen = true) { active ->
        if (!active) exit()
    }
}
