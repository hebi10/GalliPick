package com.hebi.gallipick.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem as InputMedia
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Dimensions are expressed in display orientation, including the track's rotation. */
internal data class VideoDetails(val width: Int, val height: Int, val durationMs: Long, val audio: Boolean)
internal data class VideoTarget(val width: Int, val height: Int, val bitrate: Int)

internal fun compressionTarget(video: VideoDetails, compact: Boolean): VideoTarget {
    require(video.width >= 2 && video.height >= 2)
    val longEdge = if (compact) 1280 else 1920
    val shortEdge = if (compact) 720 else 1080
    val scale = minOf(1.0, longEdge.toDouble() / maxOf(video.width, video.height),
        shortEdge.toDouble() / minOf(video.width, video.height))
    fun even(edge: Int) = ((edge * scale).toInt() / 2 * 2).coerceAtLeast(2)
    return VideoTarget(even(video.width), even(video.height), if (compact) 2_500_000 else 5_000_000)
}

internal fun videoCopyMatches(original: VideoDetails, copy: VideoDetails): Boolean {
    if (original.durationMs <= 0 || copy.durationMs <= 0 || original.audio != copy.audio ||
        copy.width !in 2..original.width || copy.height !in 2..original.height) return false
    val toleranceMs = (original.durationMs / 50).coerceIn(100L, 800L)
    val ratio = (copy.width.toDouble() * original.height) / (copy.height.toDouble() * original.width)
    return abs(original.durationMs - copy.durationMs) <= toleranceMs && abs(ratio - 1.0) <= 0.02
}

private fun inspectVideo(fd: FileDescriptor, decode: Boolean): VideoDetails =
    MediaMetadataRetriever().use { reader ->
        reader.setDataSource(fd)
        val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val audio = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        check(width > 0 && height > 0 && duration > 0L) { "동영상 정보를 읽을 수 없습니다." }
        if (decode) {
            val frame = reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
            checkNotNull(frame) { "압축 사본을 다시 열 수 없습니다." }.recycle()
        }
        if (rotation == 90 || rotation == 270) VideoDetails(height, width, duration, audio)
        else VideoDetails(width, height, duration, audio)
    }

private fun checkAudioSamples(file: File) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(checkNotNull(track) { "압축 사본에 소리 트랙이 없습니다." })
        check(extractor.sampleSize > 0) { "압축 사본에서 소리 데이터를 읽을 수 없습니다." }
    } finally {
        extractor.release()
    }
}

/** The caller owns the temporary output and publishes it only after validation and a size comparison. */
internal suspend fun compressVideo(context: Context, item: MediaItem, output: File, compact: Boolean) =
    withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.uri)
        require(item.kind == MediaKind.VIDEO && !item.isTrashed && uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY)
        require(output.canonicalFile.toPath().startsWith(context.cacheDir.canonicalFile.toPath()) &&
            output.isFile && output.length() == 0L)
        val original = checkNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use {
            inspectVideo(it.fileDescriptor, decode = false)
        }
        val target = compressionTarget(original, compact)
        exportVideo(context.applicationContext, uri, output, target)
        ensureActive()
        check(output.length() > 0L) { "압축 사본을 만들지 못했습니다." }
        val copy = FileInputStream(output).use { inspectVideo(it.fd, decode = true) }
        check(videoCopyMatches(original, copy)) { "압축 사본의 화면, 소리 또는 길이를 확인하지 못했습니다." }
        if (original.audio) checkAudioSamples(output)
    }

@OptIn(UnstableApi::class)
private suspend fun exportVideo(context: Context, source: Uri, output: File, target: VideoTarget) =
    withContext(Dispatchers.Main.immediate) {
        // Transformer requires start, callbacks and cancel on the same application looper.
        val finished = CompletableDeferred<Unit>()
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(target.bitrate).build())
            .build()
        val presentation = Presentation.createForWidthAndHeight(target.width, target.height, Presentation.LAYOUT_SCALE_TO_FIT)
        val media = EditedMediaItem.Builder(InputMedia.fromUri(source))
            .setEffects(Effects(emptyList(), listOf(presentation)))
            .build()
        val transformer = Transformer.Builder(context)
            .setEncoderFactory(encoder)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                    finished.completeExceptionally(exception)
                }
            })
            .build()
        try {
            ensureActive()
            transformer.start(media, output.absolutePath)
            finished.await()
        } finally {
            if (!finished.isCompleted) transformer.cancel()
        }
    }
