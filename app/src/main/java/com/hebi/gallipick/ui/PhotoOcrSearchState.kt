package com.hebi.gallipick.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.withContext

internal class PhotoOcrSearchState(
    val summary: PhotoOcrSummary? = null,
    val results: PhotoOcrResults = PhotoOcrResults(emptyList(), emptyMap()),
    val sections: List<FileSection<MediaItem>> = emptyList(),
    val pending: Boolean = false,
    val failed: Boolean = false,
)

/** Changing any input drops previous results synchronously, before the replacement task can launch. */
@Composable
internal fun rememberPhotoOcrSearch(
    source: PhotoOcrSource,
    items: List<MediaItem>,
    filter: MediaFilter,
    phase: OcrPhase,
    query: String,
    category: SmartCategory? = null,
    folder: FileFolderKey? = null,
): PhotoOcrSearchState {
    val scanning = phase == OcrPhase.QUEUED || phase == OcrPhase.RUNNING
    var index by remember(source, items, filter, scanning, folder) { mutableStateOf<PhotoOcrSearchIndex?>(null) }
    var metadataFailed by remember(source, items, filter, scanning, folder) { mutableStateOf(false) }
    LaunchedEffect(source, items, filter, scanning, folder) {
        // Scan progress is a separate stream. Reopen the index on pause/completion, not on each write.
        val snapshots = if (scanning) source.metadata.take(1) else source.metadata
        try {
            snapshots.collectLatest { metadata ->
                index = null
                index = withContext(Dispatchers.Default) {
                    val prepared = PhotoOcrSearchIndex.prepare(items, metadata, filter, source.load)
                    if (folder == null) prepared else prepared.restrictedTo(folder::contains)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            index = null
            metadataFailed = true
        }
    }

    if (metadataFailed) return PhotoOcrSearchState(failed = true)
    val current = index ?: return PhotoOcrSearchState(pending = true)
    if (query.isBlank() && category?.requiresOcr != true) return PhotoOcrSearchState(summary = current.summary)
    var state by remember(current, query, category) {
        mutableStateOf(PhotoOcrSearchState(summary = current.summary, pending = true))
    }
    LaunchedEffect(current, query, category) {
        delay(150)
        state = try {
            withContext(Dispatchers.Default) {
                val results = current.search(query, category)
                ensureActive()
                PhotoOcrSearchState(current.summary, results, FileSections.local(results.items, filter))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PhotoOcrSearchState(summary = current.summary, failed = true)
        }
    }
    return state
}
