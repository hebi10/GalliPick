package com.hebi.gallipick.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoCompressionDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun onlyTheNewJpegIsResizedAndRotated() = runBlocking<Unit> {
        val source = fixture(false)
        val output = File.createTempFile("small-copy-", ".jpg", context.cacheDir)
        try {
            ExifInterface(source.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val original = source.readBytes()
            compressPhoto(context, item(source), output, compact = true)
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.absolutePath, info)
            assertEquals("image/jpeg", info.outMimeType)
            assertEquals(800, info.outWidth)
            assertEquals(1600, info.outHeight)
            assertArrayEquals(original, source.readBytes())
            assertTrue(runCatching { compressPhoto(context, item(source), source, false) }.isFailure)
            assertArrayEquals(original, source.readBytes())
        } finally {
            output.delete()
            source.delete()
        }
    }

    @Test fun transparentAndIncompleteImagesDoNotCreateAFlattenedCopy() = runBlocking<Unit> {
        val source = fixture(true)
        val output = File.createTempFile("rejected-copy-", ".jpg", context.cacheDir)
        try {
            assertTrue(runCatching { compressPhoto(context, item(source), output, false) }.isFailure)
            assertEquals(0L, output.length())
            source.writeBytes(source.readBytes().copyOf(20))
            assertTrue(runCatching { compressPhoto(context, item(source), output, false) }.isFailure)
            assertEquals(0L, output.length())
        } finally {
            output.delete()
            source.delete()
        }
    }

    private fun fixture(transparent: Boolean): File {
        val file = File.createTempFile("photo-source-", if (transparent) ".png" else ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(if (transparent) Color.TRANSPARENT else Color.BLUE)
            val type = if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            file.outputStream().use { check(bitmap.compress(type, 95, it)) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun item(file: File) = MediaItem(
        Uri.fromFile(file).toString(), 1, "local", file.name, MediaKind.PHOTO,
        if (file.extension == "png") "image/png" else "image/jpeg", "Pictures/",
        file.length(), 2000, 1000, 0, 1, 1, 1,
    )
}
