package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.*

internal data class MediaUsage(val volume: String, val kind: MediaKind, val count: Int, val bytes: Long)

internal data class StorageOverview(
    val usage: List<MediaUsage>,
    val review: List<MediaItem>,
    val largest: CleanupSuggestion?,
    val duplicateCopies: List<MediaItem>,
)

/** Usage includes protected files. Review lists never include them or a designated keeper. */
internal fun storageOverview(state: AppUiState): StorageOverview {
    val items = state.items.filterNot { it.isTrashed }.distinctBy { it.uri }
    val usage = items.groupBy { it.volume to it.kind }.map { (key, files) ->
        MediaUsage(key.first, key.second, files.size, FolderStoragePolicy.sumSizes(files))
    }.sortedByDescending { it.bytes }
    val kept = state.duplicateKeepers.values.toMutableSet()
    state.reviewEntries.filter { it.decision == PhotoReviewDecision.KEEP }.mapTo(kept) { it.uri }
    val groups = DuplicateReviewPolicy.rankedGroups(state.duplicates, items, state.duplicateKeepers, state.protectedFolders)
    for (ranked in groups) {
        val group = ranked.group
        // Keep one current original even when it is also a large video or a screenshot.
        kept += DuplicatePolicy.recommendedKeep(group, state.duplicateKeepers[group.hash]).uri
    }
    val eligible = items.filter {
        it.uri !in kept && it.sizeBytes > 0 && SimilarPhotoReviewPolicy.allowed(it, state.protectedFolders)
    }
    val copies = if (state.scan.phase == ScanPhase.COMPLETE) {
        groups.flatMap { it.candidates }.filterNot { it.uri in kept }.distinctBy { it.uri }
    } else emptyList()
    val categories = cleanupSuggestions(eligible).filter { it.items.isNotEmpty() }
    val review = (copies + categories.flatMap { it.items }.sortedByDescending { it.sizeBytes }).distinctBy { it.uri }
    return StorageOverview(usage, review, categories.maxByOrNull { FolderStoragePolicy.sumSizes(it.items) }, copies)
}
