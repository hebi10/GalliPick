package com.hebi.gallipick.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.SurfaceView
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlaybackItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.delay
import kotlin.math.roundToLong

internal class PreviewPlaybackCoordinator {
    private var owner: Any? = null
    private var pause: (() -> Unit)? = null

    fun requestPlayback(owner: Any, onPause: () -> Unit) {
        if (this.owner !== owner) pause?.invoke()
        this.owner = owner
        pause = onPause
    }

    fun release(owner: Any) {
        if (this.owner === owner) { this.owner = null; pause = null }
    }

    fun pauseActive() {
        val active = pause
        owner = null
        pause = null
        active?.invoke()
    }
}

internal fun createPagerVideoView(context: Context): TextureView =
    TextureView(context).apply {
        // An offscreen page can be laid out without drawing. Give it a buffer before its first draw.
        setSurfaceTexture(SurfaceTexture(false))
    }

private class LocalVideoSession(val player: ExoPlayer, private val listener: Player.Listener) {
    var released = false
        private set

    fun release() {
        if (released) return
        released = true
        player.removeListener(listener)
        player.release()
    }
}

@OptIn(UnstableApi::class)
internal fun createLocalVideoPlayer(context: Context): ExoPlayer =
    // A neighboring page may hold the last hardware decoder. Try the next supported decoder on init failure.
    ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .build()

@Composable
internal fun VideoPreview(
    item: MediaItem,
    modifier: Modifier = Modifier,
    createPlayer: (Context) -> ExoPlayer = ::createLocalVideoPlayer,
    coordinator: PreviewPlaybackCoordinator? = null,
    controlLabel: String? = null,
    inPager: Boolean = false,
    active: Boolean = true,
    initialPositionMs: Long = 0L,
) {
    val start = if (item.durationMs > 0) initialPositionMs.coerceIn(0L, item.durationMs - 1L) else 0L
    key(item.uri, item.fingerprint, item.volumeVersion, start) {
        VideoPreviewContent(item, modifier, createPlayer, coordinator, controlLabel, inPager, active, start)
    }
}

