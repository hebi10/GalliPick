package com.hebi.gallipick.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PerceptualHash
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val FRAME_COUNT = 5
private const val SIDE = 32
private const val MAX_PAIRS = 150

/** Visual suggestions only. These pairs provide no evidence of byte identity or permission to remove a copy. */
internal suspend fun similarVideos(
    context: Context, files: List<MediaItem>, progress: suspend (Int) -> Unit,
): List<Pair<MediaItem, MediaItem>> {
    val app = context.applicationContext
    val reader = MediaStoreReader(app)
    return matchSampledVideos(files, progress) { item ->
        withContext(Dispatchers.IO) {
            suspend fun unchanged() = reader.current(item.uri)?.let { current ->
                !current.isTrashed && !current.isFavorite && MediaCachePolicy.sameVersion(item, current)
            } == true
            try {
                if (!unchanged()) return@withContext null
                val hashes = sampleFrames(app, item) ?: return@withContext null
                if (unchanged()) hashes else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Lost access, unsupported codecs and corrupt files are not matches.
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }
}

private fun comparable(first: MediaItem, second: MediaItem): Boolean {
    val shorter = minOf(first.durationMs, second.durationMs)
    if (abs(first.durationMs - second.durationMs) > (shorter / 50).coerceIn(120L, 2_000L)) return false
    val left = first.width.toDouble() * second.height
    val right = second.width.toDouble() * first.height
    return abs(left - right) <= maxOf(left, right) * 0.03
}

internal suspend fun matchSampledVideos(
    files: List<MediaItem>, progress: suspend (Int) -> Unit,
    sample: suspend (MediaItem) -> List<String>?,
): List<Pair<MediaItem, MediaItem>> {
    val candidates = files.filter {
        it.kind == MediaKind.VIDEO && !it.isTrashed && !it.isFavorite && !it.isProtected &&
            it.width > 0 && it.height > 0 && it.durationMs in 1..Long.MAX_VALUE / 1_000L
    }.distinctBy { it.uri }
    val pending = candidates.filter { first ->
        candidates.any { second -> first.uri != second.uri && comparable(first, second) }
    }.toMutableSet()
    val sampled = linkedMapOf<MediaItem, List<String>>()
    files.forEachIndexed { index, file ->
        currentCoroutineContext().ensureActive()
        if (pending.remove(file)) {
            val frames = sample(file)
            if (frames != null && frames.size == FRAME_COUNT) sampled[file] = frames
        }
        progress(index + 1)
    }
    return withContext(Dispatchers.Default) {
        val entries = sampled.entries.toList()
        val matches = mutableListOf<Pair<Int, Pair<MediaItem, MediaItem>>>()
        for ((i, first) in entries.withIndex()) {
            ensureActive()
            pair@ for (j in i + 1 until entries.size) {
                val second = entries[j]
                if (!comparable(first.key, second.key)) continue
                var score = 0
                for (frame in 0 until FRAME_COUNT) {
                    val distance = PerceptualHash.distance(first.value[frame], second.value[frame])
                    if (distance > 10) continue@pair
                    score += distance
                }
                if (score <= FRAME_COUNT * 6) matches += score to (first.key to second.key)
            }
        }
        matches.sortedBy { it.first }.take(MAX_PAIRS).map { it.second }
    }
}

private suspend fun sampleFrames(context: Context, item: MediaItem): List<String>? {
    return context.contentResolver.openFileDescriptor(Uri.parse(item.uri), "r")?.use { input ->
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(input.fileDescriptor)
            // Use the closest frame, not the nearest key frame which may repeat in long GOPs.
            List(FRAME_COUNT) { index ->
                currentCoroutineContext().ensureActive()
                val positionUs = (item.durationMs * 1_000L / (2 * FRAME_COUNT)) * (2 * index + 1)
                val frame = reader.getScaledFrameAtTime(
                    positionUs, MediaMetadataRetriever.OPTION_CLOSEST, 128, 128,
                ) ?: return null
                try {
                    val small = Bitmap.createScaledBitmap(frame, SIDE, SIDE, true)
                    try {
                        val pixels = IntArray(SIDE * SIDE)
                        small.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
                        for (i in pixels.indices) {
                            val rgb = pixels[i]
                            pixels[i] = (299 * (rgb ushr 16 and 255) + 587 * (rgb ushr 8 and 255) +
                                114 * (rgb and 255)) / 1000
                        }
                        videoFrameHash(pixels) ?: return null
                    } finally {
                        if (small !== frame) small.recycle()
                    }
                } finally {
                    frame.recycle()
                }
            }
        }
    }
}

internal fun videoFrameHash(luminance: IntArray): String? {
    require(luminance.size == SIDE * SIDE)
    val mean = luminance.average()
    val variance = luminance.sumOf { (it - mean) * (it - mean) } / luminance.size
    if (variance < 36.0) return null
    return PerceptualHash.fromLuminance(luminance)
}
