package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.hebi.gallipick.data.MediaCachePolicy

internal enum class GalleryTool(val label: String) {
    SWIPE("한 장씩 넘기기"), CART("이번에 담은 파일"), RULES("정리 제외 규칙"),
    CLASSIFY("생활 자료 분류"),
    COMPRESS("사진·동영상 압축"),
    RELATED("유사 영상·편집 사진"),
    REPORT("용량 변화 리포트"),
    BACKUP("외부 원본 백업"),
}

internal const val LARGE_VIDEO_BYTES = 500L * 1024 * 1024

private const val DAILY_PHOTOS = 20

/** The same ordered deck drives both today's count and the first swipe. Eligible files have
 * already passed keeper, protection, favourite and version checks in storageOverview. */
internal fun StorageOverview.swipePool(): List<MediaItem> = eligible.asSequence()
    .filter { it.kind == MediaKind.PHOTO }
    .sortedByDescending { it.capturedAt }
    // A cart can hide at most MAX_SELECTION_SIZE entries, so Home need not retain a whole gallery.
    .take(DAILY_PHOTOS + SelectionPolicy.MAX_SELECTION_SIZE)
    .toList()

internal fun List<MediaItem>.swipeDeck(excluded: Set<String>): List<MediaItem> =
    asSequence().filterNot { it.uri in excluded }.take(DAILY_PHOTOS).toList()

internal fun StorageOverview.swipePhotos(excluded: Set<String>) = swipePool().swipeDeck(excluded)

internal fun retainedCart(previous: List<MediaItem>, current: List<MediaItem>): List<MediaItem> {
    if (previous.isEmpty()) return emptyList()
    val index = current.associateBy { it.uri }
    return SelectionPolicy.candidates(previous.mapNotNull { old ->
        index[old.uri]?.takeIf { MediaCachePolicy.sameVersion(old, it) }
    })
}

internal fun cartWithAdditions(current: List<MediaItem>, additions: List<MediaItem>): List<MediaItem> =
    SelectionPolicy.candidates(current + additions)

/** Deliberately session-only. Reopening the app cannot recreate an old move request. */
internal class GalleryCart {
    var files by mutableStateOf(emptyList<MediaItem>())
        private set

    private val manual = hashSetOf<String>()
    private val reviewSources = mutableMapOf<String, MutableSet<String>>()

    fun add(items: List<MediaItem>): Int {
        val before = files.size
        files = cartWithAdditions(files, items)
        val accepted = files.mapTo(hashSetOf()) { it.uri }
        items.filter { it.uri in accepted }.mapTo(manual) { it.uri }
        return files.size - before
    }

    fun retaining(replaced: Set<String>, held: Set<String>): List<MediaItem> = files.filter { file ->
        file.uri !in held && (file.uri in manual || reviewSources[file.uri]?.any { it !in replaced } == true)
    }

    fun replaceReview(replaced: Set<String>, held: Set<String>, updates: List<ReviewUpdate>, additions: List<MediaItem>) {
        val survivors = retaining(replaced, held)
        reviewSources.values.forEach { it.removeAll(replaced) }
        val accepted = additions.mapTo(hashSetOf()) { it.uri }
        updates.forEach { update ->
            update.include.filter { it in accepted && it !in held }.forEach { uri ->
                reviewSources.getOrPut(uri) { hashSetOf() }.add(update.group.id)
            }
        }
        publish(cartWithAdditions(survivors, additions.filterNot { it.uri in held }))
    }

    private fun publish(current: List<MediaItem>) {
        val uris = current.mapTo(hashSetOf()) { it.uri }
        manual.retainAll(uris)
        reviewSources.keys.retainAll(uris)
        files = current
    }

    fun remove(file: MediaItem) = publish(files.filterNot { it.uri == file.uri })
    fun reconcile(current: List<MediaItem>) = publish(retainedCart(files, current))
}

@Composable
internal fun GalleryToolMenuItem(tool: GalleryTool, open: (GalleryTool) -> Unit, cartCount: Int = 0) {
    val (icon, subtitle) = when (tool) {
        GalleryTool.CART -> {
            ActionButton("${tool.label} ${cartCount}개", { open(tool) }, icon = Icons.Outlined.ShoppingCart)
            return
        }
        GalleryTool.SWIPE -> Icons.Outlined.Swipe to "최대 20장을 보고 남김·보류·후보를 골라요."
        GalleryTool.RULES -> Icons.Outlined.Shield to "폴더, 기간, 파일명 등으로 보호할 파일을 정합니다."
        GalleryTool.CLASSIFY -> Icons.Outlined.Category to "메신저 사진, 영수증, 쿠폰 등을 모아 봅니다."
        GalleryTool.RELATED -> Icons.Outlined.VideoLibrary to "비슷한 영상과 편집 전후 사진을 비교합니다."
        GalleryTool.REPORT -> Icons.Outlined.ShowChart to "날짜별로 저장공간이 얼마나 달라졌는지 봅니다."
        GalleryTool.COMPRESS -> Icons.Outlined.Compress to "원본과 용량을 줄인 사본을 비교합니다."
        GalleryTool.BACKUP -> Icons.Outlined.Backup to "USB, 폴더, NAS 또는 PC에 원본을 복사합니다."
    }
    CleanupMenuRow(tool.label, subtitle, icon) { open(tool) }
}

