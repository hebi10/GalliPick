package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.*

internal data class MediaUsage(val volume: String, val kind: MediaKind, val count: Int, val bytes: Long)

internal data class StorageOverview(
    val usage: List<MediaUsage>,
    val review: List<MediaItem>,
    val largest: CleanupSuggestion?,
    val duplicateCopies: List<MediaItem>,
    val eligible: List<MediaItem>,
    val scanCopies: List<MediaItem>,
    val hasDuplicateGroups: Boolean,
) {
    val hasLargeVideo = eligible.any { it.kind == MediaKind.VIDEO && it.sizeBytes >= LARGE_VIDEO_BYTES }
    val scanBytes = FolderStoragePolicy.sumSizes(scanCopies)
    val reviewBytes = FolderStoragePolicy.sumSizes(review)
}

/** Usage includes protected files. Review lists never include them or a designated keeper. */
internal fun storageOverview(
    state: AppUiState, videoNotes: Map<String, PhotoReviewDecision> = emptyMap(),
): StorageOverview {
    val items = state.items.filterNot { it.isTrashed }.distinctBy { it.uri }
    val usage = items.groupBy { it.volume to it.kind }.map { (key, files) ->
        MediaUsage(key.first, key.second, files.size, FolderStoragePolicy.sumSizes(files))
    }.sortedByDescending { it.bytes }
    val kept = state.duplicateKeepers.values.toMutableSet()
    if (videoNotes.isNotEmpty()) items.forEach { file ->
        if (file.kind == MediaKind.VIDEO) {
            val decision = videoNotes[videoReviewKey(file)]
            if (decision == PhotoReviewDecision.KEEP || decision == PhotoReviewDecision.DEFER) kept += file.uri
        }
    }
    val held = state.reviewEntries.filter { it.decision != PhotoReviewDecision.CANDIDATE }.groupBy { it.uri }
    if (held.isNotEmpty()) items.forEach { item ->
        if (held[item.uri]?.any { it.isCurrent(item) } == true) kept += item.uri
    }
    (state.similarGroups + state.burstGroups).forEach { group ->
        group.photos.firstOrNull()?.let { kept += it.item.uri }
    }
    val groups = DuplicateReviewPolicy.rankedGroups(state.duplicates, items, state.duplicateKeepers, state.protectedFolders)
    for (ranked in groups) {
        val group = ranked.group
        // Keep one current original even when it is also a large video or a screenshot.
        kept += DuplicatePolicy.recommendedKeep(group, state.duplicateKeepers[group.hash]).uri
    }
    val eligible = items.filter {
        it.uri !in kept && it.sizeBytes > 0 && SimilarPhotoReviewPolicy.allowed(it, state.protectedFolders)
    }
    // Match the existing result list, then respect other review decisions for space goals.
    val complete = state.scan.phase == ScanPhase.COMPLETE
    val scanCopies = if (complete) groups.flatMap { it.candidates }.distinctBy { it.uri } else emptyList()
    val copies = scanCopies.filterNot { it.uri in kept }
    val categories = cleanupSuggestions(eligible).filter { it.items.isNotEmpty() }
    val review = (copies + categories.flatMap { it.items }.sortedByDescending { it.sizeBytes }).distinctBy { it.uri }
    return StorageOverview(usage, review, categories.maxByOrNull { FolderStoragePolicy.sumSizes(it.items) },
        copies, eligible, scanCopies, complete && groups.isNotEmpty())
}

internal data class GoalReview(val files: List<MediaItem>, val bytes: Long, val difference: Long)

internal fun parseGoalBytes(input: String): Long? = input.toLongOrNull()
    ?.takeIf { it in 1..(Long.MAX_VALUE shr 30) }?.shl(30)

internal fun goalReview(review: List<MediaItem>, target: Long): GoalReview {
    require(target > 0)
    var bytes = 0L
    val files = buildList {
        for (file in review) {
            if (bytes >= target) break
            add(file)
            bytes += file.sizeBytes.coerceIn(0, Long.MAX_VALUE - bytes)
        }
    }
    return GoalReview(files, bytes, bytes - target)
}
