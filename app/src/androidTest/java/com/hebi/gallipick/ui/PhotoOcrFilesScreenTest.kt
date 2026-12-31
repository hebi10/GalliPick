package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal fun sampleOcrSource(rows: List<PhotoOcrEntry>) = PhotoOcrSource(
    flowOf(rows.map { it.metadata() }),
) { uris -> rows.filter { it.uri in uris } }

@RunWith(AndroidJUnit4::class)
class PhotoOcrFilesScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowPanelWrapsOnDeviceHeadingAndKeepsScanControlsReachable() {
        val phase = mutableStateOf(OcrPhase.IDLE)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f, fontScale = 2f)) {
                Surface(Modifier.requiredSize(320.dp, 240.dp).verticalScroll(rememberScrollState())) {
                    PhotoOcrIndexPanel(
                        state = AppUiState(access = MediaAccess.FULL, ocrScan = OcrScanState(phase.value, total = 1)),
                        summary = PhotoOcrSummary(total = 1, indexed = 0, failures = 0),
                        onStart = { phase.value = OcrPhase.RUNNING },
                        onPause = { phase.value = OcrPhase.PAUSED },
                        onResume = { phase.value = OcrPhase.RUNNING },
                        requestAccess = {},
                    )
                }
            }
        } }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("이 기기에서 사진 속 글자 읽기").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount > 1)
        assertFalse(layouts.single().hasVisualOverflow)
        fun tap(label: String) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        }
        tap("사진 글자 분석 시작")
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertEquals(OcrPhase.IDLE, phase.value) }
        tap("사진 글자 분석 시작")
        compose.onNodeWithText("기기에서 읽기").performClick()
        tap("글자 분석 일시정지")
        tap("글자 분석 재개")
        compose.runOnIdle { assertEquals(OcrPhase.PAUSED, phase.value) }
        compose.onNodeWithText("기기에서 계속 읽기").performClick()
        compose.runOnIdle { assertEquals(OcrPhase.RUNNING, phase.value) }
    }

    @Test fun bulkSelectionUsesOnlyEligibleOcrResultsAndClearsOnSearchChanges() {
        val photo = item("travel", "trip.jpg")
        val unrelated = item("receipt", "receipt.jpg")
        val protected = item("passport", "passport.jpg").copy(isProtected = true)
        val source = sampleOcrSource(listOf(
            PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion,
                "서울 여행 숙소 예약", OcrResultStatus.SUCCESS),
            PhotoOcrEntry(unrelated.uri, unrelated.fingerprint, unrelated.volumeVersion,
                "커피 결제", OcrResultStatus.SUCCESS),
            PhotoOcrEntry(protected.uri, protected.fingerprint, protected.volumeVersion,
                "서울 여권 증명", OcrResultStatus.SUCCESS),
        ))
        val current = mutableStateOf(AppUiState(
            access = MediaAccess.FULL, items = listOf(photo, unrelated, protected),
            filtered = listOf(photo, unrelated, protected),
            ocrScan = OcrScanState(OcrPhase.COMPLETE, completed = 3, total = 3),
        ))
        var trashRequests = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.65f)) {
                    Surface(Modifier.requiredSize(400.dp, 850.dp)) {
                        FilesScreenContent(
                            state = current.value, wide = false, trash = { trashRequests++ },
                            open = {}, requestAccess = {},
                            actions = FilesScreenActions(
                                setFilter = { filter ->
                                    current.value = current.value.copy(filter = filter,
                                        filtered = MediaQuery.apply(current.value.items, filter))
                                },
                                selectAll = { results ->
                                    current.value = current.value.copy(selected = results.mapTo(hashSetOf()) { it.uri })
                                },
                                toggleSelection = {},
                                clearSelection = { current.value = current.value.copy(selected = emptySet()) },
                                savePreset = {}, deletePreset = {}, setProtected = { _, _ -> },
                                refresh = {}, ocrSource = source,
                            ),
                            showSearch = true,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("사진 속 글자").performClick()
        val search = compose.onNodeWithContentDescription("사진 속 글자 검색")
        search.performTextInput("서울")
        search.performImeAction()
        awaitPhoto("trip.jpg")
        // Finish the IME transition before switching to the full-screen gallery.
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
        }
        compose.onNodeWithText("글자 분석 완료").assertHasNoClickAction()
        compose.onNodeWithText("사진 다시 분석").assertDoesNotExist()
        compose.onNode(hasContentDescription("trip.jpg") and hasText("인식된 글자: 서울 여행 숙소 예약")).assertExists()
        compose.onNode(hasContentDescription("passport.jpg") and hasText("인식된 글자: 서울 여권 증명")).assertExists()
        compose.onNodeWithContentDescription("receipt.jpg").assertDoesNotExist()

        compose.onNode(hasContentDescription("trip.jpg") and hasText("인식된 글자: 서울 여행 숙소 예약")).performClick()
        compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
        compose.onNodeWithText("세부정보").performClick()
        compose.onNodeWithText("파일 상세").assertIsDisplayed()
        compose.onNodeWithText("서울 여행 숙소 예약").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("닫기").performClick()
        compose.onNodeWithContentDescription("뒤로").performClick()
        search.assertTextContains("서울")

        compose.runOnIdle {
            assertTrue(current.value.selected.isEmpty())
            assertEquals(0, trashRequests)
        }
        compose.onNodeWithText("선택 가능 1개").performClick()
        compose.runOnIdle {
            assertEquals(setOf(photo.uri), current.value.selected)
            assertEquals(0, trashRequests)
        }
        search.performTextReplacement("서울 여행")
        search.assertTextContains("서울 여행")
        awaitPhoto("trip.jpg")
        compose.onNodeWithContentDescription("passport.jpg").assertDoesNotExist()
        compose.runOnIdle { assertTrue(current.value.selected.isEmpty()) }
        compose.onNodeWithText("선택 가능 1개").performClick()
        compose.onNodeWithText("파일명·폴더").performClick()
        compose.runOnIdle { assertTrue(current.value.selected.isEmpty()) }
        compose.onNodeWithContentDescription("receipt.jpg").assertExists()
    }

    @Test fun folderShortcutScopesPhotoTextAndSelectionToDirectFilesOnOneVolume() {
        val local = item("local", "camera.jpg").copy(volume = "external_primary", relativePath = "DCIM/Camera/")
        val otherDrive = item("card", "card.jpg").copy(volume = "AB-CD", relativePath = local.relativePath)
        val nested = item("trip", "nested.jpg").copy(volume = local.volume, relativePath = "DCIM/Camera/Trip/")
        val images = listOf(local, otherDrive, nested)
        val source = sampleOcrSource(images.map {
            PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion, "서울 영수증", OcrResultStatus.SUCCESS)
        })
        val current = mutableStateOf(AppUiState(
            access = MediaAccess.FULL, catalogReady = true, items = images, filtered = images,
            ocrScan = OcrScanState(OcrPhase.COMPLETE, completed = 3, total = 3),
        ))
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.65f)) {
                    Surface(Modifier.requiredSize(400.dp, 850.dp)) {
                        FilesScreenContent(current.value, false, { error("Review was not requested") }, {}, {},
                            FilesScreenActions(
                                setFilter = {}, selectAll = { results ->
                                    current.value = current.value.copy(selected = results.map { it.uri }.toSet())
                                },
                                toggleSelection = {},
                                clearSelection = { current.value = current.value.copy(selected = emptySet()) },
                                savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
                                ocrSource = source,
                                setFileFolderView = { current.value = current.value.copy(fileFolderView = it) },
                            ), showSearch = true,
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("기기 폴더별로 보기").performClick()
        val folder = "내부 저장공간 · DCIM/Camera 열기"
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(folder).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(folder).performClick()
        compose.onNodeWithText("사진 속 글자").performClick()
        compose.onNodeWithContentDescription("사진 속 글자 검색").performTextInput("영수증")
        awaitPhoto(local.displayName)
        compose.onNodeWithContentDescription("폴더 목록으로").assertExists()
        compose.onNodeWithContentDescription(otherDrive.displayName).assertDoesNotExist()
        compose.onNodeWithContentDescription(nested.displayName).assertDoesNotExist()
        compose.onNodeWithContentDescription("선택 가능한 파일 1개 모두 선택").performClick()
        compose.runOnIdle {
            assertFalse("One visit must not change the default files view", current.value.fileFolderView)
            assertEquals(setOf(local.uri), current.value.selected)
        }
        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("조건 초기화").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("폴더 목록으로").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithContentDescription("파일 이름 또는 폴더 검색").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("선택 가능한 파일 1개 모두 선택").assertExists()
        compose.runOnIdle { assertTrue(current.value.selected.isEmpty()) }
    }

    @Test fun partialAccessDoesNotExposeStaleOcrText() {
        val photo = item("sample", "private.jpg")
        val source = sampleOcrSource(listOf(PhotoOcrEntry(photo.uri, photo.fingerprint,
                photo.volumeVersion, "민감한 주소", OcrResultStatus.SUCCESS)))
        val state = AppUiState(
            access = MediaAccess.PARTIAL, catalogReady = true, items = emptyList(), filtered = emptyList(),
        )
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                    Surface(Modifier.requiredSize(400.dp, 720.dp)) {
                        FilesScreenContent(state, false, {}, {}, {}, FilesScreenActions(
                            {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, ocrSource = source), showSearch = true)
                    }
                }
            }
        }
        compose.onNodeWithText("사진 속 글자").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("0장 분석됨", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("사진 속 글자 검색").performTextInput("주소")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("일치하는 사진 속 글자가 없습니다").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("private.jpg").assertDoesNotExist()
    }

    @Test fun photoTextSearchIgnoresVideoFileConditionsAndShowsOnlyMatchingFilterControls() {
        val photo = item("boarding-pass", "pass.jpg")
        val fileFilter = MediaFilter(kind = MediaKind.VIDEO, query = "some-video", mimeType = "video/mp4",
            minDurationMs = 600_000, sortField = SortField.DURATION)
        val source = sampleOcrSource(listOf(PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion,
                "탑승권 서울", OcrResultStatus.SUCCESS)))
        val state = AppUiState(
            access = MediaAccess.FULL, items = listOf(photo), filter = fileFilter,
        )
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Surface(Modifier.requiredSize(400.dp, 760.dp)) {
                    FilesScreenContent(state, false, {}, {}, {}, FilesScreenActions(
                        {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, ocrSource = source), showSearch = true,
                        cloudFiles = CloudFilesUiState(enabled = true))
                }
            }
        } }

        compose.onNodeWithText("사진 속 글자").performClick()
        compose.onNodeWithContentDescription("사진 속 글자 검색").performTextInput("서울")
        awaitPhoto(photo.displayName)
        compose.onNodeWithContentDescription("파일 조건 선택").performClick()
        compose.onNodeWithText("고급 조건 열기").performScrollTo().performClick()
        compose.onNodeWithText("모든 폴더  ▾").assertExists()
        compose.onNodeWithText("파일 이름 검색").assertDoesNotExist()
        compose.onNodeWithText("저장 위치").assertDoesNotExist()
        compose.onNodeWithText("동영상 길이", substring = true).assertDoesNotExist()
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("파일명·폴더").performClick()
        compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색").assertTextContains("some-video")
        compose.onNodeWithContentDescription(photo.displayName).assertDoesNotExist()
    }

    @Test fun newerQueryCancelsPendingSearchAndRevocationDropsResults() {
        val photos = listOf(item("a", "old.jpg"), item("b", "new.jpg"))
        val rows = photos.mapIndexed { i, photo ->
            PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion,
                if (i == 0) "서울" else "부산", OcrResultStatus.SUCCESS)
        }
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val source = PhotoOcrSource(flowOf(rows.map { it.metadata() })) {
            if (started.complete(Unit)) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            rows
        }
        val state = mutableStateOf(AppUiState(
            access = MediaAccess.FULL, catalogReady = true, items = photos,
        ))
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                    Surface(Modifier.requiredSize(400.dp, 720.dp)) {
                        FilesScreenContent(state.value, false, {}, {}, {}, FilesScreenActions(
                            {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, ocrSource = source), showSearch = true)
                    }
                }
            }
        }
        compose.onNodeWithText("사진 속 글자").performClick()
        val search = compose.onNodeWithContentDescription("사진 속 글자 검색")
        search.performTextInput("서울")
        compose.waitUntil(5_000) { started.isCompleted }
        search.performTextReplacement("부산")
        awaitPhoto("new.jpg")
        assertTrue(cancelled.isCompleted)
        compose.onNodeWithContentDescription("old.jpg").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithContentDescription("new.jpg").assertDoesNotExist()
        compose.onNodeWithText("미디어 접근이 필요합니다").assertExists()
    }

    @Test fun pinnedReceiptSearchKeepsScopeUntilTheUserRemovesIt() {
        val receipt = item("paid", "paid.jpg")
        val booking = item("reservation", "booking.jpg")
        val items = listOf(receipt, booking)
        val source = sampleOcrSource(items.map {
            PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion,
                if (it == receipt) "카페 승인번호 123" else "카페 예약번호 123", OcrResultStatus.SUCCESS)
        })
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = items)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Surface(Modifier.requiredSize(400.dp, 780.dp)) {
                    FilesScreenContent(state, false, {}, {}, {},
                        FilesScreenActions({ error("Category search changed the saved filter") }, {}, {}, {},
                            {}, {}, { _, _ -> }, {}, ocrSource = source),
                        startCategory = SmartCategory.PAYMENT,
                        categoryFilter = SmartCategory.PAYMENT.searchFilter(MediaFilter()), showSearch = true)
                }
            }
        } }
        awaitPhoto("paid.jpg")
        val query = compose.onNodeWithContentDescription("사진 속 글자 검색")
        query.performTextReplacement("카페 ")
        query.performImeAction()
        awaitPhoto("paid.jpg")
        compose.onNodeWithContentDescription("booking.jpg").assertDoesNotExist()
        compose.onNodeWithContentDescription("영수증 분류 해제").performClick()
        awaitPhoto("booking.jpg")
        query.assertTextContains("카페 ")
    }

    private fun awaitPhoto(name: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun item(id: String, name: String) = MediaItem(
        "content://example/" + id, id.hashCode().toLong(), "primary", name,
        MediaKind.PHOTO, "image/jpeg", "DCIM/", 1024L, 1400, 900, 0L,
        1L, 1L, 1L, volumeVersion = "one",
    )
}
