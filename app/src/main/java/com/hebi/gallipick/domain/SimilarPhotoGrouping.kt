package com.hebi.gallipick.domain

/** Candidate photos only. Perceptual similarity never establishes byte identity or deletion eligibility. */
data class SimilarPhoto(
    val item: MediaItem,
    val phash: String,
    val sharpnessScore: Double? = null,
    val exposureScore: Double? = null,
)

data class SimilarPhotoGroup(val id: String, val photos: List<SimilarPhoto>) {
    val items: List<MediaItem> get() = photos.map { it.item }
    val totalBytes: Long get() {
        var result = 0L
        photos.forEach { photo ->
            val bytes = photo.item.sizeBytes.coerceAtLeast(0L)
            result = if (bytes > Long.MAX_VALUE - result) Long.MAX_VALUE else result + bytes
        }
        return result
    }
}

/** Fixed 8-band index: distance <= 6 guarantees that at least one 8-bit band matches. */
object SimilarPhotoGrouper {
    const val MAX_DISTANCE = 6
    private const val BANDS = 8

    private class Member(val photo: SimilarPhoto) {
        val bits = photo.phash.toULong(16).toLong()
        fun band(position: Int): Int = ((bits ushr (position * 8)) and 0xff).toInt()
    }

    fun groups(
        items: List<SimilarPhoto>,
        maxDistance: Int = MAX_DISTANCE,
        checkActive: () -> Unit = {},
    ): List<SimilarPhotoGroup> {
        require(maxDistance in 0..7)
        val valid = items.asSequence()
            .filter { it.item.kind == MediaKind.PHOTO && !it.item.isTrashed && it.item.width > 0 && it.item.height > 0 }
            .filter { it.phash.length == 16 && it.phash.all { c -> c in "0123456789abcdef" } }
            .distinctBy { it.item.uri }.sortedBy { it.item.uri }.toList()
        val clusters = mutableListOf<MutableList<Member>>()
        val index = Array(BANDS) { mutableMapOf<Int, MutableList<Int>>() }
        for (photo in valid) {
            checkActive()
            val member = Member(photo)
            val candidates = linkedSetOf<Int>()
            for (band in 0 until BANDS) {
                index[band][member.band(band)]?.let(candidates::addAll)
            }
            var target = -1
            var bestDistance = maxDistance + 1
            // Keep complete-link matching and the lowest cluster id on ties.
            candidate@ for (id in candidates) {
                var largest = 0
                for (existing in clusters[id]) {
                    if (!similarAspect(photo.item, existing.photo.item)) continue@candidate
                    val distance = java.lang.Long.bitCount(member.bits xor existing.bits)
                    if (distance > maxDistance || distance > bestDistance) continue@candidate
                    largest = maxOf(largest, distance)
                }
                if (largest < bestDistance || (largest == bestDistance && id < target)) {
                    target = id
                    bestDistance = largest
                }
            }
            if (target >= 0) clusters[target] += member
            else {
                val id = clusters.size
                clusters += mutableListOf(member)
                for (band in 0 until BANDS) {
                    index[band].getOrPut(member.band(band)) { mutableListOf() } += id
                }
            }
        }
        return clusters.filter { it.size >= 2 }.map { members ->
            val first = members.first().photo
            SimilarPhotoGroup(first.item.uri + "#" + first.phash, members.map { it.photo })
        }.sortedWith(compareByDescending<SimilarPhotoGroup> { it.photos.size }.thenBy { it.id })
    }

    private fun similarAspect(first: MediaItem, second: MediaItem): Boolean {
        val firstRatio = first.width.toDouble() / first.height
        val secondRatio = second.width.toDouble() / second.height
        return kotlin.math.abs(firstRatio / secondRatio - 1.0) <= 0.12
    }
}

object SimilarPhotoReviewPolicy {
    fun allowed(item: MediaItem, protectedFolders: Set<String>): Boolean {
        val folder = item.relativePath.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        return !item.isTrashed && !item.isFavorite && !item.isProtected &&
            protectedFolders.none {
                val protected = it.trim('/').let { path -> if (path.isEmpty()) "" else "$path/" }
                protected == folder || protected.isNotEmpty() && folder.startsWith(protected)
            }
    }

    fun maySelect(group: SimilarPhotoGroup, selected: Set<String>, candidateUri: String, protectedFolders: Set<String>): Boolean {
        val candidate = group.photos.firstOrNull { it.item.uri == candidateUri }?.item ?: return false
        if (!allowed(candidate, protectedFolders)) return false
        val after = selected + candidateUri
        return group.photos.any { it.item.uri !in after }
    }

    fun retained(group: SimilarPhotoGroup, selected: Set<String>): List<MediaItem> =
        group.photos.map { it.item }.filterNot { it.uri in selected }
}
