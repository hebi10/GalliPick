package com.hebi.gallipick.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoilPhotoDecoderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun localRequestNeverFetchesRemoteUris() {
        val error = runCatching {
            runBlocking { decodePhotoBitmap(context, Uri.parse("https://example.invalid/photo.jpg")) }
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test fun photoRequestDoesNotReuseBitmapAfterSourceChanges() = runBlocking<Unit> {
        val file = File.createTempFile("coil-photo-test-", ".png", context.cacheDir)
        try {
            val uri = Uri.fromFile(file)
            writePng(file, Color.BLUE)

            val first = decodePhotoBitmap(context, uri, maxEdgePx = 384)
            try {
                assertEquals(384, first.width)
                assertEquals(192, first.height)
                assertEquals(Color.BLUE, first.getPixel(0, 0))
            } finally {
                first.recycle()
            }

            file.writeBytes(file.readBytes().copyOf(40))
            val error = runCatching { decodePhotoBitmap(context, uri, maxEdgePx = 384) }.exceptionOrNull()
            assertTrue(error is IOException)

            writePng(file, Color.RED)
            val replaced = decodePhotoBitmap(context, uri, maxEdgePx = 384)
            try {
                assertEquals(Color.RED, replaced.getPixel(0, 0))
            } finally {
                replaced.recycle()
            }
        } finally {
            file.delete()
        }
    }

    private fun writePng(file: File, color: Int) {
        val bitmap = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
