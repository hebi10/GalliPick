package com.hebi.gallipick.data

import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.Stage7aFixtureMedia
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoCompressionDeviceTest {
    @Test fun exportsPlayableCopyWithoutChangingSourceOrOverwritingExistingOutput() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open("preview-baseline.mp4").use { it.readBytes() }
        val sample = Stage7aFixtureMedia.insert(
            context, "gp-compression-${System.nanoTime()}.mp4", "video/mp4", bytes,
            System.currentTimeMillis(), "Movies/GalliPickTests/",
        )
        try {
            val input = checkNotNull(MediaStoreReader(context).current(sample.uri.toString()))
            val output = File.createTempFile("gp-video-test-", ".mp4", context.cacheDir)
            try {
                withTimeout(90_000L) { compressVideo(context, input, output, compact = true) }
                assertTrue(output.length() > 0L)
                MediaMetadataRetriever().use { reader ->
                    reader.setDataSource(output.absolutePath)
                    assertEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                    assertTrue(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() > 0)
                }
                val copy = output.readBytes()
                assertTrue(runCatching { compressVideo(context, input, output, compact = false) }.isFailure)
                assertArrayEquals(copy, output.readBytes())
                assertArrayEquals(bytes, checkNotNull(context.contentResolver.openInputStream(sample.uri)).use { it.readBytes() })
            } finally {
                output.delete()
            }
        } finally {
            context.contentResolver.delete(sample.uri, null, null)
        }
    }
}
