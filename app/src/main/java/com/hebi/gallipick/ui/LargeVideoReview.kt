package com.hebi.gallipick.ui

import android.content.Context
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoReviewDecision
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

internal fun largestReviewVideos(state: AppUiState): List<MediaItem> {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return emptyList()
    return storageOverview(state).eligible.filter { it.kind == MediaKind.VIDEO }
        .sortedWith(compareByDescending<MediaItem> { it.sizeBytes }.thenBy { it.uri }).take(10)
}

internal fun videoPreviewTimesUs(durationMs: Long): List<Long> {
    if (durationMs <= 0) return emptyList()
    return listOf(0L, TimeUnit.MILLISECONDS.toMicros(durationMs / 2), TimeUnit.MILLISECONDS.toMicros(durationMs - 1))
}

// Review notes never grant permission to move a file. Persist only a version-specific
// digest and the decision, without a readable URI, directory or display name.
internal fun videoReviewKey(item: MediaItem): String {
    val version = "${item.uri}\u0000${item.volume}\u0000${item.volumeVersion}\u0000${item.id}\u0000${item.fingerprint}"
    return Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(version.toByteArray()))
}

private const val NOTE_LIMIT = 100
private fun videoNotes(context: Context) = context.getSharedPreferences("video_reviews", Context.MODE_PRIVATE)

internal fun loadVideoReviewNotes(context: Context): Map<String, PhotoReviewDecision> =
    videoNotes(context).getString("notes", null).orEmpty().lineSequence().take(NOTE_LIMIT)
        .mapNotNull { line ->
            val key = line.substringBefore(':')
            val decision = PhotoReviewDecision.entries.firstOrNull { it.name == line.substringAfter(':') }
            if (decision == null || key.isEmpty()) null else key to decision
        }.toMap()

internal fun updateVideoReviewNote(
    context: Context, notes: Map<String, PhotoReviewDecision>, key: String, decision: PhotoReviewDecision,
): Map<String, PhotoReviewDecision> {
    val updated = buildMap {
        if (notes[key] != decision) put(key, decision)
        for ((id, previous) in notes) {
            if (size == NOTE_LIMIT) break
            if (id != key) put(id, previous)
        }
    }
    val encoded = updated.entries.joinToString("\n") { "${it.key}:${it.value.name}" }
    videoNotes(context).edit().putString("notes", encoded).apply()
    return updated
}
