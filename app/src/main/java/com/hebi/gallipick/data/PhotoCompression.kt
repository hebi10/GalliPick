package com.hebi.gallipick.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal data class PhotoJpegPlan(val width: Int, val height: Int, val quality: Int)

internal fun photoJpegPlan(width: Int, height: Int, compact: Boolean): PhotoJpegPlan {
    require(width in 1..32_768 && height in 1..32_768 && width.toLong() * height <= 210_000_000L) {
        "사진 크기를 안전하게 처리할 수 없습니다."
    }
    val limit = if (compact) 1600 else 2560
    val scale = minOf(1.0, limit.toDouble() / maxOf(width, height))
    return PhotoJpegPlan(
        (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1),
        if (compact) 75 else 88,
    )
}

private val photoCompressionPermit = Semaphore(1)
private val stillPhotoTypes = setOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/heic", "image/avif")

internal fun supportsPhotoCopy(mimeType: String, animated: Boolean): Boolean =
    !animated && mimeType in stillPhotoTypes

/** Writes only to a caller-owned empty staging file. The caller publishes or discards it. */
internal suspend fun compressPhoto(context: Context, item: MediaItem, output: File, compact: Boolean) {
    require(item.kind == MediaKind.PHOTO && !item.isTrashed && item.sizeBytes > 0)
    require(output.isFile && output.length() == 0L)
    val uri = Uri.parse(item.uri)
    require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE)
    photoCompressionPermit.withPermit {
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            job.ensureActive()
            try {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                lateinit var plan: PhotoJpegPlan
                // ImageDecoder applies the source orientation before presenting the final pixels.
                val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    job.ensureActive()
                    require(supportsPhotoCopy(info.mimeType, info.isAnimated)) {
                        "움직이는 사진이나 지원하지 않는 형식은 압축할 수 없습니다."
                    }
                    plan = photoJpegPlan(info.size.width, info.size.height, compact)
                    decoder.setTargetSize(plan.width, plan.height)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setOnPartialImageListener { false }
                }
                try {
                    job.ensureActive()
                    require(!bitmap.hasAlpha()) { "투명도 정보가 있는 사진은 JPEG 압축에서 제외합니다." }
                    check(bitmap.width == plan.width && bitmap.height == plan.height)
                    check(output.isFile && output.length() == 0L)
                    output.outputStream().use { stream ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, plan.quality, stream)) {
                            throw IOException("사진 사본을 저장할 수 없습니다.")
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
                job.ensureActive()
                // Fully decode after closing the encoder. Header checks alone miss truncated JPEGs.
                val verified = ImageDecoder.decodeBitmap(ImageDecoder.createSource(output)) { decoder, info, _ ->
                    check(info.mimeType == "image/jpeg" && !info.isAnimated &&
                        info.size.width == plan.width && info.size.height == plan.height)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setOnPartialImageListener { false }
                }
                try {
                    job.ensureActive()
                    check(verified.width == plan.width && verified.height == plan.height)
                } finally {
                    verified.recycle()
                }
            } catch (error: OutOfMemoryError) {
                throw IOException("사진을 처리할 메모리가 부족합니다.", error)
            }
        }
    }
}
