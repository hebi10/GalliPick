package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.*
import com.hebi.gallipick.domain.PhotoReviewDecision.CANDIDATE
import com.hebi.gallipick.domain.PhotoReviewDecision.DEFER

internal enum class ReviewFilter(val title: String) {
    ALL("전체"), DEFERRED("보류"), COMPLETE("완료"), PENDING("미완료");

    fun matches(progress: PhotoReviewGroupProgress): Boolean = when (this) {
        ALL -> true
        DEFERRED -> progress.deferredCount > 0
        COMPLETE -> progress.completed
        PENDING -> !progress.completed
    }
}

internal fun SimilarPhotoGroup.currentPhotos(): SimilarPhotoGroup = copy(
    photos = photos.filter { it.item.kind == MediaKind.PHOTO && !it.item.isTrashed }
        .distinctBy { it.item.uri },
)

internal fun reviewInboxProgress(
    groups: List<SimilarPhotoGroup>,
    entries: List<PhotoReviewEntry>,
    protectedFolders: Set<String>,
): List<PhotoReviewGroupProgress> {
    val current = groups.map { it.currentPhotos() }.distinctBy { it.id }.filter { group ->
        group.photos.size >= 2 || (group.photos.size == 1 && group.id == "single:" + group.photos.single().item.uri)
    }
    return PhotoReviewInboxPolicy.summaries(current, entries, protectedFolders)
        .filter { it.group.photos.size > 1 || it.started }
}

internal fun reviewInboxGroupIds(
    groups: List<SimilarPhotoGroup>,
    entries: List<PhotoReviewEntry>,
    protectedFolders: Set<String>,
    filter: ReviewFilter,
): List<String> = reviewInboxProgress(groups, entries, protectedFolders)
    .filter(filter::matches).map { it.group.id }

internal fun reviewQueueFrom(visible: List<String>, id: String): List<String> =
    visible.dropWhile { it != id }

/** Hidden groups can veto a candidate, but must never add to the current selection. */
internal fun visibleReviewCandidates(
    visibleIds: List<String>,
    valid: List<PhotoReviewEntry>,
    all: List<PhotoReviewEntry>,
): Set<String> {
    val scope = visibleIds.toSet()
    return actionableReviewUris(valid.filter { it.groupId in scope }, all)
}

/** No decision means unmarked. A saved candidate note never grants a cleanup selection. */
internal data class PhotoReviewDraft(val decisions: Map<String, PhotoReviewDecision> = emptyMap()) {
    val candidates: Set<String> = decisions.filterValues { it == CANDIDATE }.keys

    fun choose(
        group: SimilarPhotoGroup,
        uri: String,
        decision: PhotoReviewDecision?,
        protectedFolders: Set<String>,
    ): PhotoReviewDraft {
        if (group.photos.none { it.item.uri == uri && !it.item.isTrashed }) return this
        if (decision == CANDIDATE &&
            !SimilarPhotoReviewPolicy.maySelect(group, candidates, uri, protectedFolders)
        ) return this
        return PhotoReviewDraft(if (decision == null) decisions - uri else decisions + (uri to decision))
    }

    fun deferAll(group: SimilarPhotoGroup): PhotoReviewDraft =
        PhotoReviewDraft(group.currentPhotos().photos.associate { it.item.uri to DEFER })

    fun requestedCandidates(requested: Set<String>): Set<String> = candidates.intersect(requested)

    fun canApply(group: SimilarPhotoGroup, protectedFolders: Set<String>): Boolean {
        val items = group.currentPhotos().photos.associateBy { it.item.uri }
        return items.size >= 2 && items.keys.containsAll(decisions.keys) &&
            candidates.size < items.size && candidates.all {
                SimilarPhotoReviewPolicy.allowed(items.getValue(it).item, protectedFolders)
            }
    }

    companion object {
        fun from(
            group: SimilarPhotoGroup,
            entries: List<PhotoReviewEntry>,
            protectedFolders: Set<String>,
        ) = PhotoReviewDraft(PhotoReviewInboxPolicy.valid(listOf(group), entries, protectedFolders)
            .associate { it.uri to it.decision })
    }
}
