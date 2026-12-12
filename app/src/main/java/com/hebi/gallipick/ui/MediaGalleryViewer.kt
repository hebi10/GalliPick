package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.GalleryEntry
import com.hebi.gallipick.data.cloud.GalleryEntryKey
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun MediaGalleryViewer(
    entries: List<GalleryEntry>,
    selectedKey: GalleryEntryKey,
    backup: CloudBackup?,
    accountUid: String?,
    onDismiss: () -> Unit,
    onShowDetails: (GalleryEntry) -> Unit,
    offline: Boolean = false,
    autoLoadCloudThumbnails: Boolean = true,
    preloadCloudOriginals: Boolean = false,
    mediaActive: Boolean = true,
    onCurrentEntryChange: (GalleryEntry) -> Unit = {},
) {
    val visibleEntries = remember(entries, accountUid) {
        entries.filter { entry ->
            when (val entryKey = entry.key) {
                is GalleryEntryKey.Device -> entry.device != null
                is GalleryEntryKey.Cloud -> entryKey.accountUid == accountUid && entry.cloud != null
            }
        }
    }
    val initialPage = remember(visibleEntries, selectedKey) { visibleEntries.indexOfFirst { it.key == selectedKey } }
    if (initialPage < 0) {
        LaunchedEffect(selectedKey, accountUid) { onDismiss() }
        return
    }
    BackHandler(enabled = mediaActive, onBack = onDismiss)
    key(accountUid) {
        val pager = rememberPagerState(initialPage = initialPage) { visibleEntries.size }
        val currentPage = pager.settledPage.coerceIn(visibleEntries.indices)
        val thumbnailStrip = rememberLazyListState(initialFirstVisibleItemIndex = initialPage)
        val scope = rememberCoroutineScope()
        val activeEntry = visibleEntries[currentPage]
        val loadCloudThumbnails = autoLoadCloudThumbnails && !offline
        val regularBackup = backup?.takeUnless { it.isPrivateVault }
        val canSwitchSource = activeEntry.device != null && activeEntry.cloud != null &&
            accountUid != null && regularBackup != null
        var showCloudOriginal by remember(activeEntry.key, canSwitchSource) { mutableStateOf(false) }
        LaunchedEffect(activeEntry) { onCurrentEntryChange(activeEntry) }
        LaunchedEffect(currentPage) {
            val layout = thumbnailStrip.layoutInfo
            val selectedThumb = layout.visibleItemsInfo.firstOrNull { it.index == currentPage }
            if (selectedThumb == null || selectedThumb.offset < layout.viewportStartOffset ||
                selectedThumb.offset + selectedThumb.size > layout.viewportEndOffset
            ) {
                thumbnailStrip.scrollToItem(currentPage)
            }
        }

        GalliPickTheme(AppThemeMode.DARK) {
            Surface(Modifier.fillMaxSize(), color = AppBackground) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.headerHeight).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconAction("뒤로", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onDismiss)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (visibleEntries.size > 1) {
                                Text("${currentPage + 1} / ${visibleEntries.size}",
                                    style = MaterialTheme.typography.labelMedium, color = Muted)
                            }
                        }
                        TextAction("세부정보", { onShowDetails(activeEntry) })
                    }
                    if (canSwitchSource) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                when {
                                    !showCloudOriginal -> "기기에서 보는 중"
                                    offline -> "클라우드 · 오프라인"
                                    else -> "클라우드 원본 선택됨"
                                },
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                            TextAction(
                                if (showCloudOriginal) "기기 원본 열기" else "클라우드 원본 열기",
                                { showCloudOriginal = !showCloudOriginal },
                            )
                        }
                    }
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("media-gallery-pager"),
                        beyondViewportPageCount = 1,
                        key = { galleryItemKey(visibleEntries[it]) },
                    ) { index ->
                        val entry = visibleEntries[index]
                        val selected = index == currentPage
                        val preload = abs(index - currentPage) == 1 &&
                            (entry.device != null || (preloadCloudOriginals && !offline))
                        val showPreview = (selected || preload) && (mediaActive || entry.kind != MediaKind.VIDEO)
                        val page = if (selected) Modifier else Modifier.clearAndSetSemantics {}
                        Box(page.fillMaxSize()) {
                            if (showPreview) {
                                GalleryMediaPage(entry, regularBackup, accountUid,
                                    selected && showCloudOriginal, offline, active = selected)
                            } else {
                                GalleryMediaThumbnail(entry, regularBackup, accountUid, loadCloudThumbnails,
                                    Modifier.fillMaxSize(), ContentScale.Fit)
                            }
                        }
                    }
                    LazyRow(
                        state = thumbnailStrip,
                        modifier = Modifier.fillMaxWidth().testTag("media-gallery-thumbnails"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(visibleEntries, key = { _, entry -> galleryItemKey(entry) }) { index, entry ->
                            val selected = index == currentPage
                            val shape = RoundedCornerShape(5.dp)
                            Box(
                                Modifier.size(width = 60.dp, height = GalliUiMetrics.touchTarget)
                                    .clip(shape)
                                    .selectable(selected, role = Role.RadioButton, onClick = {
                                        scope.launch { pager.animateScrollToPage(index) }
                                    })
                                    .semantics { contentDescription = "축소판: ${entry.displayName}" },
                            ) {
                                GalleryMediaThumbnail(entry, regularBackup, accountUid, loadCloudThumbnails,
                                    Modifier.fillMaxSize(), ContentScale.Crop)
                                if (selected) Box(Modifier.fillMaxSize().border(2.dp, Primary, shape))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryMediaPage(
    entry: GalleryEntry,
    backup: CloudBackup?,
    accountUid: String?,
    showCloudOriginal: Boolean,
    offline: Boolean,
    active: Boolean,
) {
    val local = entry.device.takeUnless { showCloudOriginal }
    val cloud = entry.cloud
    val page = Modifier.fillMaxSize()
    if (local != null) {
        if (entry.kind == MediaKind.VIDEO) VideoPreview(local, page, inPager = true, active = active)
        else PhotoPreview(local, page, compact = true, pagingGestures = true)
    } else if (cloud != null && accountUid != null && backup != null) {
        if (entry.kind == MediaKind.VIDEO) {
            CloudVideoViewerContent(accountUid, cloud, backup, page, offline, inPager = true, active = active)
        }
        else CloudPhotoViewerContent(accountUid, cloud, backup, page, offline, compact = true, pagingGestures = true)
    } else {
        Box(page.padding(24.dp), contentAlignment = Alignment.Center) {
            Text(if (offline) "인터넷에 연결하면 클라우드 원본을 열 수 있습니다."
                else "지금은 클라우드 원본을 열 수 없습니다.", color = Muted)
        }
    }
}

@Composable
private fun GalleryMediaThumbnail(
    entry: GalleryEntry,
    backup: CloudBackup?,
    accountUid: String?,
    autoLoad: Boolean,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    val local = entry.device
    if (local != null) {
        Box(modifier.background(Panel)) {
            MediaThumbnail(local, Modifier.fillMaxSize(), contentScale, contentDescription = null)
            if (entry.kind == MediaKind.VIDEO) {
                GalliIcon(Icons.Outlined.PlayArrow, null, Modifier.align(Alignment.BottomStart).padding(3.dp)
                    .background(Panel, RoundedCornerShape(3.dp)).size(16.dp))
            }
        }
    } else {
        val original = checkNotNull(entry.cloud)
        if (entry.kind == MediaKind.VIDEO) {
            CloudVideoThumbnail(original, accountUid, backup, modifier, autoLoad = autoLoad, contentScale = contentScale)
        } else {
            CloudPhotoThumbnail(original, accountUid, backup, modifier, autoLoad = autoLoad, contentScale = contentScale)
        }
    }
}
