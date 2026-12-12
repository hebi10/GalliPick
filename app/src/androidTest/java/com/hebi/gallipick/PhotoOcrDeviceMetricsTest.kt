package com.hebi.gallipick

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.domain.*
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoOcrDeviceMetricsTest {
    @Test fun measureTenThousandPhotosAndCancelSupersededInput() = runBlocking(Dispatchers.Default) {
        val photos = List(10_000) { id ->
            MediaItem("content://example.test/photo/$id", id.toLong(), "primary", "$id.jpg",
                MediaKind.PHOTO, "image/jpeg", "Pictures/", id + 1L, 1200, 800, 0, 1, 1, 1,
                volumeVersion = "fixture")
        }
        val rows = photos.associate { item ->
            item.uri to PhotoOcrEntry(item.uri, item.fingerprint, item.volumeVersion,
                if (item.id % 100L == 0L) "서울 Ｔｒｉｐ" else "결제 영수증", OcrResultStatus.SUCCESS)
        }
        val metadata = rows.values.map { it.metadata() }
        val expected = photos.filter { it.id % 100L == 0L }
        val filter = MediaFilter(sortField = SortField.SIZE, sortDirection = SortDirection.ASCENDING)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var reads = 0
        val heapBefore = usedHeap()
        val prepareStart = now()
        val index = PhotoOcrSearchIndex.prepare(photos, metadata, filter) { uris ->
            // Hold the first batch until a replacement query cancels the suspended search.
            if (started.complete(Unit)) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            reads += uris.size
            uris.map(rows::getValue)
        }
        val prepareNs = now() - prepareStart
        val heapPrepared = usedHeap()
        assertEquals(PhotoOcrSummary(10_000, 10_000, 0), index.summary)

        val published = mutableListOf<String>()
        val finalQuery = "서울 trip"
        var finalInput = 0L
        var coldNs = 0L
        var inputToResultNs = 0L
        flow {
            emit("결제")
            started.await()
            emit("서")
            emit("서울")
            finalInput = now()
            emit(finalQuery)
        }.collectLatest { query ->
            delay(150) // Match the search screen's input delay without rendering UI.
            val start = now()
            val result = index.search(query)
            val end = now()
            coldNs = end - start
            inputToResultNs = end - finalInput
            published += query
            assertEquals(expected, result.items)
            assertEquals(expected.map { it.uri }.toSet(), result.entries.keys)
        }
        val heapSearched = usedHeap()
        assertTrue(cancelled.isCompleted)
        assertEquals(listOf(finalQuery), published)
        assertEquals(10_000, reads)

        val warmSamples = List(9) {
            val start = now()
            val result = index.search("TRIP 서울")
            val duration = now() - start
            assertEquals(expected, result.items)
            duration
        }
        val heapFinal = usedHeap()
        assertEquals(10_000, reads)
        val report = """
            android_api=${Build.VERSION.SDK_INT}
            scope=synthetic in-memory OCR, Dispatchers.Default, no Room, photo IO, OCR engine or UI rendering
            workload=10000 photos, 100 matches, 4 inputs, 1 cancelled active search, 1 published result
            comparison=JVM fixture equivalent. Single cold sample, warm median of 7 after 2 warmups. Compare on like devices.
            prepare_ms=${ms(prepareNs)}
            cold_search_ms=${ms(coldNs)}
            prepare_plus_cold_search_ms=${ms(prepareNs + coldNs)}
            last_input_to_result_including_150ms_delay_ms=${ms(inputToResultNs)}
            cached_search_median_ms=${ms(warmSamples.drop(2).sorted()[3])}
            loaded_rows=$reads
            heap_scope=process managed heap snapshots after fixture creation, subject to GC, no peak or RSS estimate
            heap_before_bytes=$heapBefore
            heap_prepared_bytes=$heapPrepared
            heap_after_search_bytes=$heapSearched
            heap_final_bytes=$heapFinal
            heap_delta_bytes=${heapFinal - heapBefore}
        """.trimIndent()
        Log.i("OcrDeviceMetrics", report)
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.takeIf { it.isNotBlank() }?.let(::File)
            ?: InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        directory.mkdirs()
        File(directory, "ocr-device-metrics.txt").writeText(report + "\n")
    }

    private fun now() = SystemClock.elapsedRealtimeNanos()
    private fun usedHeap() = Runtime.getRuntime().run { totalMemory() - freeMemory() }
    private fun ms(nanos: Long) = String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0)
}
