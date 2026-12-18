package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.GalleryEntry
import com.hebi.gallipick.data.cloud.GalleryEntryKey
import com.hebi.gallipick.data.cloud.GalleryFileQuery
import com.hebi.gallipick.data.cloud.GallerySource
import com.hebi.gallipick.data.cloud.GallerySourceFilter
import com.hebi.gallipick.domain.DateField
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SortField
import kotlinx.coroutines.flow.first

internal fun galleryItemKey(entry: GalleryEntry): String = when (val key = entry.key) {
    is GalleryEntryKey.Device -> "device:" + key.uri
    is GalleryEntryKey.Cloud -> "cloud:" + key.accountUid + ":" + key.uploadId
}

@Composable
internal fun UnifiedFilesList(
    entries: List<GalleryEntry>,
    filter: MediaFilter,
    source: GallerySourceFilter,
    gridView: Boolean,
    wide: Boolean,
    availableWidth: Dp,
    gridState: LazyGridState,
    selected: Set<String>,
    selectionMode: Boolean,
    toggleDevice: (String) -> Unit,
    openEntry: (GalleryEntry) -> Unit,
    backup: CloudBackup? = null,
    accountUid: String? = null,
    autoLoadThumbnails: Boolean = true,
    modifier: Modifier = Modifier,
    gridColumns: Int? = null,
    dragSelectionSession: Any?,
    addSelected: (List<MediaItem>) -> Unit,
    hasMore: Boolean = false,
    loadNextPage: () -> Unit = {},
    sectionSelection: FileSectionSelection? = null,
    fullSections: List<FileSection<GalleryEntry>> = emptyList(),
) {
    val groups = remember(entries, filter) { FileSections.unified(entries, filter) }
    val dateField = FileSections.dateField(filter)
    val listState = rememberLazyListState()
    val pageEndKey = if (hasMore) "pagination:after:${entries.size}" else null
    val onLoadNextPage = rememberUpdatedState(loadNextPage)
    LaunchedEffect(gridView, pageEndKey) {
        if (pageEndKey != null) {
            snapshotFlow {
                if (gridView) gridState.layoutInfo.visibleItemsInfo.any { it.key == pageEndKey }
                else listState.layoutInfo.visibleItemsInfo.any { it.key == pageEndKey }
            }.first { it }
            onLoadNextPage.value()
        }
    }
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val tabletGrid = wide && availableWidth >= 720.dp
    val dragItems = remember(entries, source) {
        if (source == GallerySourceFilter.CLOUD) emptyMap()
        else buildMap { entries.forEach { entry -> entry.device?.let { put(galleryItemKey(entry), it) } } }
    }
    val selection = sectionSelection.takeIf { selectionMode && source != GallerySourceFilter.CLOUD }
    // Paging takes a prefix of the grouped catalog. Only its last group can be truncated.
    val lastSection = if (selection != null && hasMore) fullSections.getOrNull(groups.lastIndex) else null
    val sectionHeader: @Composable (FileSection<GalleryEntry>) -> Unit = { group ->
        val section = lastSection?.takeIf { it.title == group.title } ?: group
        FileSectionHeader(section, dateField, selection, GalleryEntry::device)
    }

    if (gridView) {
        LazyVerticalGrid(
            columns = fileGridCells(gridColumns, availableWidth, fontScale, tabletGrid),
            state = gridState,
            modifier = modifier.fileDragSelection(gridState, dragSelectionSession, dragItems, selected, addSelected)
                .semantics { contentDescription = "기기와 클라우드 미디어 파일 목록" },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
        ) {
            if (groups.isNotEmpty()) {
                groups.forEach { group ->
                    item(key = "section:${group.title}", span = { GridItemSpan(maxLineSpan) }) {
                        sectionHeader(group)
                    }
                    items(group.items, key = ::galleryItemKey) { item ->
                        UnifiedMediaTile(item, source, selected, selectionMode, toggleDevice, openEntry, false, tabletGrid,
                            filter, dateField, backup, accountUid, autoLoadThumbnails)
                    }
                }
            } else {
                items(entries, key = ::galleryItemKey) { item ->
                    UnifiedMediaTile(item, source, selected, selectionMode, toggleDevice, openEntry, false, tabletGrid,
                        filter, dateField, backup, accountUid, autoLoadThumbnails)
                }
            }
            if (pageEndKey != null) {
                item(key = pageEndKey, span = { GridItemSpan(maxLineSpan) }) {
                    Spacer(Modifier.height(1.dp))
                }
            }
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier.fileDragSelection(listState, dragSelectionSession, dragItems, selected, addSelected)
                .semantics { contentDescription = "기기와 클라우드 미디어 파일 목록" },
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
        ) {
            if (groups.isNotEmpty()) {
                groups.forEach { group ->
                    item(key = "section:${group.title}") {
                        sectionHeader(group)
                    }
                    listItems(group.items, key = ::galleryItemKey) { item ->
                        UnifiedMediaTile(item, source, selected, selectionMode, toggleDevice, openEntry, true, false,
                            filter, dateField, backup, accountUid, autoLoadThumbnails)
                    }
                }
            } else {
                listItems(entries, key = ::galleryItemKey) { item ->
                    UnifiedMediaTile(item, source, selected, selectionMode, toggleDevice, openEntry, true, false,
                        filter, dateField, backup, accountUid, autoLoadThumbnails)
                }
            }
            if (pageEndKey != null) {
                item(key = pageEndKey) { Spacer(Modifier.height(1.dp)) }
            }
        }
    }
}

