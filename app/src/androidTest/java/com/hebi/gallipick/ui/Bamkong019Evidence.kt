package com.hebi.gallipick.ui

import android.content.ContentUris
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.*
import java.io.File

// Remote emulator only. The input catalog and review records are synthetic.
// Production composables render every scene. No account, payment, trash or backup requests.
internal fun capture019(compose: AndroidComposeTestRule<*, ComponentActivity>) {
    capture019Scenes(compose, compose.activity, File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir"))), false)
}

internal fun capture019Scenes(compose: ComposeTestRule, host: ComponentActivity, root: File, focused: Boolean) {
    val ins = InstrumentationRegistry.getInstrumentation()
    check(root.isDirectory || root.mkdirs())
    val now = System.currentTimeMillis()
    val photos = (1..20).map { n ->
        val folder = when (n) {
            in 1..6 -> "DCIM/Camera/"
            in 7..15 -> "Pictures/Screenshots/"
            16 -> "DCIM/Camera/Trip/"
            else -> "Pictures/Travel/"
        }
        val bytes = Stage7aFixtureMedia.sceneJpeg(if (n >= 19) 1 else n)
        val shot = Stage7aFixtureMedia.insert(host, "GP019_$n.jpg", "image/jpeg", bytes, now - n * 1000L, folder)
        MediaItem(shot.uri.toString(), ContentUris.parseId(shot.uri), MediaStore.VOLUME_EXTERNAL_PRIMARY,
            shot.name, MediaKind.PHOTO, "image/jpeg", folder, bytes.size.toLong(), 1200, 900, 0L, now, now, now, volumeVersion = "qa019-v1")
    }
    val clip = ins.context.assets.open("store-coast-preview.mp4").use { it.readBytes() }
    val movie = Stage7aFixtureMedia.insert(host, "GP019_coast.mp4", "video/mp4", clip, now, "Movies/")
    val video = MediaItem(movie.uri.toString(), ContentUris.parseId(movie.uri), MediaStore.VOLUME_EXTERNAL_PRIMARY,
        movie.name, MediaKind.VIDEO, "video/mp4", "Movies/", clip.size.toLong(), 1280, 720, 4000L, now, now, now, volumeVersion = "qa019-v1")
    val groups = photos.take(12).chunked(4).mapIndexed { i, part ->
        SimilarPhotoGroup("similar:qa-$i", part.map { SimilarPhoto(it, "0000000000000000") })
    }
    val decisions = groups.flatMapIndexed { index, group ->
        group.photos.mapIndexed { i, entry ->
            val item = entry.item
            val choice = when {
                index == 2 && i > 0 -> PhotoReviewDecision.CANDIDATE
                index != 2 && i > 0 -> PhotoReviewDecision.DEFER
                else -> PhotoReviewDecision.KEEP
            }
            PhotoReviewEntry(group.id, item.uri, item.fingerprint, item.volumeVersion, choice, now - 86400000L)
        }
    }
    val base = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = photos, filtered = photos,
        totalStorageBytes = 128_000_000_000L, freeStorageBytes = 38_000_000_000L, similarGroups = groups,
        photoAnalysis = AppUiState().photoAnalysis.copy(phase = PhotoAnalysisPhase.COMPLETE))
    val movieState = base.copy(items = listOf(video), filtered = listOf(video), similarGroups = emptyList(),
        freeStorageBytes = 5_200_000_000L, access = MediaAccess.PARTIAL)
    val docs = photos.subList(6, 15).mapIndexed { n, file -> file.copy(isProtected = n == 8) }
    val docState = base.copy(items = docs, filtered = docs, similarGroups = emptyList(), ocrEntryCount = docs.size,
        ocrScan = OcrScanState(OcrPhase.COMPLETE, completed = 9, total = 9))
    val source = sampleOcrSource(docs.map {
        PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion, "승인번호 123", OcrResultStatus.SUCCESS)
    })
    var fileState by mutableStateOf(base.copy(fileFolderView = true))
    val actions = FilesScreenActions(
        setFilter = { filter -> fileState = fileState.copy(filter = filter, filtered = MediaQuery.apply(photos, filter)) },
        selectAll = { items -> fileState = fileState.copy(selected = items.map { it.uri }.toSet()) },
        toggleSelection = {}, clearSelection = { fileState = fileState.copy(selected = emptySet()) },
        savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {}, ocrSource = source,
        setFileFolderView = { fileState = fileState.copy(fileFolderView = it) }, setFolderProtection = { _, _ -> },
    )
    var scene by mutableStateOf("01a-welcome")
    val copies = listOf(photos[0], photos[18].copy(relativePath = "Download/"), photos[19].copy(relativePath = "Pictures/Chat/"))
    val mirror = DuplicateGroup("019-copies", copies)
    val roles = DuplicateRoles(copies.first(), null, copies.take(1), copies.drop(1), emptySet())
    val cart = GalleryCart()
    val collected = mutableListOf<ReviewUpdate>()
    val page: @Composable () -> Unit = {
        key(scene) {
            val dark = scene.startsWith("09")
            SideEffect {
                WindowCompat.getInsetsController(host.window, host.window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val density = LocalDensity.current
            val big = scene.endsWith("large")
            CompositionLocalProvider(LocalDensity provides (if (big) Density(density.density, 1.6f) else density)) {
                GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                    Surface(Modifier.fillMaxSize(), color = AppBackground) {
                        AppViewport {
                            val home = scene.startsWith("01") || scene.startsWith("03a") || scene.startsWith("09a")
                            val files = scene.startsWith("10") || scene.startsWith("06b")
                            val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
                            Column(Modifier.fillMaxSize()) {
                                if (home) GalliAppHeader(false, scene.endsWith("private"), if (scene.startsWith("01a")) null else ({}))
                                Box(Modifier.fillMaxWidth().weight(1f)) {
                                    when {
                                        home -> {
                                            val state = when {
                                                scene.startsWith("01a") -> AppUiState()
                                                scene.startsWith("03a") -> movieState
                                                scene.startsWith("09a") -> base.copy(reviewEntries = decisions, homePreviewHidden = scene.endsWith("private"))
                                                else -> base
                                            }
                                            HomeScreen(state, {}, {}, {}, {}, {}, openHistory = {}, openTrash = {},
                                                onFolders = {}, onSettings = {})
                                        }
                                        scene.startsWith("02a") -> SimilarPhotoCompareScreen(
                                            groups.first(), 1, 3, emptySet(), emptySet(), {}, {}, {}, {},
                                            entries = decisions.take(1), onApplyReview = { _, _, _ -> }, nextLabel = "저장하고 다음 묶음")
                                        scene.startsWith("02b") -> PicksScreen(PickSummary(photos.take(3), photos.subList(7,12),4,1),
                                            {}, {}, {}, {}, {})
                                        scene.startsWith("03b") -> LargeVideoReviewScreen(movieState, {}, {}, {}, cart = cart)
                                        scene.startsWith("04b") -> DuplicateLocationDialog(mirror, roles, copies.drop(1).map { it.uri }.toSet(),
                                            true, {}, {}, { _, _ -> }, {}, {})
                                        scene.startsWith("05a") -> SwipeCleanupScreen(if (scene.endsWith("repeat")) photos.take(3) else photos,
                                            {}, {}, {}, {}, {}, onApply = { changes, _ -> collected.addAll(changes) })
                                        scene.startsWith("05b") -> {
                                            val navigation = rememberReviewInboxNavigation()
                                            LaunchedEffect(Unit) { navigation.reset(ReviewFilter.DEFERRED) }
                                            PhotoReviewInboxScreen(groups, decisions, emptySet(), {}, {}, { _, _, _ -> },
                                                { _, _ -> }, {}, {}, navigation, onResume = { _, _ -> })
                                        }
                                        scene.startsWith("06a") -> {
                                            val ocr = rememberPhotoOcrSearch(source, docs, MediaFilter(), docState.ocrScan.phase, "")
                                            SmartClassificationResults(docState, storageOverview(docState), source, cart, { docState },
                                                {}, {}, onFindAll = { _, _ -> }, back = {}, cart = {}) {
                                                PhotoOcrIndexPanel(docState, ocr.summary, {}, {}, {}, {})
                                            }
                                        }
                                        scene.startsWith("06b") -> FilesScreenContent(docState, false, {}, {}, {}, actions,
                                            showSearch = true, openFilesDirectly = true, startCategory = SmartCategory.PAYMENT,
                                            categoryFilter = MediaFilter(kind = MediaKind.PHOTO, query = SmartCategory.PAYMENT.label))
                                        scene.startsWith("09b") -> PicksScreen(PickSummary(photos.take(6), emptyList(), 0, 0),
                                            {}, {}, {}, {}, null, title = MemoryCollection.MONTH.label + " 6장")
                                        scene.startsWith("07a") -> TrashReviewDialog(copies.drop(1), copies.take(1), false, 0, {}, {}, onRemove = {})
                                        scene.startsWith("07b") -> CleanupResultDialog(
                                            CleanupOperationResult.verified(TrashOutcome(2, 0, 0, 8388608L), false, 2, 8388608L)
                                                .copy(internalFreeAfter = 5583457485L, historyId = "qa019-history"),
                                            {}, {}, {}, onOpenHistory = {})
                                        files -> FilesScreenContent(fileState, false, {}, {}, {}, actions, cloudFiles = CloudFilesUiState(enabled = true))
                                        else -> Unit
                                    }
                                }
                                if (home || files || scene.startsWith("06a")) AppBottomNavigation(if (home) Destination.HOME else if (files) Destination.FILES else Destination.CLEANUP, {}, visibleDestinations(true), compact)
                            }
                        }
                    }
                }
            }
        }
    }
    ins.runOnMainSync { host.setContent { page() } }
    fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(if (name.startsWith("06") || name.startsWith("03")) 4500 else 1600)
        compose.waitForIdle()
        val bitmap = checkNotNull(ins.uiAutomation.takeScreenshot())
        try {
            File(root, "QA019-$name.png").outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
    fun go(name: String) {
        compose.runOnIdle { scene = name }
        shot(name)
    }
    fun tap(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()
    if (focused) {
        // The virtual Compose frame clock, not the host's wall clock, drives the
        // scene decoder delay and OCR search debounce. Observe each terminal state.
        fun ready(name: String, visible: () -> Boolean) {
            compose.runOnIdle { scene = name }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(800L)
            compose.waitUntil(30_000) { visible() }
            compose.mainClock.advanceTimeBy(500L)
            shot(name)
        }
        fun has(label: String) = compose.onAllNodesWithText(label, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        ready("03b-decoded") {
            has("시작") || has("장면을 불러오지 못했어요")
        }
        ready("06b-results") { has("전체 9개") }
        compose.onNodeWithText("전체 9개 · 보호·즐겨찾기 1개는 정리에서 제외").assertExists()
        ready("03a-loaded") {
            compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        go("02a-side")
        compose.onNodeWithText("위아래").performScrollTo().performClick()
        shot("02a-vertical")
        go("05a-deck")
        repeat(6) { tap(if (it % 2 == 0) "남김" else "보류") }
        shot("05a-seven")
        go("05b-filter")
        return
    }
    shot(scene)
    listOf("01b-pairs", "01b-large", "02a-compare", "02a-large", "02b-picks",
        "03a-tight", "03b-scenes", "04b-copies", "05a-large", "05a-swipe", "05b-deferred",
        "06b-search", "09a-resume", "09a-private", "09b-month", "10-large", "10-folders").forEach { go(it) }
    compose.onNodeWithContentDescription("내부 저장공간 · DCIM/Camera 열기").performClick()
    shot("10-inside")
    compose.onNodeWithText("폴더 보호").performClick()
    shot("10-protection")
    compose.onNodeWithText("취소").performClick()
    go("06a-categories")
    compose.onNodeWithText("영수증").performScrollTo().performClick()
    shot("06a-counts")
    go("05a-repeat")
    tap("보류")
    tap("보류")
    tap("남김")
    shot("05a-finished")
    tap("보류한 파일 다시 보기")
    shot("05a-reopened")
    tap("검토함에 반영")
    shot("05a-prompt")
    compose.onNodeWithText("저장하고 마치기").performClick()
    compose.runOnIdle {
        check(collected.size == 3)
        check(collected.count { PhotoReviewDecision.DEFER in it.choices.values } == 2)
    }
}
