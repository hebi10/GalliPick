package com.hebi.gallipick.ui

import com.hebi.gallipick.data.MediaCachePolicy
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.DuplicateReviewPolicy
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SelectionPolicy

/** Resolve the entire draft against the live catalog before mutating any selection. */
internal fun confirmDuplicateLocation(
    group: DuplicateGroup,
    keeperUri: String?,
    candidates: Set<String>,
    selected: Collection<MediaItem>,
    groups: List<DuplicateGroup>,
    items: List<MediaItem>,
    keepers: Map<String, String>,
    protectedFolders: Set<String>,
): List<MediaItem>? {
    val ranked = DuplicateReviewPolicy.rankedGroups(groups, items, keepers, protectedFolders)
    val current = ranked.singleOrNull { it.group.hash == group.hash } ?: return null
    if (current.group != group || keepers[group.hash] != keeperUri) return null
    val members = group.items.mapTo(hashSetOf()) { it.uri }
    if (keeperUri != null && keeperUri !in members) return null
    val approved = current.candidates.filter { it.uri in candidates }
    if (approved.size != candidates.size) return null

    val retained = selected.filterNot { it.uri in members }
    if (retained.size + approved.size > SelectionPolicy.MAX_SELECTION_SIZE) return null
    if (retained.isNotEmpty()) {
        val eligible = ranked.asSequence().flatMap { it.candidates }.associateBy { it.uri }
        if (retained.any { original ->
                val live = eligible[original.uri]
                live == null || !MediaCachePolicy.sameVersion(original, live)
            }) return null
    }
    return retained + approved
}
