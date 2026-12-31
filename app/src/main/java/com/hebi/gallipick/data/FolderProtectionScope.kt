package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// Catalog isProtected merges path and per-file rules. Read the latter only while confirming.
internal fun MediaRepository.individualProtection(): Flow<Set<String>> =
    dao.observeProtection().map { rows -> rows.mapTo(hashSetOf()) { it.uri } }

internal data class FolderProtectionScope(
    val volumes: Set<String>,
    val subfolders: Int,
    val files: Int,
    val released: Int,
    val releasedFavorites: Int,
)

/** Count visible files that would lose their last protection rule, never infer trash eligibility. */
internal fun folderProtectionScope(
    path: String, items: List<MediaItem>, protectedFolders: Set<String>, individual: Set<String>,
): FolderProtectionScope {
    val target = MediaCachePolicy.normalizeFolder(path)
    val scope = listOf(target)
    val remaining = protectedFolders.filterNot { it == target }
    val subfolders = hashSetOf<Pair<String, String>>()
    val volumes = sortedSetOf<String>()
    val seen = hashSetOf<String>()
    var released = 0
    var favorites = 0
    for (item in items) {
        if (item.isTrashed || !MediaCachePolicy.isProtected(item.uri, item.relativePath, emptySet(), scope) ||
            !seen.add(item.uri)) continue
        volumes += item.volume
        val folder = MediaCachePolicy.normalizeFolder(item.relativePath)
        if (folder != target) subfolders.add(item.volume to folder)
        if (target in protectedFolders && !MediaCachePolicy.isProtected(item.uri, folder, individual, remaining)) {
            released++
            if (item.isFavorite) favorites++
        }
    }
    return FolderProtectionScope(volumes, subfolders.size, seen.size, released, favorites)
}
