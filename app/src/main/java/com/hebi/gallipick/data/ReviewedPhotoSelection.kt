package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.SimilarPhotoGroup
import com.hebi.gallipick.domain.SimilarPhotoReviewPolicy

/** A photo can appear in both a burst and a similarity review. Every original review must still hold. */
internal fun retainedReviewedPhotos(
    reviewed: Collection<SimilarPhotoGroup>,
    current: Collection<SimilarPhotoGroup>,
    selected: Map<String, MediaItem>,
    protectedFolders: Set<String>,
): List<MediaItem> {
    if (reviewed.isEmpty() || selected.isEmpty()) return emptyList()
    val liveGroups = current.associateBy { it.id }
    val accepted = linkedMapOf<String, MediaItem>()
    val invalid = hashSetOf<String>()
    for (original in reviewed) {
        val live = liveGroups[original.id]
        if (live == null || live.photos.size != original.photos.size ||
            live.photos.none { it.item.uri !in selected } ||
            live.photos.indices.any { index ->
                val before = original.photos[index]
                val after = live.photos[index]
                before.phash != after.phash || after.item.volumeVersion.isBlank() ||
                    !MediaCachePolicy.sameVersion(before.item, after.item)
            }) {
            original.photos.filter { it.item.uri in selected }.mapTo(invalid) { it.item.uri }
            continue
        }
        for (photo in live.photos) {
            val item = photo.item
            val previous = selected[item.uri] ?: continue
            if (MediaCachePolicy.sameVersion(previous, item) &&
                SimilarPhotoReviewPolicy.allowed(item, protectedFolders)) {
                accepted[item.uri] = item
            } else invalid += item.uri
        }
    }
    return accepted.values.filterNot { it.uri in invalid }.take(SelectionPolicy.MAX_SELECTION_SIZE)
}
