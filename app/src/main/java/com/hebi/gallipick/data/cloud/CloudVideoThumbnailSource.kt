package com.hebi.gallipick.data.cloud

import java.io.Closeable
import java.io.IOException
import javax.net.ssl.HttpsURLConnection

/** Supplies only small verified byte ranges to a thumbnail decoder, even for multi-gigabyte videos. */
internal class CloudVideoThumbnailSource(
    private val stream: CloudVideoStreamCapability,
    val sizeBytes: Long,
    private val mayRead: () -> Boolean = { true },
    openConnection: () -> HttpsURLConnection = { openCloudBackupConnection(stream.signedUrl.toURL(), null) },
) : Closeable {
    private val range = CloudVideoRangeSource(stream, sizeBytes, WINDOW_BYTES, openConnection)
    private val windows = LinkedHashMap<Long, ByteArray>(CACHED_WINDOWS, 0.75f, true)
    private var requests = 0
    @Volatile private var closed = false

    @Synchronized fun readAt(position: Long, bytes: ByteArray, offset: Int, size: Int): Int {
        checkReadable()
        if (position < 0 || offset !in 0..bytes.size || size !in 0..(bytes.size - offset)) throw readFailure()
        if (size == 0) return 0
        if (position >= sizeBytes) return -1

        val length = minOf(size.toLong(), sizeBytes - position).toInt()
        var copied = 0
        while (copied < length) {
            checkReadable()
            val cursor = position + copied
            val start = cursor / WINDOW_BYTES * WINDOW_BYTES
            val window = windows[start] ?: fetchWindow(start)
            val windowOffset = (cursor - start).toInt()
            val count = minOf(length - copied, window.size - windowOffset)
            window.copyInto(bytes, offset + copied, windowOffset, windowOffset + count)
            copied += count
        }
        checkReadable()
        return copied
    }

    private fun fetchWindow(start: Long): ByteArray {
        if (requests >= MAX_REQUESTS) throw readFailure()
        requests++
        val bytes = ByteArray(minOf(sizeBytes - start, WINDOW_BYTES.toLong()).toInt())
        var copied = 0
        while (copied < bytes.size) {
            checkReadable()
            val count = range.readAt(start + copied, bytes, copied, bytes.size - copied)
            if (count <= 0) throw readFailure()
            copied += count
        }
        checkReadable()
        if (windows.size >= CACHED_WINDOWS) windows.remove(windows.keys.first())
        windows[start] = bytes
        return bytes
    }

    private fun checkReadable() {
        if (closed || !mayRead() || !stream.mayRead()) throw readFailure()
    }

    override fun close() {
        closed = true
        range.close()
    }

    private fun readFailure() = IOException("Could not read the cloud video thumbnail.")

    private companion object {
        const val WINDOW_BYTES = 512 * 1024
        const val MAX_REQUESTS = 16
        const val CACHED_WINDOWS = 3
    }
}
