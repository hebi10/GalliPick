package com.hebi.gallipick.ui

import com.hebi.gallipick.data.MediaCachePolicy
import com.hebi.gallipick.domain.FolderStoragePolicy
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind

/** Relative paths only identify an album within one MediaStore volume. */
internal data class FileFolderKey(val volume: String, val path: String) {
    val stableKey: String get() = "${volume.length}:$volume$path"
    val title: String get() = path.substringAfterLast('/').ifEmpty { "기본 폴더" }
    fun contains(item: MediaItem): Boolean = !item.isTrashed &&
        item.volume == volume && item.relativePath.trim('/') == path
}

internal enum class FileFolderOrder(val label: String) {
    RECENT("최근 촬영순"), NAME("이름순"), SIZE("용량 큰 순"), COUNT("파일 많은 순"),
}

internal class FileFolder(val key: FileFolderKey, val items: List<MediaItem>) {
    val photoCount = items.count { it.kind == MediaKind.PHOTO }
    val videoCount = items.size - photoCount
    val bytes = FolderStoragePolicy.sumSizes(items)
    val photo = latest(MediaKind.PHOTO)
    val video = latest(MediaKind.VIDEO)
    val recent = maxOf(photo?.capturedAt ?: 0L, video?.capturedAt ?: 0L)

    private fun latest(kind: MediaKind) = items.asSequence()
        .filter { it.kind == kind }.maxByOrNull { it.capturedAt }
}

/** The list and the opened folder share the same filtered, permission-checked rows. */
internal class FileFolderIndex private constructor(
    private val available: Set<FileFolderKey>,
    private val folders: Map<FileFolderKey, FileFolder>,
) {
    fun contains(key: FileFolderKey) = key in available

    fun items(key: FileFolderKey): List<MediaItem> = folders[key]?.items.orEmpty()

    fun ordered(order: FileFolderOrder): List<FileFolder> {
        val name = compareBy<FileFolder, String>(String.CASE_INSENSITIVE_ORDER) { it.key.title }
            .thenBy { it.key.path }.thenBy { it.key.volume }
        val comparator = when (order) {
            FileFolderOrder.RECENT -> compareByDescending<FileFolder> { it.recent }.then(name)
            FileFolderOrder.NAME -> name
            FileFolderOrder.SIZE -> compareByDescending<FileFolder> { it.bytes }.then(name)
            FileFolderOrder.COUNT -> compareByDescending<FileFolder> { it.items.size }.then(name)
        }
        return folders.values.sortedWith(comparator)
    }

    companion object {
        private fun key(item: MediaItem) = FileFolderKey(item.volume, item.relativePath.trim('/'))

        fun build(
            current: List<MediaItem>, filtered: List<MediaItem>, protectedFolders: Set<String>,
        ): FileFolderIndex {
            val available = hashSetOf<FileFolderKey>()
            val verified = current.asSequence().filterNot { it.isTrashed }
                .onEach { available.add(key(it)) }.associateBy { it.uri }
            val protectedPaths = protectedFolders.toList()
            val rows = filtered.asSequence().mapNotNull { shown ->
                // A refresh or a narrower photo grant must never reuse an old URI or preview.
                val item = verified[shown.uri]?.takeIf { it == shown } ?: return@mapNotNull null
                if (!item.isProtected && protectedPaths.isNotEmpty() &&
                    MediaCachePolicy.isProtected(item.uri, item.relativePath, emptySet(), protectedPaths)
                ) item.copy(isProtected = true) else item
            }.distinctBy { it.uri }.groupBy { key(it) }
            return FileFolderIndex(available, rows.mapValues { (key, items) -> FileFolder(key, items) })
        }
    }
}
