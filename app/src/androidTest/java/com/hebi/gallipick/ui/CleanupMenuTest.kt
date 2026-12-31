package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CleanupMenuTest {
    @get:Rule val compose = createComposeRule()
    private val ready = AppUiState(access = MediaAccess.FULL, catalogReady = true)

    private fun click(label: String) {
        compose.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
    }

    @Test fun shortcutsPrecedeCollapsedGroupsAndAllEightToolsRemainReachable() {
        val shortcuts = mutableListOf<String>()
        val tools = mutableListOf<GalleryTool>()
        var filter: MediaFilter? = null
        var archiveOpens = 0
        compose.setContent {
            GalliPickTheme {
                CleanupScreen(
                    state = ready, cartCount = 3,
                    onOpenDuplicates = { shortcuts.add("duplicates") },
                    onLargeVideos = { shortcuts.add("videos") },
                    onStorageGoal = { shortcuts.add("goal") },
                    onOpenArchive = { archiveOpens++ },
                    onTool = { tools.add(it) },
                    browse = { filter = it },
                )
            }
        }
        val positions = listOf("중복과 용량 정리", "중복 찾기", "영상 세 장면 보기", "목표 용량", "더 많은 도구")
            .map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(positions.zipWithNext().all { (upper, lower) -> upper.top < lower.top })
        assertTrue(positions.slice(1..3).all { it.bottom - it.top >= 48.dp })
        val toolRows = listOf("직접 고르기", "분석", "보관")
            .map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(toolRows.all { it.bottom - it.top >= 48.dp })
        for ((previous, next) in toolRows.zipWithNext()) {
            assertEquals(previous.bottom.value, next.top.value, 1f)
        }
        compose.onNode(hasText("중복 찾기") and hasText("추천")).assertDoesNotExist()
        listOf("한 장씩 넘기기", "생활 자료 분류", "500 MB 이상 모두 보기").forEach {
            compose.onNodeWithText(it).assertHasClickAction()
        }
        compose.onNodeWithText("외부 원본 백업").assertDoesNotExist()
        compose.onNodeWithText("이번에 담은 파일 3개").assertIsDisplayed().performClick()
        listOf("중복 찾기", "영상 세 장면 보기", "목표 용량", "정리 제외 규칙",
            "직접 고르기", "한 장씩 넘기기", "최근 파일", "분석", "생활 자료 분류", "유사 영상·편집 사진",
            "용량 변화 리포트", "보관", "사진·동영상 압축", "외부 원본 백업", "클라우드 보관함"
        ).forEach(::click)
        compose.runOnIdle {
            assertEquals(listOf("duplicates", "videos", "goal"), shortcuts)
            assertEquals(listOf(GalleryTool.CART, GalleryTool.RULES, GalleryTool.SWIPE, GalleryTool.CLASSIFY,
                GalleryTool.RELATED, GalleryTool.REPORT, GalleryTool.COMPRESS, GalleryTool.BACKUP), tools)
            assertEquals(GalleryTool.entries.toSet(), tools.toSet())
            assertEquals(recentDeviceFilesFilter(), filter)
            assertEquals(1, archiveOpens)
        }
    }

    @Test fun expandedGroupsAndScrollSurviveRestoreAtLargeFont() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                    Box(Modifier.requiredSize(320.dp, 420.dp)) {
                        CleanupScreen(ready, onTool = {}, browse = {})
                    }
                }
            }
        }
        click("직접 고르기")
        click("보관")
        compose.onNodeWithText("클라우드 보관함").assertDoesNotExist()
        compose.onNodeWithText("외부 원본 백업").performScrollTo().assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("외부 원본 백업").assertIsDisplayed()
        compose.onNodeWithText("보관").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "펼쳐짐"))
        compose.onNodeWithText("최근 파일").assertExists()
        click("보관")
        compose.onNodeWithText("보관").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "접힘"))
        compose.onNodeWithText("외부 원본 백업").assertDoesNotExist()
        compose.onNodeWithText("최근 파일").assertExists()
    }

    @Test fun permissionActionAndShortcutsRemainAvailableWithoutShowingStaleFiles() {
        var requests = 0
        var retries = 0
        val state = mutableStateOf(AppUiState())
        compose.setContent {
            GalliPickTheme {
                CleanupScreen(state.value, onRequestAccess = { requests++ }, onOpenDuplicates = {},
                    onLargeVideos = {}, onStorageGoal = {}, onRetryCatalog = { retries++ }, browse = {})
            }
        }
        click("접근 허용")
        listOf("중복 찾기", "영상 세 장면 보기", "목표 용량").forEach {
            compose.onNode(hasText(it) and hasClickAction()).assertExists()
        }
        click("직접 고르기")
        listOf("최근 파일", "현재 확인된 정리 후보가 없습니다.").forEach {
            compose.onNodeWithText(it).assertDoesNotExist()
        }
        compose.runOnIdle {
            assertEquals(1, requests)
            state.value = ready.copy(catalogError = "조회 실패")
        }
        click("다시 시도")
        listOf("중복 찾기", "영상 세 장면 보기", "목표 용량").forEach {
            compose.onNode(hasText(it) and hasClickAction()).assertExists()
        }
        compose.onNodeWithText("최근 파일").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
