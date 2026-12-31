package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClassificationRetryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val photo = MediaItem(
        uri = "content://test/photo/1", id = 1, volume = "external_primary", displayName = "KakaoTalk_1.jpg",
        kind = MediaKind.PHOTO, mimeType = "image/jpeg", relativePath = "Pictures/", sizeBytes = 1024,
        width = 100, height = 100, durationMs = 0, dateTakenMs = 1, dateAddedMs = 1, dateModifiedMs = 1,
        volumeVersion = "v1",
    )
    private val initial = AppUiState(
        access = MediaAccess.FULL, catalogReady = true, items = listOf(photo), ocrEntryCount = 1,
    )

    @Test fun savedOcrListsBothReceiptsAndKeepsProtectedPhotosOutOfTheCart() {
        val cafe = photo.copy(displayName = "cafe.png")
        val mart = photo.copy(id = 2, uri = "content://test/photo/2", displayName = "mart.png")
        val protectedPhoto = photo.copy(id = 3, uri = "content://test/photo/3", displayName = "private.png", isProtected = true)
        val items = listOf(cafe, mart, protectedPhoto)
        val state = initial.copy(items = items, ocrEntryCount = items.size, ocrScan = OcrScanState(OcrPhase.COMPLETE))
        val source = sampleOcrSource(items.map {
            val text = if (it == mart) "구매 내역\n상품명 수량 금액\n합계 15,000"
                else "상품명\n합계\n주문 내역\n수량\n금액\n13,000"
            PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion, text, OcrResultStatus.SUCCESS)
        })
        val cart = GalleryCart()
        compose.setContent { GalliPickTheme {
            SmartClassificationResults(state, storageOverview(state), source, cart,
                latest = { state }, openMedia = {}, showMessage = {}, ocrPanel = {})
        } }
        waitFor("메신저  ▾")
        compose.onNodeWithText("메신저", substring = true).performClick()
        compose.onNodeWithText("결제·영수증 · 2개").performScrollTo().performClick()
        compose.onNodeWithText("새로 담을 파일이 없습니다.").assertDoesNotExist()
        compose.onNodeWithText(protectedPhoto.displayName).assertDoesNotExist()
        for (file in listOf(cafe, mart)) {
            compose.onNodeWithContentDescription("${file.displayName} 선택").performScrollTo().performClick()
        }
        compose.onNodeWithText("담기", substring = true).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(cafe, mart), cart.files) }
        waitFor("새로 담을 파일이 없습니다.")
    }

    @Test fun livingDocumentsSendTheActiveCategoryToFilesWithoutSelectingProtectedPhotos() {
        val photos = (1..9).map {
            photo.copy(uri = "content://test/photo/$it", id = it.toLong(), displayName = "item-$it.jpg",
                relativePath = "Pictures/Screenshots/", isProtected = it == 9)
        }
        val state = initial.copy(items = photos, ocrEntryCount = photos.size,
            ocrScan = OcrScanState(OcrPhase.COMPLETE))
        val source = sampleOcrSource(photos.map {
            PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion, "승인번호 123", OcrResultStatus.SUCCESS)
        })
        val cart = GalleryCart()
        var intent: Pair<SmartCategory, MediaFilter>? = null
        compose.setContent { GalliPickTheme {
            SmartClassificationResults(
                state, storageOverview(state), source, cart, { state }, {}, {},
                onFindAll = { category, filter -> intent = category to filter }, ocrPanel = {},
            )
        } }
        waitFor("영수증")
        compose.onAllNodesWithText("정리 8장 · 검색 9장").onFirst().assertExists()
        compose.onNodeWithText("영수증").performClick()
        compose.onNodeWithText("정리 가능 8장 · 파일에서 9장").assertExists()
        compose.onNodeWithText("보호한 파일 1장 포함", substring = true).assertExists()
        compose.onNodeWithText("파일에서 모두 찾기").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(SmartCategory.PAYMENT, intent?.first)
            assertEquals(MediaKind.PHOTO, intent?.second?.kind)
            assertEquals(SmartCategory.PAYMENT.label, intent?.second?.query)
            assertEquals(0, cart.files.size)
        }
    }

    @Test fun fullyProtectedCategoryStillOffersLookupWithoutExposingCleanup() {
        val receipt = photo.copy(isProtected = true)
        val state = initial.copy(items = listOf(receipt), ocrScan = OcrScanState(OcrPhase.COMPLETE))
        val source = sampleOcrSource(listOf(
            PhotoOcrEntry(receipt.uri, receipt.fingerprint, receipt.volumeVersion, "승인번호 123", OcrResultStatus.SUCCESS),
        ))
        var category: SmartCategory? = null
        compose.setContent { GalliPickTheme {
            SmartClassificationResults(
                state, storageOverview(state), source, GalleryCart(), { state }, {}, {},
                onFindAll = { selection, _ -> category = selection }, ocrPanel = {},
            )
        } }
        waitFor("영수증")
        compose.onAllNodesWithText("정리 0장 · 검색 1장").onFirst().assertExists()
        compose.onNodeWithText("영수증").performClick()
        compose.onNodeWithText("정리 가능 0장 · 파일에서 1장").assertExists()
        compose.onNodeWithContentDescription("${receipt.displayName} 선택").assertDoesNotExist()
        compose.onNodeWithText("파일에서 모두 찾기").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SmartCategory.PAYMENT, category) }
    }

    @Test fun classificationWaitsForRetryAndDropsSelectionAndPreviewOnReplacement() {
        val loads = AtomicInteger()
        val resume = CompletableDeferred<Unit>()
        val source = PhotoOcrSource(flowOf(emptyList())) {
            if (loads.incrementAndGet() == 1) error("read failed")
            resume.await()
            emptyList()
        }
        val state = mutableStateOf(initial)
        var latest = initial
        val cart = GalleryCart()
        compose.setContent { GalliPickTheme {
            SmartClassificationResults(state.value, storageOverview(state.value), source, cart,
                latest = { latest }, openMedia = {}, showMessage = {}, ocrPanel = {})
        } }
        waitFor("분류 다시 계산")
        compose.onNodeWithText("새로 담을 파일이 없습니다.").assertDoesNotExist()
        assertEquals(1, loads.get())
        compose.onNodeWithText("분류 다시 계산").performClick()
        compose.onNodeWithText("분류 확인 중").assertExists()
        compose.onNodeWithText("분류 다시 계산").assertDoesNotExist()
        resume.complete(Unit)
        waitFor(photo.displayName)
        assertEquals(2, loads.get())
        // The catalog can change after composition, just before the tap is delivered.
        compose.runOnIdle { latest = initial.copy(items = listOf(photo.copy(volumeVersion = "v2"))) }
        compose.onNodeWithContentDescription("${photo.displayName} 선택").performClick()
        compose.onNodeWithText("담기", substring = true).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(0, cart.files.size)
            latest = initial
        }
        compose.onNodeWithContentDescription("${photo.displayName} 선택").performClick()
        compose.onNodeWithText(photo.displayName).performClick()
        compose.onNodeWithContentDescription("미리보기 닫기").assertExists()
        compose.runOnIdle {
            latest = initial.copy(items = listOf(photo.copy(volumeVersion = "v2", displayName = "new.jpg")))
            state.value = latest
        }
        waitFor("새로 담을 파일이 없습니다.")
        compose.onNodeWithContentDescription("미리보기 닫기").assertDoesNotExist()
        compose.onNodeWithText(photo.displayName).assertDoesNotExist()
        compose.onNodeWithText("담기", substring = true).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, cart.files.size) }
    }

    @Test fun videoRetryStaysInRangeAndSuccessfulEmptyResultHasNoRetry() {
        val runs = AtomicInteger()
        val clips = (1L..2L).map {
            photo.copy(id = it, uri = "content://test/video/$it", kind = MediaKind.VIDEO, durationMs = 3000)
        }
        val state = initial.copy(items = clips)
        val cart = GalleryCart()
        compose.setContent { GalliPickTheme {
            RelatedMediaContent(state, storageOverview(state), cart, latest = { state }, back = {}, openMedia = {},
                cart = {}, start = { error("unexpected analysis") }, pause = {}, resume = {},
                comparePhotos = { error("unexpected photo comparison") },
                compareVideos = { batch, _ ->
                    assertEquals(clips, batch)
                    if (runs.incrementAndGet() == 1) error("comparison failed")
                    emptyList()
                })
        } }
        compose.onNodeWithText("영상 분석 시작").performClick()
        waitFor("영상 비교 다시 시도")
        compose.onNodeWithText("중지").assertDoesNotExist()
        compose.onNodeWithText("비교 후보 0쌍").assertDoesNotExist()
        assertEquals(1, runs.get())
        compose.onNodeWithText("영상 비교 다시 시도").performClick()
        waitFor("비교 후보 0쌍")
        compose.onNodeWithText("영상 비교 다시 시도").assertDoesNotExist()
        assertEquals(2, runs.get())
    }

    @Test fun photoComparisonRetryDoesNotRestartAnalysisOrExposeRevokedFiles() {
        val runs = AtomicInteger()
        val second = photo.copy(id = 2, uri = "content://test/photo/2", displayName = "edited.jpg")
        val state = mutableStateOf(initial.copy(items = listOf(photo, second),
            photoAnalysis = PhotoAnalysisState(PhotoAnalysisPhase.FAILED)))
        val cart = GalleryCart()
        compose.setContent { GalliPickTheme {
            RelatedMediaContent(state.value, storageOverview(state.value), cart, latest = { state.value },
                back = {}, openMedia = {}, cart = {}, start = { error("unexpected analysis") },
                pause = {}, resume = {}, compareVideos = { _, _ -> error("unexpected video comparison") },
                comparePhotos = {
                    if (runs.incrementAndGet() == 1) error("hash lookup failed")
                    listOf(photo to second)
                })
        } }
        compose.onNodeWithText("편집 전후 사진").performClick()
        compose.onNodeWithText("사진 분석 다시 시도").assertExists()
        assertEquals(0, runs.get())
        compose.runOnIdle {
            state.value = state.value.copy(photoAnalysis = PhotoAnalysisState(PhotoAnalysisPhase.COMPLETE))
        }
        waitFor("사진 비교 다시 시도")
        compose.onNodeWithText("사진 비교 다시 시도").performClick()
        waitFor("비교 후보 1쌍")
        assertEquals(2, runs.get())
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("비교 후보 1쌍").assertDoesNotExist()
        compose.onNodeWithText("담기").assertDoesNotExist()
        compose.onNodeWithText(photo.displayName).assertDoesNotExist()
        assertEquals(2, runs.get())
    }

    private fun waitFor(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
