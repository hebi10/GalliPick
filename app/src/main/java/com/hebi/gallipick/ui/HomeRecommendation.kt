package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*

internal enum class HomeTask { ACCESS, READ, RETRY, EMPTY, SCAN, ANALYSIS, RESUME, COPIES, VIDEO, PAIRS, CHECK, FIND, BROWSE }

internal data class HomeRecommendation(
    val task: HomeTask,
    val ids: List<String> = emptyList(),
    val preview: List<MediaItem> = emptyList(),
    val photoCount: Int = 0,
    val deferred: Boolean = false,
    val deferredCount: Int = 0,
)

internal fun AppUiState.storageTight(): Boolean = totalStorageBytes > 0 &&
    freeStorageBytes in 0..(totalStorageBytes / 10)

internal fun AppUiState.currentPhotoGroups(): List<SimilarPhotoGroup> {
    if (access == MediaAccess.NONE || !catalogReady || loading || catalogError != null ||
        photoAnalysis.phase != PhotoAnalysisPhase.COMPLETE || (similarGroups.isEmpty() && burstGroups.isEmpty())
    ) return emptyList()
    val current = items.associateBy { it.uri }
    return (similarGroups + burstGroups).distinctBy { it.id }.filter { group ->
        group.photos.size >= 2 && group.photos.all { (photo) ->
            photo.kind == MediaKind.PHOTO && !photo.isTrashed && current[photo.uri] == photo
        }
    }
}

internal fun AppUiState.inboxGroups(): List<SimilarPhotoGroup> {
    if (access == MediaAccess.NONE || !catalogReady || loading || catalogError != null) return emptyList()
    return currentPhotoGroups() + singleReviewGroups(items, reviewEntries)
}

// Compute against one verified catalog snapshot. This function never starts a scan.
internal fun homeRecommendation(
    state: AppUiState,
    overview: HomeOverview?,
    today: List<MediaItem> = overview?.swipePhotos(emptySet()).orEmpty(),
): HomeRecommendation {
    fun task(t: HomeTask) = HomeRecommendation(t)
    if (state.access == MediaAccess.NONE) return task(HomeTask.ACCESS)
    if (state.catalogError != null) return task(HomeTask.RETRY)
    if (state.loading || !state.catalogReady) return task(HomeTask.READ)
    if (state.items.isEmpty()) return task(HomeTask.EMPTY)
    if (state.scan.phase in listOf(ScanPhase.QUEUED, ScanPhase.RUNNING, ScanPhase.PAUSED)) return task(HomeTask.SCAN)
    if (state.photoAnalysis.phase in listOf(PhotoAnalysisPhase.QUEUED, PhotoAnalysisPhase.RUNNING, PhotoAnalysisPhase.PAUSED)) {
        return task(HomeTask.ANALYSIS)
    }
    if (overview == null) return task(HomeTask.READ)
    if (overview.count == 0) return task(HomeTask.EMPTY)
    val groups = state.inboxGroups()
    val progress = PhotoReviewInboxPolicy.summaries(groups, state.reviewEntries, state.protectedFolders)
    fun comparison(task: HomeTask, options: List<PhotoReviewGroupProgress>, deferred: Boolean = false): HomeRecommendation {
        val chosen = options.take(3)
        return HomeRecommendation(task, chosen.map { it.group.id }, chosen.first().group.items.take(2),
            chosen.sumOf { it.group.photos.size }, deferred, chosen.sumOf { it.deferredCount })
    }
    val unfinished = progress.filter { it.started && !it.completed }
    val deferred = unfinished.filter { it.deferredCount > 0 }
    if (deferred.isNotEmpty()) return comparison(HomeTask.RESUME, deferred, true)
    if (unfinished.isNotEmpty()) return comparison(HomeTask.RESUME, unfinished)
    if (overview.scanCount > 0 && state.scan.phase == ScanPhase.COMPLETE) return task(HomeTask.COPIES)
    val video = overview.firstVideo
    val fresh = progress.filter { !it.started && !it.group.isSingleReview }.sortedByDescending { it.group.photos.maxOf { p -> p.item.capturedAt } }
    if (video != null && overview.hasLargeVideo && (fresh.isEmpty() || state.storageTight())) {
        return HomeRecommendation(HomeTask.VIDEO, preview = listOf(video))
    }
    if (fresh.isNotEmpty()) return comparison(HomeTask.PAIRS, fresh)
    val canFind = today.size >= 2 && state.photoAnalysis.phase != PhotoAnalysisPhase.COMPLETE
    // A short clip must not displace a useful photo task, even with very little space left.
    if (video != null && canFind) return HomeRecommendation(HomeTask.FIND, preview = today.take(2))
    if (video != null) return HomeRecommendation(HomeTask.VIDEO, preview = listOf(video))
    if (state.scan.phase != ScanPhase.COMPLETE && overview.hasEqualSize) return task(HomeTask.CHECK)
    if (canFind) return HomeRecommendation(HomeTask.FIND, preview = today.take(2))
    return task(HomeTask.BROWSE)
}