@Composable
private fun UnifiedMediaTile(
    entry: GalleryEntry,
    sourceFilter: GallerySourceFilter,
    selected: Set<String>,
    selectionMode: Boolean,
    toggleDevice: (String) -> Unit,
    openEntry: (GalleryEntry) -> Unit,
    listView: Boolean,
    tabletGrid: Boolean,
    filter: MediaFilter,
    dateField: DateField,
    backup: CloudBackup?,
    accountUid: String?,
    autoLoadThumbnails: Boolean,
) {
    val showGridName = filter.query.isNotBlank()
    val local = entry.device
    if (local != null) {
        MediaTile(
            item = if (entry.useCloudMetadata) local.copy(displayName = entry.displayName) else local,
            selected = local.uri in selected && sourceFilter != GallerySourceFilter.CLOUD,
            toggle = { toggleDevice(local.uri) },
            onOpen = { openEntry(entry) },
            sortField = filter.sortField,
            listView = listView,
            dateMs = GalleryFileQuery.dateOf(entry, dateField) ?: 0L,
            tabletGrid = tabletGrid,
            showGridName = showGridName,
            hasCloudOriginal = entry.source == GallerySource.BOTH,
            allowSelection = sourceFilter != GallerySourceFilter.CLOUD,
            selectionMode = selectionMode,
        )
    } else {
        val original = checkNotNull(entry.cloud)
        CloudOnlyTile(original, listView, tabletGrid, showGridName, filter.sortField == SortField.SIZE,
            backup, accountUid, autoLoadThumbnails) {
            openEntry(entry)
        }
    }
}

@Composable
private fun CloudOnlyTile(
    original: CloudOriginal, listView: Boolean, tabletGrid: Boolean, showGridName: Boolean, showSize: Boolean,
    backup: CloudBackup?, accountUid: String?, autoLoadThumbnails: Boolean, open: () -> Unit,
) {
    val mediaType = when {
        original.mimeType.startsWith("video/") -> "동영상"
        original.mimeType.startsWith("image/") -> "사진"
        else -> "파일"
    }
    val duration = original.durationMs?.takeIf { original.mimeType.startsWith("video/") && it > 0 }
    if (listView) {
        Row(
            Modifier.fillMaxWidth().galliCardSurface().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CloudThumbnail(original, Modifier.size(76.dp), backup, accountUid, autoLoadThumbnails, open)
            Column(
                Modifier.weight(1f).plainClick(action = open).heightIn(min = GalliUiMetrics.touchTarget),
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Text(original.displayName, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(bytesLabel(original.sizeBytes),
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                if (duration != null) {
                    Text(durationLabel(duration), style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    } else {
        Column(
            Modifier.fillMaxWidth().plainClick(action = open).semantics {
                if (!showGridName) contentDescription = original.displayName
                stateDescription = mediaType
            },
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                CloudThumbnail(original, Modifier.fillMaxSize(), backup, accountUid, autoLoadThumbnails)
                FileGridMetadata(original.sizeBytes.takeIf { showSize }, duration)
            }
            if (showGridName) {
                Text(original.displayName, style = if (tabletGrid) MaterialTheme.typography.bodySmall
                    else MaterialTheme.typography.labelSmall, maxLines = if (tabletGrid) 2 else 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CloudThumbnail(
    original: CloudOriginal, modifier: Modifier,
    backup: CloudBackup?, accountUid: String?, autoLoadThumbnails: Boolean, open: (() -> Unit)? = null,
) {
    Box(modifier) {
        when {
            original.mimeType.startsWith("image/") ->
                CloudPhotoThumbnail(original, accountUid, backup, Modifier.fillMaxSize(), open,
                    autoLoad = autoLoadThumbnails)
            original.mimeType.startsWith("video/") ->
                CloudVideoThumbnail(original, accountUid, backup, Modifier.fillMaxSize(), open,
                    autoLoad = autoLoadThumbnails)
            else -> Box(Modifier.fillMaxSize().background(Panel)
                .then(if (open != null) Modifier.plainClick(action = open) else Modifier)
                .semantics { contentDescription = "클라우드 파일: ${original.displayName}" }) {
                GalliIcon(Icons.Outlined.InsertDriveFile, null, Modifier.align(Alignment.Center).size(32.dp), tint = Muted)
            }
        }
        CloudFileBadge(Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
}

@Composable
internal fun CloudFileBadge(modifier: Modifier = Modifier) {
    Box(modifier.size(24.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
        GalliIcon(Icons.Filled.Cloud, "클라우드에 보관됨", Modifier.size(14.dp), tint = Color.Black)
    }
}