@Composable
internal fun ToolHeader(label: String, back: () -> Unit, backLabel: String = "정리로 돌아가기") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(backLabel, Icons.AutoMirrored.Outlined.ArrowBack, onClick = back)
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun GalleryToolScreen(
    tool: GalleryTool, state: AppUiState, vm: AppViewModel, back: () -> Unit,
    review: (List<MediaItem>) -> Unit, openMedia: (MediaItem) -> Unit, navigate: (GalleryTool) -> Unit,
    backLabel: String = "정리로 돌아가기",
    recovery: CatalogRecovery = CatalogRecovery(),
    exit: ToolExitGuard,
    onFindAll: ((SmartCategory, MediaFilter) -> Unit)? = null,
) {
    val cart = vm.galleryCart
    if (tool == GalleryTool.RULES) {
        CleanupExclusionScreen(state, back) { vm.clearSelection(); vm.refresh() }
        return
    }
    if (tool != GalleryTool.BACKUP && tool != GalleryTool.COMPRESS && tool != GalleryTool.REPORT &&
        state.catalogAvailability != MediaCatalogAvailability.READY) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            ToolHeader(tool.label, back, backLabel)
            CatalogNotice(state.catalogAvailability, recovery)
        }
        return
    }
    when (tool) {
        GalleryTool.CART -> CartScreen(cart, state, back, review, openMedia, backLabel)
        GalleryTool.RULES -> Unit
        GalleryTool.BACKUP -> OriginalBackupScreen(state, vm, back, openMedia, recovery, backLabel, exit)
        GalleryTool.REPORT -> StorageReportScreen(state, vm, back)
        GalleryTool.COMPRESS -> CompressionScreen(state, vm, back, openMedia, exit, recovery)
        GalleryTool.RELATED, GalleryTool.CLASSIFY, GalleryTool.SWIPE -> {
            val load = rememberOverviewLoad(state)
            val snapshot = load.value
            val showCart = { navigate(GalleryTool.CART) }
            if (snapshot == null) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    ToolHeader(tool.label, back, backLabel)
                    OverviewNotice(load)
                }
            } else when (tool) {
                GalleryTool.RELATED -> RelatedMediaScreen(state, vm, back, openMedia, showCart, snapshot)
                GalleryTool.CLASSIFY -> SmartClassificationScreen(state, vm, back, openMedia, showCart, snapshot, onFindAll = onFindAll)
                else -> {
                    val pick = vm.picking
                    val target = pick.order.getOrNull(pick.position)?.takeIf { it.startsWith("single:") }
                    val initialCart = remember { cart.files.mapTo(hashSetOf()) { it.uri } }
                    val files = remember(snapshot, target, state.reviewEntries) {
                        if (target == null) snapshot.swipePhotos(initialCart)
                        else singleReviewGroups(state.items, state.reviewEntries).firstOrNull { it.id == target }
                            ?.items.orEmpty()
                    }
                    val previous = state.reviewEntries.firstOrNull { it.groupId == target }?.decision
                    key(target) {
                        SwipeCleanupScreen(files, back, {}, {}, showCart, openMedia,
                            SelectionPolicy.MAX_SELECTION_SIZE - cart.files.size,
                            onApply = vm::applyReview, saving = pick.saving, previousDecision = previous,
                            visitId = pick.visit + ":" + target.orEmpty(), protectedFolders = state.protectedFolders)
                    }
                }
            }
        }
    }
}

internal fun reviewableCart(files: List<MediaItem>, overview: StorageOverview, state: AppUiState): List<MediaItem> {
    val notes = PhotoReviewInboxPolicy.valid(state.inboxGroups(), state.reviewEntries, state.protectedFolders)
    val reviewed = actionableReviewUris(notes, state.reviewEntries)
    return retainedCart(files, overview.eligible + state.items.filter { it.uri in reviewed })
}

@Composable
internal fun CartScreen(cart: GalleryCart, state: AppUiState, back: () -> Unit,
     review: (List<MediaItem>) -> Unit, openMedia: (MediaItem) -> Unit, backLabel: String) {
    val load = rememberOverviewLoad(state)
    val overview = load.value
    val files = remember(overview, cart.files, state.items, state.reviewEntries, state.protectedFolders, state.similarGroups, state.burstGroups) {
        if (overview == null) emptyList() else reviewableCart(cart.files, overview, state)
    }
    var preview by remember(files) { mutableStateOf<MediaItem?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("이번에 담은 파일", back, backLabel)
        Text("총 ${cart.files.size}개" + if (overview != null) " · 이동 검토 가능 ${files.size}개" else "",
            style = MaterialTheme.typography.titleSmall)
        Text("이번 실행 동안 모아 둔 파일입니다. 목록에서 빼도 원본은 유지됩니다.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
        if (overview == null) {
            OverviewNotice(load)
            return@Column
        }
        if (cart.files.isEmpty()) Text("파일 탭이나 한 장씩 넘기기에서 파일을 담아 주세요.")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cart.files, key = { it.uri }) { file ->
                val allowed = file in files
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).plainClick { preview = file }, verticalAlignment = Alignment.CenterVertically) {
                        MediaThumbnail(file, Modifier.size(62.dp))
                        Column(Modifier.padding(8.dp)) {
                            Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (allowed) bytesLabel(file.sizeBytes) else "검토 제외", color = Muted)
                        }
                    }
                    TextAction("빼기", { cart.remove(file) })
                }
            }
        }
        if (files.isNotEmpty()) ActionButton("${files.size}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(files))} 이동 검토",
            { review(files) }, Modifier.fillMaxWidth().padding(vertical = 8.dp), filled = true)
    }
    preview?.let { MediaPreviewDialog(it, { preview = null }, openMedia) }
}
