package com.hebi.gallipick.domain

import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PhotoOcrMetadata(
    val uri: String,
    val fingerprint: String,
    val volumeVersion: String,
    val status: String,
)

internal fun PhotoOcrEntry.metadata() = PhotoOcrMetadata(uri, fingerprint, volumeVersion, status.name)

internal class PhotoOcrSource(
    val metadata: Flow<List<PhotoOcrMetadata>>,
    val load: suspend (List<String>) -> List<PhotoOcrEntry>,
)

internal data class PhotoOcrSummary(val total: Int, val indexed: Int, val failures: Int) {
    val pendingCount: Int get() = (total - indexed - failures).coerceAtLeast(0)
}

internal data class PhotoOcrResults(
    val items: List<MediaItem>,
    val entries: Map<String, PhotoOcrEntry>,
)

/** Scoped to one accessible catalog, filter and OCR snapshot. Only matching excerpts leave the search. */
internal class PhotoOcrSearchIndex private constructor(
    val summary: PhotoOcrSummary,
    private val candidates: List<MediaItem>,
    private val load: suspend (List<String>) -> List<PhotoOcrEntry>,
) {
    private class Text(val entry: PhotoOcrEntry, val normalized: String)
    private val cache = mutableMapOf<String, Text>()
    private val mutex = Mutex()
    private var cachedChars = 0

    // Keep the consent panel's total scoped to the entire allowed library. Restrict only
    // the candidates whose recognized text will be read for a particular folder search.
    fun restrictedTo(matches: (MediaItem) -> Boolean): PhotoOcrSearchIndex =
        PhotoOcrSearchIndex(summary, candidates.filter(matches), load)

    suspend fun search(query: String, category: SmartCategory? = null): PhotoOcrResults = mutex.withLock {
        // A selected category and typed text are separate predicates. A label is never a query token.
        val intent = category?.takeIf { it.requiresOcr }
        val today = LocalDate.now()
        val terms = PhotoOcrIndexPolicy.terms(query)
        if (terms.isEmpty() && intent == null) return PhotoOcrResults(emptyList(), emptyMap())
        val items = mutableListOf<MediaItem>()
        val entries = mutableMapOf<String, PhotoOcrEntry>()
        val context = currentCoroutineContext()
        for (offset in candidates.indices step BATCH_SIZE) {
            context.ensureActive()
            val batch = candidates.subList(offset, minOf(offset + BATCH_SIZE, candidates.size))
            val missing = batch.mapNotNull { it.uri.takeUnless(cache::containsKey) }
            val rows = if (missing.isEmpty()) emptyMap() else load(missing).associateBy { it.uri }
            for (item in batch) {
                context.ensureActive()
                val text = cache[item.uri] ?: read(item, rows[item.uri]) ?: continue
                val matches = terms.all(text.normalized::contains) &&
                    (intent == null || intent in smartCategories(item, text.entry, today))
                if (matches) {
                    items += item
                    val original = text.entry.recognizedText
                    entries[item.uri] = if (original.length <= 450) text.entry else
                        text.entry.copy(recognizedText = PhotoOcrIndexPolicy.snippet(original, query, 450))
                }
            }
        }
        PhotoOcrResults(items, entries)
    }

    private fun read(item: MediaItem, entry: PhotoOcrEntry?): Text? {
        // The OCR worker or a catalog refresh can replace a row between metadata and text reads.
        if (entry == null || entry.status != OcrResultStatus.SUCCESS ||
            !item.matchesOcr(entry.fingerprint, entry.volumeVersion)) return null
        val text = Text(entry, PhotoOcrIndexPolicy.normalized(entry.recognizedText))
        val chars = entry.recognizedText.length + text.normalized.length
        if (cachedChars + chars <= MAX_CACHE_CHARS) {
            cache[item.uri] = text
            cachedChars += chars
        }
        return text
    }

    companion object {
        private const val BATCH_SIZE = 96
        private const val MAX_CACHE_CHARS = 2_000_000

        suspend fun prepare(
            items: List<MediaItem>,
            metadata: List<PhotoOcrMetadata>,
            filter: MediaFilter,
            load: suspend (List<String>) -> List<PhotoOcrEntry>,
        ): PhotoOcrSearchIndex {
            val context = currentCoroutineContext()
            val byUri = metadata.associateBy { it.uri }
            var count = 0
            var indexed = 0
            var failures = 0
            val seen = hashSetOf<String>()
            val candidates = items.filter { item ->
                context.ensureActive()
                if (item.kind != MediaKind.PHOTO || item.isTrashed || item.sizeBytes <= 0 ||
                    item.volumeVersion.isBlank() || !seen.add(item.uri)) return@filter false
                count++
                val row = byUri[item.uri] ?: return@filter false
                if (!item.matchesOcr(row.fingerprint, row.volumeVersion)) return@filter false
                when (row.status) {
                    OcrResultStatus.FAILED.name -> failures++
                    OcrResultStatus.NO_TEXT.name, OcrResultStatus.SUCCESS.name -> indexed++
                }
                row.status == OcrResultStatus.SUCCESS.name
            }
            val sorted = MediaQuery.apply(candidates, filter.copy(kind = MediaKind.PHOTO, query = ""))
            return PhotoOcrSearchIndex(PhotoOcrSummary(count, indexed, failures), sorted, load)
        }
    }
}
