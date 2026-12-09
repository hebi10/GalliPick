package com.hebi.gallipick.data

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.ContentMetadata
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Dimension
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal const val PHOTO_PREVIEW_MAX_EDGE = 2048

/** Coil receives a readable device URI or an app-private file whose cloud bytes were already verified. */
internal suspend fun decodePhotoBitmap(
    context: Context,
    uri: Uri,
    maxEdgePx: Int = PHOTO_PREVIEW_MAX_EDGE,
): Bitmap {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE)
    require(maxEdgePx in 1..PHOTO_PREVIEW_MAX_EDGE)
    val request = ImageRequest.Builder(context)
        .data(uri)
        .size(maxEdgePx, maxEdgePx)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .build()
    return when (val result = PhotoLoader.get(context).execute(request)) {
        is SuccessResult -> (result.image as BitmapImage).bitmap
        is ErrorResult -> throw result.throwable
    }
}

private object PhotoLoader {
    private var loader: ImageLoader? = null

    @Synchronized fun get(context: Context): ImageLoader =
        loader ?: ImageLoader.Builder(context.applicationContext)
            .memoryCache(null)
            .diskCache(null)
            .components { add(CompletePhotoDecoder) }
            .build()
            .also { loader = it }
}

/** Use Coil's URI fetchers and retain the viewer's complete-image and EXIF policy. */
private object CompletePhotoDecoder : Decoder.Factory {
    private val permits = Semaphore(1)

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder {
        val source = result.source
        val file = source.fileOrNull()?.toFile()
        val content = source.metadata as? ContentMetadata
        val imageSource = when {
            file != null -> ImageDecoder.createSource(file)
            content != null -> ImageDecoder.createSource {
                val asset = content.assetFileDescriptor
                AssetFileDescriptor(asset.parcelFileDescriptor.dup(), asset.startOffset, asset.declaredLength)
            }
            else -> throw IOException("The photo source is unavailable.")
        }
        val maxEdgePx = (options.size.width as Dimension.Pixels).px

        return Decoder {
            permits.withPermit {
                val decodingContext = currentCoroutineContext()
                decodingContext.ensureActive()
                var sampled = false
                val bitmap = ImageDecoder.decodeBitmap(imageSource) { decoder, info, _ ->
                    decodingContext.ensureActive()
                    val largest = maxOf(info.size.width, info.size.height)
                    if (largest > maxEdgePx) {
                        val ratio = maxEdgePx.toDouble() / largest
                        decoder.setTargetSize(
                            (info.size.width * ratio).roundToInt().coerceAtLeast(1),
                            (info.size.height * ratio).roundToInt().coerceAtLeast(1),
                        )
                        sampled = true
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setOnPartialImageListener { false }
                }
                try {
                    decodingContext.ensureActive()
                    DecodeResult(bitmap.asImage(), isSampled = sampled)
                } catch (failure: Throwable) {
                    bitmap.recycle()
                    throw failure
                }
            }
        }
    }
}
