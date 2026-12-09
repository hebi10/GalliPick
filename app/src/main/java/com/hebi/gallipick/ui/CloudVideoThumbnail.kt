package com.hebi.gallipick.ui

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudVideoThumbnailSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object CloudVideoThumbnailStore {
    internal class Session(val uid: String, val namespace: CloudBackupNamespace)

    private val activeSession = MutableStateFlow<Session?>(null)
    val session = activeSession.asStateFlow()
    private val requests = Semaphore(1)
    private val images = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.allocationByteCount
    }

    @Synchronized fun activate(uid: String?, namespace: CloudBackupNamespace? = null) {
        val current = activeSession.value
        if (current?.uid == uid && current?.namespace == namespace) return
        images.evictAll()
        activeSession.value = if (uid != null && namespace != null) Session(uid, namespace) else null
    }

    @Synchronized fun peek(session: Session, original: CloudOriginal): Bitmap? =
        if (activeSession.value === session) images.get(original.uploadId) else null

    suspend fun load(session: Session, original: CloudOriginal, backup: CloudBackup): Bitmap? {
        fun isCurrent(): Boolean = activeSession.value === session &&
            backup.accessFor(session.uid)?.namespace == session.namespace

        return requests.withPermit {
            if (!isCurrent() || !backup.canStreamVideo(original, session.uid)) return@withPermit null
            peek(session, original)?.let { return@withPermit it }
            val frame = withTimeoutOrNull(12_000) {
                val stream = backup.openVideoStream(original, session.uid)
                if (!isCurrent()) return@withTimeoutOrNull null
                decodeCloudVideoThumbnail(CloudVideoThumbnailSource(stream, original.sizeBytes, ::isCurrent))
            } ?: return@withPermit null
            synchronized(this) {
                if (!isCurrent()) return@synchronized null
                images.put(original.uploadId, frame)
                frame
            }
        }
    }
}

internal suspend fun decodeCloudVideoThumbnail(range: CloudVideoThumbnailSource): Bitmap? = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { range.close() }
        val source = object : MediaDataSource() {
            override fun getSize(): Long = range.sizeBytes
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                range.readAt(position, buffer, offset, size)
            override fun close() = range.close()
        }
        try {
            if (continuation.isActive) {
                val retriever = MediaMetadataRetriever()
                val frame = try {
                    retriever.setDataSource(source)
                    retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 384)
                } finally {
                    source.close()
                    runCatching { retriever.release() }
                }
                continuation.resumeWith(Result.success(frame))
            }
        } catch (error: Exception) {
            continuation.resumeWith(Result.failure(error))
        } finally {
            range.close()
        }
    }
}

@Composable
internal fun CloudVideoThumbnail(
    original: CloudOriginal,
    uid: String?,
    backup: CloudBackup?,
    modifier: Modifier = Modifier,
    open: (() -> Unit)? = null,
    autoLoad: Boolean = true,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val session by CloudVideoThumbnailStore.session.collectAsStateWithLifecycle()
    val owner = session?.takeIf {
        it.uid == uid && backup?.accessFor(it.uid)?.namespace == it.namespace
    }
    var bitmap by remember(owner, backup, original.uploadId) {
        mutableStateOf(owner?.let { CloudVideoThumbnailStore.peek(it, original) })
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, backup, original.uploadId, autoLoad, lifecycle) {
        if (owner == null || backup == null || !autoLoad) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                bitmap = CloudVideoThumbnailStore.load(owner, original, backup)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                bitmap = null
            }
        }
    }
    val action = if (open == null) Modifier else Modifier.plainClick(action = open)
    Box(modifier.background(Panel).then(action)
        .semantics { contentDescription = "클라우드 동영상: " + original.displayName }) {
        val loaded = bitmap
        if (loaded == null) {
            GalliIcon(Icons.Outlined.Movie, null, Modifier.align(Alignment.Center).size(32.dp), tint = Muted)
        } else {
            Image(loaded.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = contentScale)
        }
    }
}