@Composable
private fun VideoPreviewContent(
    item: MediaItem,
    modifier: Modifier,
    createPlayer: (Context) -> ExoPlayer,
    coordinator: PreviewPlaybackCoordinator?,
    controlLabel: String?,
    inPager: Boolean,
    active: Boolean,
    initialPositionMs: Long,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val started = rememberPreviewStarted()
    var attempt by remember { mutableIntStateOf(0) }
    var playbackEpoch by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(initialPositionMs) }
    var duration by remember { mutableLongStateOf(0L) }
    var failed by remember(attempt) { mutableStateOf(false) }
    var prepared by remember { mutableStateOf(false) }
    var firstFrameRendered by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubPosition by remember { mutableFloatStateOf(0f) }
    var videoAspect by remember { mutableStateOf<Float?>(null) }
    var session by remember { mutableStateOf<LocalVideoSession?>(null) }
    val playbackOwner = remember { Any() }

    fun stopSession() {
        val current = session
        session = null
        if (current != null) {
            position = current.player.currentPosition.coerceAtLeast(0L)
            current.release()
        }
        playing = false
        prepared = false
        firstFrameRendered = false
        scrubbing = false
        coordinator?.release(playbackOwner)
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
                stopSession()
                // Compose can skip the stopped frame during a quick return.
                playbackEpoch++
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stopSession()
        }
    }

    if (started && !failed) {
        DisposableEffect(context, attempt, playbackEpoch) {
            val player = try { createPlayer(context) } catch (_: Exception) {
                failed = true
                null
            }
            if (player == null) return@DisposableEffect onDispose {}
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (session?.player !== player) return
                    when (player.playbackState) {
                        Player.STATE_READY -> {
                            duration = player.duration.coerceAtLeast(0L)
                            prepared = true
                        }
                        Player.STATE_ENDED -> {
                            prepared = true
                            position = duration
                            coordinator?.release(playbackOwner)
                        }
                    }
                    playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (session?.player !== player || videoSize.height <= 0) return
                    videoAspect = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                        .takeIf { it.isFinite() && it > 0f }
                }

                override fun onRenderedFirstFrame() {
                    if (session?.player === player) firstFrameRendered = true
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (session?.player === player) failed = true
                }
            }
            val current = LocalVideoSession(player, listener)
            session = current
            videoAspect = null
            try {
                player.addListener(listener)
                player.playWhenReady = false
                player.setMediaItem(PlaybackItem.fromUri(Uri.parse(item.uri)), position)
                player.prepare()
            } catch (_: Exception) {
                failed = true
                stopSession()
            }
            onDispose { if (session === current) stopSession() }
        }
    }

    LaunchedEffect(session, active) {
        val current = session ?: return@LaunchedEffect
        if (!active) {
            current.player.pause()
            coordinator?.release(playbackOwner)
            playing = false
            scrubbing = false
        }
    }

    LaunchedEffect(session, prepared, started, active) {
        val current = session ?: return@LaunchedEffect
        while (active && started && prepared && !current.released) {
            position = current.player.currentPosition.coerceAtLeast(0L)
            delay(250L)
        }
    }

    Column(modifier.fillMaxWidth()) {
        val viewport = Modifier.weight(1f).fillMaxWidth().background(Color.Black)
        Box(viewport.then(
            if (controlLabel != null) Modifier.semantics { contentDescription = "$controlLabel 영상 표시 영역" } else Modifier,
        ), contentAlignment = Alignment.Center) {
            when {
                !started -> Text("앱으로 돌아온 뒤 재생 버튼을 눌러 주세요.", Modifier.padding(24.dp), color = Color.White)
                failed -> PreviewError("영상을 재생할 수 없습니다. 파일과 접근 권한을 확인해 주세요.") { attempt++ }
                else -> {
                    session?.let { current ->
                        key(current) {
                            val surfaceSize = videoAspect?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize()
                            val video = surfaceSize.semantics { contentDescription = "영상 미리보기: " + item.displayName }
                            // TextureView follows the pager's offset and clipping while being swiped.
                            if (inPager) {
                                AndroidView(
                                    factory = { createPagerVideoView(it).also(current.player::setVideoTextureView) },
                                    onRelease = { if (!current.released) current.player.clearVideoTextureView(it) },
                                    modifier = video,
                                )
                            } else {
                                AndroidView(
                                    factory = { SurfaceView(it).also(current.player::setVideoSurfaceView) },
                                    onRelease = { if (!current.released) current.player.clearVideoSurfaceView(it) },
                                    modifier = video,
                                )
                            }
                        }
                    }
                    if (!prepared || (inPager && !firstFrameRendered)) {
                        CircularProgressIndicator(Modifier.semantics { contentDescription = "영상을 여는 중" })
                    }
                }
            }
        }
        val actionLabel = if (playing) "일시정지" else "재생"
        val canControl = active && started && prepared && !failed
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = canControl,
                modifier = Modifier.then(if (controlLabel != null) {
                    Modifier.semantics { contentDescription = "$controlLabel 영상 $actionLabel" }
                } else Modifier),
                onClick = {
                    session?.let { current ->
                        val player = current.player
                        if (playing) {
                            player.pause()
                            coordinator?.release(playbackOwner)
                            playing = false
                        } else {
                            coordinator?.requestPlayback(playbackOwner) {
                                if (session === current) player.pause()
                                playing = false
                            }
                            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                            player.play()
                            playing = player.playWhenReady
                        }
                    }
                },
            ) {
                GalliIcon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(20.dp))
                Text(actionLabel)
            }
            val sliderMaximum = duration.coerceAtLeast(1L).toFloat()
            Slider(
                value = (if (scrubbing) scrubPosition else position.toFloat()).coerceIn(0f, sliderMaximum),
                onValueChange = {
                    if (!scrubbing) {
                        session?.player?.pause()
                        coordinator?.release(playbackOwner)
                        playing = false
                    }
                    scrubbing = true
                    scrubPosition = it
                },
                onValueChangeFinished = {
                    position = scrubPosition.roundToLong().coerceIn(0L, duration)
                    session?.player?.seekTo(position)
                    scrubbing = false
                },
                valueRange = 0f..sliderMaximum,
                enabled = canControl && duration > 0L,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = if (controlLabel == null) "영상 재생 위치" else "$controlLabel 영상 재생 위치"
                },
            )
        }
        Text(
            durationLabel(position) + " / " + durationLabel(duration),
            Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}
