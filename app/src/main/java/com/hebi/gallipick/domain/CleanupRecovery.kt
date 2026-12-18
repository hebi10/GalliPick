package com.hebi.gallipick.domain

import java.security.MessageDigest
import java.util.Base64

internal data class RecoveryReview(val available: List<MediaItem>, val restored: Int, val unknown: Int)

/** Evidence of the specific trash transition. Never reconstruct a URI from a stored key. */
internal object CleanupRecovery {
    const val LIFETIME_MS = 30L * 24 * 60 * 60 * 1000
    const val MAX_OPERATIONS = 30

    private fun identity(file: MediaItem): String {
        val bytes = listOf(file.uri, file.volume, file.volumeVersion, file.kind.name, file.sizeBytes, file.dateAddedMs)
            .joinToString("\u0000").toByteArray()
        return "${file.id}:" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    fun key(file: MediaItem): String? =
        if (!file.isTrashed || file.generationModified <= 0 || file.volumeVersion.isBlank()) null
        else "${identity(file)}:${file.generationModified}:${file.dateModifiedMs}"

    fun valid(entry: CleanupHistoryEntry, now: Long): Boolean =
        entry.action == CleanupHistoryAction.MOVE_TO_TRASH &&
            entry.confirmedCount in 1..SelectionPolicy.MAX_SELECTION_SIZE &&
            entry.restoreKeys.size in 1..entry.confirmedCount &&
            entry.occurredAtMs > 0 && now - entry.occurredAtMs in 0L until LIFETIME_MS

    fun review(entry: CleanupHistoryEntry, trash: List<MediaItem>, active: List<MediaItem>, now: Long): RecoveryReview {
        if (!valid(entry, now)) return RecoveryReview(emptyList(), 0, entry.confirmedCount)
        val ids = entry.restoreKeys.mapNotNullTo(hashSetOf()) { it.substringBefore(':').toLongOrNull() }
        val available = trash.filter { it.id in ids && key(it)?.let(entry.restoreKeys::contains) == true }
            .distinctBy { it.uri }
        // Restoration itself changes the generation. A later trash event must still match the full key.
        val remaining = (entry.restoreKeys - available.mapNotNull(::key).toSet()).mapTo(hashSetOf()) {
            it.substringBeforeLast(':').substringBeforeLast(':')
        }
        val restored = active.asSequence().filter { !it.isTrashed && it.id in ids }
            .count { remaining.remove(identity(it)) }
        return RecoveryReview(available, restored, entry.confirmedCount - available.size - restored)
    }
}
