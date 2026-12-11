package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoOcrFilesScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun bulkSelectionUsesOnlyEligibleOcrResultsAndClearsOnSearchChanges() {
        val photo = item("travel", "trip.jpg")
        val unrelated = item("receipt", "receipt.jpg")
        val protected = item("passport", "passport.jpg").copy(isProtected = true)
        val current = mutableStateOf(AppUiState(
            access = MediaAccess.FULL, items = listOf(photo, unrelated, protected),
            filtered = listOf(photo, unrelated, protected),
            ocrEntries = listOf(
                PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion,
                    "서울 여행 숙소 예약", OcrResultStatus.SUCCESS),
                PhotoOcrEntry(unrelated.uri, unrelated.fingerprint, unrelated.volumeVersion,
                    "커피 결제", OcrResultStatus.SUCCESS),
                PhotoOcrEntry(protected.uri, protected.fingerprint, protected.volumeVersion,
                    "서울 여권 증명", OcrResultStatus.SUCCESS),
            ),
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
                                refresh = {},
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
        compose.onNodeWithText("현재 결과 1개 선택").performClick()
        compose.runOnIdle {
            assertEquals(setOf(photo.uri), current.value.selected)
            assertEquals(0, trashRequests)
        }
        search.performTextReplacement("서울 여행")
        search.assertTextContains("서울 여행")
        compose.runOnIdle { assertTrue(current.value.selected.isEmpty()) }
        compose.onNodeWithText("현재 결과 1개 선택").performClick()
        compose.onNodeWithText("파일명·폴더").performClick()
        compose.runOnIdle { assertTrue(current.value.selected.isEmpty()) }
        compose.onNodeWithContentDescription("receipt.jpg").assertExists()
    }

    @Test fun partialAccessDoesNotExposeStaleOcrText() {
        val photo = item("sample", "private.jpg")
        val state = AppUiState(
            access = MediaAccess.PARTIAL, catalogReady = true, items = emptyList(), filtered = emptyList(),
            ocrEntries = listOf(PhotoOcrEntry(photo.uri, photo.fingerprint,
                photo.volumeVersion, "민감한 주소", OcrResultStatus.SUCCESS)),
        )
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                    Surface(Modifier.requiredSize(400.dp, 720.dp)) {
                        FilesScreenContent(state, false, {}, {}, {}, FilesScreenActions(
                            {}, {}, {}, {}, {}, {}, { _, _ -> }, {}), showSearch = true)
                    }
                }
            }
        }
        compose.onNodeWithText("사진 속 글자").performClick()
        compose.onNodeWithText("0장 분석됨", substring = true).assertExists()
        compose.onNodeWithContentDescription("사진 속 글자 검색").performTextInput("주소")
        compose.onNodeWithContentDescription("private.jpg").assertDoesNotExist()
    }

    @Test fun photoTextSearchIgnoresVideoFileConditionsAndShowsOnlyMatchingFilterControls() {
        val photo = item("boarding-pass", "pass.jpg")
        val fileFilter = MediaFilter(kind = MediaKind.VIDEO, query = "some-video", mimeType = "video/mp4",
            minDurationMs = 600_000, sortField = SortField.DURATION)
        val state = AppUiState(
            access = MediaAccess.FULL, items = listOf(photo), filter = fileFilter,
            ocrEntries = listOf(PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion,
                "탑승권 서울", OcrResultStatus.SUCCESS)),
        )
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Surface(Modifier.requiredSize(400.dp, 760.dp)) {
                    FilesScreenContent(state, false, {}, {}, {}, FilesScreenActions(
                        {}, {}, {}, {}, {}, {}, { _, _ -> }, {}), showSearch = true,
                        cloudFiles = CloudFilesUiState(enabled = true))
                }
            }
        } }

        compose.onNodeWithText("사진 속 글자").performClick()
        compose.onNodeWithContentDescription("사진 속 글자 검색").performTextInput("서울")
        compose.onNodeWithContentDescription(photo.displayName).assertExists()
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

    private fun item(id: String, name: String) = MediaItem(
        "content://example/" + id, id.hashCode().toLong(), "primary", name,
        MediaKind.PHOTO, "image/jpeg", "DCIM/", 1024L, 1400, 900, 0L,
        1L, 1L, 1L, volumeVersion = "one",
    )
}
