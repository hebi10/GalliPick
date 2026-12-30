package com.hebi.gallipick.domain

internal data class ReviewUpdate(
    val group: SimilarPhotoGroup,
    val choices: Map<String, PhotoReviewDecision>,
    val include: Set<String> = emptySet(),
)

internal fun MediaItem.asSingleReview() = SimilarPhotoGroup("single:$uri", listOf(SimilarPhoto(this, "")))

internal val SimilarPhotoGroup.isSingleReview: Boolean
    get() = photos.size == 1 && id == "single:${photos.first().item.uri}"

internal fun PhotoReviewEntry.isCurrent(item: MediaItem) = uri == item.uri &&
    item.kind == MediaKind.PHOTO && !item.isTrashed && fingerprint == item.fingerprint &&
    volumeVersion == item.volumeVersion

internal fun singleReviewGroups(items: List<MediaItem>, entries: List<PhotoReviewEntry>): List<SimilarPhotoGroup> {
    val singles = entries.filter { it.groupId == "single:${it.uri}" }
    if (singles.isEmpty()) return emptyList()
    val byUri = items.associateBy { it.uri }
    return singles.distinctBy { it.uri }.mapNotNull { entry ->
        byUri[entry.uri]?.takeIf { entry.isCurrent(it) }?.asSingleReview()
    }
}

/** A null batch is rejected as a whole. Empty choices explicitly clear only that group's notes. */
internal fun reviewRows(
    updates: List<ReviewUpdate>,
    groups: List<SimilarPhotoGroup>,
    items: List<MediaItem>,
    protectedFolders: Set<String>,
    now: Long,
    previous: List<PhotoReviewEntry> = emptyList(),
): List<PhotoReviewEntry>? {
    if (updates.isEmpty() || updates.distinctBy { it.group.id }.size != updates.size) return null
    val byUri = items.associateBy { it.uri }
    val rows = mutableListOf<PhotoReviewEntry>()
    val candidates = hashSetOf<String>()
    for ((group, choices, include) in updates) {
        if (group.photos.isEmpty() || !group.isSingleReview && groups.none { it == group }) return null
        val shown = group.items.associateBy { it.uri }
        if (shown.values.any { it.isTrashed || it.kind != MediaKind.PHOTO || byUri[it.uri] != it }) return null
        if (include.any { choices[it] != PhotoReviewDecision.CANDIDATE }) return null
        for ((uri, decision) in choices) {
            val current = shown[uri] ?: return null
            if (decision == PhotoReviewDecision.CANDIDATE) {
                if (!SimilarPhotoReviewPolicy.allowed(current, protectedFolders)) return null
                candidates.add(uri)
            }
            rows += PhotoReviewEntry(group.id, uri, current.fingerprint, current.volumeVersion, decision, now)
        }
    }
    if (candidates.isNotEmpty()) {
        val replaced = updates.mapTo(hashSetOf()) { it.group.id }
        val retained = previous.filter { it.groupId !in replaced && byUri[it.uri]?.let { item -> it.isCurrent(item) } == true }
        val combined = rows + retained
        val eligible = actionableReviewUris(PhotoReviewInboxPolicy.valid(
            groups + singleReviewGroups(items, combined), combined, protectedFolders), combined)
        if (!eligible.containsAll(candidates)) return null
        if (groups.any { group -> group.photos.size > 1 && group.photos.any { it.item.uri in candidates } &&
                group.photos.all { it.item.uri in eligible } }) return null
    }
    return rows
}

/** A hold in any current review takes priority over a candidate in another. */
internal fun actionableReviewUris(
    valid: List<PhotoReviewEntry>,
    all: List<PhotoReviewEntry> = valid,
): Set<String> {
    val held = all.filter { it.decision != PhotoReviewDecision.CANDIDATE }
        .mapTo(hashSetOf()) { Triple(it.uri, it.fingerprint, it.volumeVersion) }
    return valid.filter { it.decision == PhotoReviewDecision.CANDIDATE &&
        Triple(it.uri, it.fingerprint, it.volumeVersion) !in held }.mapTo(linkedSetOf()) { it.uri }
}

internal data class PickSummary(
    val kept: List<MediaItem>,
    val candidates: List<MediaItem>,
    val deferredCount: Int,
    val deferredGroups: Int,
)

internal fun summarizePicks(
    entries: List<PhotoReviewEntry>,
    included: Set<String>,
    items: List<MediaItem>,
    protectedFolders: Set<String>,
): PickSummary {
    val visible = items.associateBy { it.uri }
    val valid = entries.filter { row -> visible[row.uri]?.let { row.isCurrent(it) } == true }
    val kept = valid.filter { it.decision == PhotoReviewDecision.KEEP }.mapTo(linkedSetOf()) { it.uri }
    val deferred = valid.filter { it.decision == PhotoReviewDecision.DEFER && it.uri !in kept }.distinctBy { it.uri }
    val excluded = kept + deferred.map { it.uri }
    val candidates = valid.filter {
        it.decision == PhotoReviewDecision.CANDIDATE && it.uri in included && it.uri !in excluded
    }.distinctBy { it.uri }.map { visible.getValue(it.uri) }.filter { SimilarPhotoReviewPolicy.allowed(it, protectedFolders) }
    return PickSummary(kept.map { visible.getValue(it) }, candidates, deferred.size, deferred.distinctBy { it.groupId }.size)
}
