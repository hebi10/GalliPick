package com.hebi.gallipick.data.cloud

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVideoRangeSourceTest {
    @Test
    fun sequentialReadsReuseTheResponseAndSeekingOpensAVerifiedRange() {
        val connections = mutableListOf<RangeConnection>()
        val bytes = ByteArray(3)
        val source = CloudVideoRangeSource(capability(), 8) {
            RangeConnection().also(connections::add)
        }
        source.use {
            assertEquals(3, it.readAt(0, bytes, 0, bytes.size))
            assertEquals("abc", bytes.decodeToString())
            assertEquals(3, it.readAt(3, bytes, 0, bytes.size))
            assertEquals("def", bytes.decodeToString())
            assertEquals(1, connections.size)
            assertEquals(3, it.readAt(2, bytes, 0, bytes.size))
            assertEquals("cde", bytes.decodeToString())
            assertEquals(listOf("bytes=0-7", "bytes=2-7"), connections.map { it.getRequestProperty("Range") })
            assertTrue(connections.first().disconnected)
            assertFalse(connections.last().instanceFollowRedirects)
            assertFalse(connections.last().useCaches)
            assertEquals(-1, it.readAt(8, bytes, 0, bytes.size))
        }
        assertTrue(connections.last().disconnected)
    }

    @Test
    fun aRevokedAccountCannotReadAnotherByteOrOpenAnotherRequest() {
        var allowed = true
        var connections = 0
        val response = RangeConnection()
        CloudVideoRangeSource(capability { allowed }, 8) { connections++; response }.use {
            assertEquals(1, it.readAt(0, ByteArray(1), 0, 1))
            allowed = false
            assertThrows(IOException::class.java) { it.readAt(1, ByteArray(1), 0, 1) }
            assertEquals(1, connections)
            assertTrue(response.disconnected)
        }
    }

    @Test
    fun boundedPlaybackReadsEndAtTheRequestedByteAndSeekDoesNotReuseAWiderRange() {
        val requests = mutableListOf<RangeConnection>()
        CloudVideoRangeSource(capability(), 8) { RangeConnection().also(requests::add) }.use { source ->
            val bytes = ByteArray(4)
            assertEquals(1, source.readAt(0, bytes, 0, 1))
            assertEquals(2, source.readAt(1, bytes, 0, bytes.size, through = 2))
            assertEquals("bc", bytes.decodeToString(0, 2))
            assertEquals(-1, source.readAt(3, bytes, 0, bytes.size, through = 2))
            assertEquals(2, source.readAt(5, bytes, 0, bytes.size, through = 6))
            assertEquals("fg", bytes.decodeToString(0, 2))
            assertEquals(listOf("bytes=0-7", "bytes=1-2", "bytes=5-6"), requests.map { it.getRequestProperty("Range") })
            assertTrue(requests.dropLast(1).all { it.disconnected })
        }
        assertTrue(requests.last().disconnected)
    }

    @Test
    fun rejectedRangesAndNetworkErrorsDoNotExposeTheSignedUrl() {
        val failures = listOf(
            { RangeConnection(generation = "903") },
            { RangeConnection(status = 403) },
            { throw IOException("Could not open $signedUri") },
        )
        failures.forEach { open ->
            CloudVideoRangeSource(capability(), 8, openConnection = open).use {
                val error = assertThrows(IOException::class.java) { it.readAt(0, ByteArray(1), 0, 1) }
                assertEquals("Could not read the cloud video.", error.message)
                assertNull(error.cause)
            }
        }
    }

    @Test
    fun thumbnailReadsCacheBoundedRangesNearBothEndsOfALargeVideo() {
        val size = 1_302_104_875L
        val requests = mutableListOf<ThumbnailRangeConnection>()
        CloudVideoThumbnailSource(capability(), size, openConnection = {
            ThumbnailRangeConnection(size).also(requests::add)
        }).use { source ->
            val bytes = ByteArray(4)
            assertEquals(4, source.readAt(100, bytes, 0, bytes.size))
            assertEquals(4, source.readAt(size - 4, bytes, 0, bytes.size))
            assertEquals(4, source.readAt(104, bytes, 0, bytes.size))
            assertEquals(4, source.readAt(524_286, bytes, 0, bytes.size))
            assertEquals(2, source.readAt(size - 2, bytes, 0, bytes.size))
            assertEquals(-1, source.readAt(size, bytes, 0, bytes.size))
            assertEquals(listOf("bytes=0-524287", "bytes=1301807104-1302104874", "bytes=524288-1048575"),
                requests.map { it.getRequestProperty("Range") })
        }
        assertTrue(requests.all { it.disconnected })
    }

    @Test
    fun thumbnailCapsNetworkWindowsAndRejectsCachedReadsAfterRevocation() {
        val size = 1_302_104_875L
        var allowed = true
        var requests = 0
        CloudVideoThumbnailSource(capability(), size, mayRead = { allowed }, openConnection = {
            requests++
            ThumbnailRangeConnection(size)
        }).use { source ->
            val bytes = ByteArray(1)
            for (index in 0L until 16L) {
                assertEquals(1, source.readAt(index * 524_288L, bytes, 0, 1))
            }
            assertThrows(IOException::class.java) { source.readAt(16L * 524_288L, bytes, 0, 1) }
            assertEquals(16, requests)
            assertEquals(1, source.readAt(15L * 524_288L, bytes, 0, 1))
            allowed = false
            assertThrows(IOException::class.java) { source.readAt(15L * 524_288L, bytes, 0, 1) }
            assertEquals(16, requests)
        }
    }

    private fun capability(mayRead: () -> Boolean = { true }) = CloudVideoStreamCapability(
        signedUri, "902", obtainedAtElapsedMs = 0, mayRead = mayRead,
    )

    private val signedUri = URI("https://storage.googleapis.com/test?X-Goog-Signature=fixture")

    private class ThumbnailRangeConnection(private val sizeBytes: Long) :
        HttpsURLConnection(URI("https://storage.googleapis.com/fixture").toURL()) {
        private val range get() = getRequestProperty("Range").substringAfter("bytes=").split('-')
        private val start get() = range[0].toLong()
        private val end get() = range[1].toLong()
        var disconnected = false

        override fun getResponseCode(): Int = 206
        override fun getHeaderField(name: String): String? = when (name) {
            "Content-Range" -> "bytes $start-$end/$sizeBytes"
            "Content-Length" -> (end - start + 1).toString()
            "x-goog-generation" -> "902"
            else -> null
        }

        override fun getInputStream(): InputStream = object : InputStream() {
            private var remaining = end - start + 1

            override fun read(): Int {
                if (remaining <= 0) return -1
                remaining--
                return 0
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(remaining, length.toLong()).toInt()
                buffer.fill(0, offset, offset + count)
                remaining -= count
                return count
            }
        }

        override fun disconnect() { disconnected = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }

    private class RangeConnection(private val generation: String = "902", private val status: Int = 206) :
        HttpsURLConnection(URI("https://storage.googleapis.com/fixture").toURL()) {
        var disconnected = false
        private val start get() = getRequestProperty("Range").substringAfter("bytes=").substringBefore('-').toInt()
        private val end get() = getRequestProperty("Range").substringAfterLast('-').toInt()
        override fun getResponseCode(): Int = status
        override fun getHeaderField(name: String): String? = when (name) {
            "Content-Range" -> "bytes $start-$end/8"
            "Content-Length" -> (end - start + 1).toString()
            "x-goog-generation" -> generation
            else -> null
        }
        override fun getInputStream() = "abcdefgh".substring(start, end + 1).byteInputStream()
        override fun disconnect() { disconnected = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
