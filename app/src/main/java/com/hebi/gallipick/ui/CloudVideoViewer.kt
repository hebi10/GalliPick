package com.hebi.gallipick.ui

import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudVideoDataSourceFactory
import com.hebi.gallipick.data.cloud.CloudVideoStreamCapability
import com.hebi.gallipick.data.cloud.safeCloudVideoPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Plays a verified cloud original through a byte source that keeps the signed URL in the app.
 */
@Composable
internal fun CloudVideoViewer(
    uid: String,
    original: CloudOriginal,
    backup: CloudBackup,
    dismiss: () -> Unit,
    offline: Boolean = false,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = AppSurface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(original.displayName, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("클라우드 스트리밍 · ${bytesLabel(original.sizeBytes)} · 기기에 저장하지 않음",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    TextAction("닫기", dismiss)
                }
                CloudVideoViewerContent(uid, original, backup, Modifier.weight(1f), offline = offline)
            }
        }
    }
}

@Composable
@OptIn(UnstableApi::class)
internal fun CloudVideoViewerContent(
    uid: String,
    original: CloudOriginal,
    backup: CloudBackup,
    modifier: Modifier = Modifier,
    offline: Boolean = false,
    inPager: Boolean = false,
    active: Boolean = true,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refresh by remember(uid, original.uploadId) { mutableIntStateOf(0) }
    var capability by remember(uid, original.uploadId) { mutableStateOf<CloudVideoStreamCapability?>(null) }
    var loading by remember(uid, original.uploadId) { mutableStateOf(true) }
    var message by remember(uid, original.uploadId) { mutableStateOf<String?>(null) }
    var player by remember(uid, original.uploadId) { mutableStateOf<ExoPlayer?>(null) }
    var ready by remember(uid, original.uploadId) { mutableStateOf(false) }
    var firstFrameRendered by remember(uid, original.uploadId) { mutableStateOf(false) }
    var playing by remember(uid, original.uploadId) { mutableStateOf(false) }
    var buffering by remember(uid, original.uploadId) { mutableStateOf(false) }
    var durationMs by remember(uid, original.uploadId) { mutableIntStateOf(0) }
    var positionMs by remember(uid, original.uploadId) { mutableIntStateOf(0) }
    var scrubbing by remember(uid, original.uploadId) { mutableStateOf(false) }
    var scrubPosition by remember(uid, original.uploadId) { mutableFloatStateOf(0f) }
    var pausedByLifecycle by remember(uid, original.uploadId) { mutableStateOf(false) }
    var resumeAfterRenewal by remember(uid, original.uploadId) { mutableStateOf(false) }

    fun disconnect() {
        player?.let { active ->
            if (active.playWhenReady) {
                positionMs = active.currentPosition.videoMillis()
            }
            active.pause()
        }
        ready = false
        firstFrameRendered = false
        playing = false
        buffering = false
        capability = null
        player = null
    }

    DisposableEffect(lifecycle, uid, original.uploadId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    resumeAfterRenewal = false
                    player?.pause()
                    playing = false
                }
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    disconnect()
                    pausedByLifecycle = true
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            disconnect()
        }
    }

    LaunchedEffect(offline) {
        if (offline) {
            resumeAfterRenewal = false
            disconnect()
            loading = false
            message = "인터넷 연결이 필요합니다."
        }
    }

    LaunchedEffect(uid, original.uploadId, refresh, pausedByLifecycle, offline) {
        if (offline) {
            loading = false
            message = "인터넷 연결이 필요합니다."
            return@LaunchedEffect
        }
        if (pausedByLifecycle) return@LaunchedEffect
        if (!backup.canStreamVideo(original, uid)) {
            loading = false
            message = "지원하지 않는 동영상 원본입니다."
            return@LaunchedEffect
        }
        loading = true
        message = null
        ready = false
        firstFrameRendered = false
        buffering = false
        capability = null
        try {
            val next = backup.openVideoStream(original, uid)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                capability = next
            } else {
                pausedByLifecycle = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CloudBackupException) {
            message = when (error.result) {
                CloudBackupResult.ACCOUNT_CHANGED -> "계정 변경으로 영상 재생이 중단됐습니다."
                CloudBackupResult.NETWORK_ERROR -> "인터넷 연결을 확인한 뒤 다시 시도해 주세요."
                CloudBackupResult.INTEGRITY_ERROR -> "클라우드 원본 정보가 일치하지 않습니다."
                CloudBackupResult.TEST_ACCESS_REQUIRED -> "해당 클라우드 계정의 이용 권한을 확인해 주세요."
                else -> "클라우드 영상을 불러오지 못했습니다."
            }
        } catch (_: Exception) {
            message = "클라우드 영상을 불러오지 못했습니다."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(active, player) {
        if (!active) {
            resumeAfterRenewal = false
            player?.pause()
            playing = false
            scrubbing = false
        }
    }

    LaunchedEffect(capability, player, active) {
        val stream = capability ?: return@LaunchedEffect
        val media = player ?: return@LaunchedEffect
        while (true) {
            if (!stream.mayRead()) {
                resumeAfterRenewal = false
                disconnect()
                message = "해당 클라우드 계정의 이용 권한을 확인해 주세요."
                break
            }
            val wantsPlayback = active && media.playWhenReady && media.playbackState != Player.STATE_ENDED
            if (active && ready && !scrubbing) positionMs = media.currentPosition.videoMillis()
            playing = wantsPlayback
            if (wantsPlayback && stream.shouldRenew(SystemClock.elapsedRealtime() + 2_000L)) {
                // Renew before the old reader refuses another range, then resume at the same position.
                resumeAfterRenewal = true
                disconnect()
                refresh++
                break
            }
            delay(250)
        }
    }

    fun reconnect() {
        resumeAfterRenewal = false
        disconnect()
        pausedByLifecycle = false
        refresh++
    }

    fun updatePosition(next: Int) {
        positionMs = safeCloudVideoPosition(next, durationMs)
        val active = player ?: return
        val stream = capability ?: return
        active.pause()
        playing = false
        if (stream.shouldRenew(SystemClock.elapsedRealtime())) reconnect()
        else active.seekTo(positionMs.toLong())
    }

    Column(modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black),
            contentAlignment = Alignment.Center) {
            val activeCapability = capability
            if (activeCapability != null && !pausedByLifecycle) {
                key(uid, original.uploadId, refresh) {
                    CloudVideoSurface(
                        stream = activeCapability,
                        sizeBytes = original.sizeBytes,
                        mimeType = original.mimeType,
                        initialPositionMs = if (durationMs > 0) safeCloudVideoPosition(positionMs, durationMs) else positionMs,
                        playWhenReady = active && resumeAfterRenewal,
                        inPager = inPager,
                        onView = { view -> player = view },
                        onReady = { length ->
                            durationMs = length
                            ready = true
                            buffering = false
                        },
                        onFirstFrame = { firstFrameRendered = true },
                        onBuffering = { buffering = it },
                        onCompleted = {
                            playing = false
                            buffering = false
                            positionMs = durationMs
                        },
                        onFailed = {
                            resumeAfterRenewal = false
                            disconnect()
                            message = "재생 연결이 중단됐습니다. 다시 시도하면 새 인증으로 연결합니다."
                        },
                    )
                }
            }
            val preparingVideo = activeCapability != null && !pausedByLifecycle &&
                (!ready || buffering || (inPager && !firstFrameRendered))
            if (loading || preparingVideo) {
                CircularProgressIndicator(
                    Modifier.semantics { contentDescription = "클라우드 동영상 버퍼링 또는 연결 중" })
            }
            if (capability == null || pausedByLifecycle) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!loading) {
                        Text(if (pausedByLifecycle) "앱 복귀 후 다시 연결해 주세요."
                            else message ?: "스트리밍 연결을 확인 중입니다.",
                            color = Color.White)
                        TextButton(onClick = ::reconnect, enabled = !offline) {
                            Text("다시 연결", color = Color.White)
                        }
                    }
                }
            }
        }
        if (ready) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextAction(if (playing) "일시정지" else "재생", {
                    val media = player
                    val stream = capability
                    if (active && media != null && stream != null) {
                        if (media.playWhenReady && media.playbackState != Player.STATE_ENDED) {
                            media.pause()
                            playing = false
                        } else if (stream.shouldRenew(SystemClock.elapsedRealtime())) {
                            reconnect()
                        } else {
                            if (positionMs >= durationMs && durationMs > 0) {
                                media.seekTo(0L)
                                positionMs = 0
                            }
                            media.play()
                            playing = true
                        }
                    }
                })
                Slider(
                    value = if (scrubbing) scrubPosition else positionMs.toFloat()
                        .coerceIn(0f, max(1, durationMs).toFloat()),
                    onValueChange = {
                        if (!scrubbing) {
                            player?.pause()
                            playing = false
                        }
                        scrubbing = true
                        scrubPosition = it
                    },
                    onValueChangeFinished = {
                        updatePosition(scrubPosition.roundToInt())
                        scrubbing = false
                    },
                    valueRange = 0f..max(1, durationMs).toFloat(),
                    enabled = active && durationMs > 0,
                    modifier = Modifier.weight(1f)
                        .semantics { contentDescription = "클라우드 동영상 재생 위치" },
                )
            }
            Text("${durationLabel(positionMs.toLong())} / ${durationLabel(durationMs.toLong())}",
                Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = Muted)
        } else {
            Text("영상 재생은 사용자가 재생 버튼을 누르면 시작됩니다.",
                Modifier.align(Alignment.CenterHorizontally).padding(10.dp),
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

/** The streaming view owns exactly one private playback session. */
@Composable
@OptIn(UnstableApi::class)
private fun CloudVideoSurface(
    stream: CloudVideoStreamCapability,
    sizeBytes: Long,
    mimeType: String,
    initialPositionMs: Int,
    playWhenReady: Boolean,
    inPager: Boolean,
    onView: (ExoPlayer?) -> Unit,
    onReady: (Int) -> Unit,
    onFirstFrame: () -> Unit,
    onBuffering: (Boolean) -> Unit,
    onCompleted: () -> Unit,
    onFailed: () -> Unit,
) {
    var surface by remember { mutableStateOf<View?>(null) }
    var ratio by remember { mutableStateOf<Float?>(null) }
    val reportView by rememberUpdatedState(onView)
    val reportReady by rememberUpdatedState(onReady)
    val reportFirstFrame by rememberUpdatedState(onFirstFrame)
    val reportBuffering by rememberUpdatedState(onBuffering)
    val reportCompleted by rememberUpdatedState(onCompleted)
    val reportFailure by rememberUpdatedState(onFailed)
    DisposableEffect(surface, stream) {
        val display = surface ?: return@DisposableEffect onDispose {}
        val dataSource = CloudVideoDataSourceFactory(stream, sizeBytes)
        val media = try {
            ExoPlayer.Builder(display.context).build()
        } catch (_: Exception) {
            dataSource.close()
            reportFailure()
            return@DisposableEffect onDispose {}
        }
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    ratio = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                        .takeIf { it.isFinite() && it > 0f }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> reportBuffering(true)
                    Player.STATE_READY -> reportReady(media.duration.videoMillis())
                    Player.STATE_ENDED -> reportCompleted()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) { display.keepScreenOn = isPlaying }

            override fun onRenderedFirstFrame() { reportFirstFrame() }

            override fun onPlayerError(error: PlaybackException) { reportFailure() }
        }
        try {
            val item = MediaItem.Builder().setUri(dataSource.playbackUri).setMimeType(mimeType).build()
            media.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            media.addListener(listener)
            when (display) {
                is TextureView -> media.setVideoTextureView(display)
                is SurfaceView -> media.setVideoSurfaceView(display)
            }
            media.setMediaSource(ProgressiveMediaSource.Factory(dataSource).createMediaSource(item), initialPositionMs.toLong())
            media.playWhenReady = playWhenReady
            reportView(media)
            media.prepare()
        } catch (_: Exception) {
            reportFailure()
        }
        onDispose {
            // Disconnect first so releasing the player cannot wait on a signed network read.
            dataSource.close()
            reportView(null)
            display.keepScreenOn = false
            media.removeListener(listener)
            when (display) {
                is TextureView -> media.clearVideoTextureView(display)
                is SurfaceView -> media.clearVideoSurfaceView(display)
            }
            media.release()
        }
    }
    AndroidView(factory = { context ->
        val display = if (inPager) createPagerVideoView(context) else SurfaceView(context)
        display.also { surface = it }
    }, modifier = (ratio?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize())
        .semantics { contentDescription = "클라우드 동영상 재생 화면" })
}

private fun Long.videoMillis(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
