package com.hebi.gallipick.data.cloud

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.Closeable
import java.io.IOException
import javax.net.ssl.HttpsURLConnection

/** One viewer session. Only the guarded range reader sees the signed Storage URL. */
@OptIn(UnstableApi::class)
internal class CloudVideoDataSourceFactory(
    private val capability: CloudVideoStreamCapability,
    private val sizeBytes: Long,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val openConnection: () -> HttpsURLConnection = {
        openCloudBackupConnection(capability.signedUrl.toURL(), null)
    },
) : DataSource.Factory, Closeable {
    val playbackUri: Uri = Uri.parse("gallipick-cloud-video://verified/original")
    private val lock = Any()
    private val activeReaders = mutableSetOf<CloudVideoRangeSource>()
    @Volatile private var closed = false

    override fun createDataSource(): DataSource = GuardedDataSource()

    private fun requireReadable() {
        if (closed || !capability.mayRead() || capability.shouldRenew(elapsedRealtime())) throw unreadable()
    }

    private fun openReader(): CloudVideoRangeSource = synchronized(lock) {
        requireReadable()
        CloudVideoRangeSource(capability, sizeBytes, MAX_HTTP_RANGE_BYTES, openConnection).also(activeReaders::add)
    }

    private fun closeReader(reader: CloudVideoRangeSource) {
        synchronized(lock) { activeReaders.remove(reader) }
        reader.close()
    }

    override fun close() {
        val readers = synchronized(lock) {
            closed = true
            activeReaders.toList().also { activeReaders.clear() }
        }
        readers.forEach(CloudVideoRangeSource::close)
    }

    private inner class GuardedDataSource : BaseDataSource(true) {
        private var reader: CloudVideoRangeSource? = null
        private var position = 0L
        private var remaining = 0L
        private var through = 0L

        override fun open(dataSpec: DataSpec): Long {
            if (reader != null || dataSpec.uri != playbackUri || dataSpec.uriPositionOffset != 0L ||
                dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.httpBody != null
            ) throw unreadable()
            if (dataSpec.position !in 0..sizeBytes) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            transferInitializing(dataSpec)
            reader = openReader()
            position = dataSpec.position
            val available = sizeBytes - position
            val requested = dataSpec.length
            remaining = if (requested == C.LENGTH_UNSET.toLong()) available else minOf(requested, available)
            through = position + remaining - 1L
            transferStarted(dataSpec)
            return if (requested == C.LENGTH_UNSET.toLong()) available else requested
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val active = reader ?: throw unreadable()
            val count = try {
                requireReadable()
                if (remaining == 0L) return C.RESULT_END_OF_INPUT
                active.readAt(position, buffer, offset, minOf(length.toLong(), remaining).toInt(), through)
                    .also { requireReadable() }
            } catch (failure: IOException) {
                active.close()
                throw failure
            }
            if (count <= 0) throw unreadable()
            position += count
            remaining -= count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = playbackUri.takeIf { reader != null }

        override fun close() {
            val active = reader ?: return
            reader = null
            closeReader(active)
            transferEnded()
        }
    }

    private companion object {
        const val MAX_HTTP_RANGE_BYTES = 8 * 1024 * 1024

        fun unreadable() = IOException("Could not read the cloud video.")
    }
}
