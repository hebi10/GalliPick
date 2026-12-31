package com.hebi.gallipick.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun comparisonLight() = compareCopies(dark = false)
    @Test fun comparisonDark() = compareCopies(dark = true)

    @Test fun choosingAFolderDoesNotNominateTheOldKeeperAndKeepingAllDoesNotMoveAnything() {
        val files = listOf("DCIM/Camera/", "Download/", "Pictures/Messenger/", "Pictures/Starred/").mapIndexed { i, path ->
            MediaItem("content://fixture/$i", i.toLong(), "external_primary", "image-$i.jpg", MediaKind.PHOTO,
                "image/jpeg", path, 4096, 120, 100, 0, 1, 1, 1, isFavorite = i == 3)
        }
        val group = DuplicateGroup("same-photo", files)
        var keeper by mutableStateOf(files[0].uri)
        var chosen by mutableStateOf(setOf("other-group"))
        var dismissed = 0
        compose.setContent { GalliPickTheme {
            DuplicateLocationDialog(group, duplicateRoles(group, keeper, emptySet()), chosen, true,
                onDismiss = { dismissed++ }, onOpen = { error("Unexpected open") },
                onProtect = { _, _ -> error("Unexpected protection change") },
                onApply = { current, preferred, selected ->
                    assertEquals(group, current)
                    keeper = requireNotNull(preferred)
                    chosen = setOf("other-group") + selected
                    true
                })
        } }
        val locations = compose.onNodeWithContentDescription("같은 파일의 저장 위치")
        val select = "Download · image-1.jpg 후보로 선택"
        locations.performScrollToNode(hasContentDescription(select))
        compose.onNodeWithContentDescription(select).assertIsOff().performClick()
        compose.onNodeWithContentDescription(select).assertIsOn()
        compose.runOnIdle { assertEquals(setOf("other-group"), chosen) }
        locations.performScrollToNode(hasText("남길 위치 변경"))
        compose.onNodeWithText("남길 위치 변경").performClick()
        val change = "Download · image-1.jpg 이 위치에 남기기"
        locations.performScrollToNode(hasContentDescription(change))
        compose.onNodeWithContentDescription(change).performClick()
        compose.runOnIdle {
            assertEquals(files[0].uri, keeper)
            assertEquals(setOf("other-group"), chosen)
        }
        val chooseCamera = "DCIM/Camera · image-0.jpg 후보로 선택"
        locations.performScrollToNode(hasContentDescription(chooseCamera))
        compose.onNodeWithContentDescription(chooseCamera).assertIsOff().performClick()
        locations.performScrollToNode(hasText("모두 남기기"))
        compose.onNodeWithContentDescription("Pictures/Starred · image-3.jpg 후보로 선택").assertDoesNotExist()
        compose.onNodeWithText("모두 남기기").performClick()
        compose.runOnIdle {
            assertEquals(files[1].uri, keeper)
            assertEquals(setOf("other-group"), chosen)
            assertEquals(1, dismissed)
        }
    }

    @Test fun onlyConfirmingTheDraftAppliesExactlyTheCheckedCopies() {
        val files = listOf("DCIM/Camera/", "Download/", "Pictures/Chat/").mapIndexed { i, path ->
            MediaItem("content://fixture/$i", i.toLong(), "external_primary", "image-$i.jpg", MediaKind.PHOTO,
                "image/jpeg", path, 4096, 120, 100, 0, 1, 1, 1)
        }
        val group = DuplicateGroup("local-draft", files)
        var shown by mutableStateOf(true)
        val submitted = mutableListOf<Set<String>>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { GalliPickTheme {
            if (shown) DuplicateLocationDialog(group, duplicateRoles(group, null, emptySet()),
                setOf(files[2].uri, "other-group"), true, onDismiss = { shown = false }, onOpen = {},
                onProtect = { _, _ -> }, onApply = { _, _, selected -> submitted += selected; true })
        } }
        val locations = compose.onNodeWithContentDescription("같은 파일의 저장 위치")
        val select = "Download · image-1.jpg 후보로 선택"
        locations.performScrollToNode(hasContentDescription(select))
        compose.onNodeWithContentDescription(select).assertIsOff().performClick()
        compose.onNodeWithContentDescription("같은 파일 목록으로 돌아가기").performClick()
        compose.runOnIdle {
            assertEquals(false, shown)
            assertEquals(emptyList<Set<String>>(), submitted)
            shown = true
        }
        locations.performScrollToNode(hasContentDescription(select))
        compose.onNodeWithContentDescription(select).assertIsOff().performClick()
        restoration.emulateSavedInstanceStateRestore()
        locations.performScrollToNode(hasContentDescription(select))
        compose.onNodeWithContentDescription(select).assertIsOn()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
        locations.performScrollToNode(hasText("후보 2장 담기"))
        compose.onNodeWithText("후보 2장 담기").performClick()
        compose.runOnIdle {
            assertEquals(false, shown)
            assertEquals(listOf(setOf(files[1].uri, files[2].uri)), submitted)
        }
    }

    private fun compareCopies(dark: Boolean) {
        val jpeg = Stage7aFixtureMedia.sceneJpeg(4)
        val date = 1_796_083_200_000L
        val folders = listOf("DCIM/Camera/", "Download/", "Pictures/Trip/")
        val copies = listOf("_001.jpg", "_001(1).jpg", "_001_copy.jpg").mapIndexed { index, suffix ->
            val file = File(compose.activity.cacheDir, "ux010-compare-$index.jpg")
            file.writeBytes(jpeg)
            MediaItem(
                uri = Uri.fromFile(file).toString(), id = index.toLong() + 1L, volume = "external_primary",
                displayName = "가족여행_호숫가에서_찍은_일몰$suffix",
                kind = MediaKind.PHOTO, mimeType = "image/jpeg", relativePath = folders[index],
                sizeBytes = file.length(), width = 720, height = 480, durationMs = 0L,
                dateTakenMs = date, dateAddedMs = date, dateModifiedMs = date,
            )
        }
        val group = DuplicateGroup("comparison-design", copies)
        val candidate = copies[1]
        var selected by mutableStateOf(emptySet<String>())
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                DuplicateCompareDialog(
                    group, copies.first().uri, selected, emptySet(), onDismiss = {},
                    onOpen = { error("Unexpected external viewer") },
                    onChooseKeeper = { _, _ -> error("Unexpected keeper change") },
                    onToggleSelection = { uri ->
                        selected = if (uri in selected) selected - uri else selected + uri
                    },
                    onProtect = { _, _ -> error("Unexpected protection change") },
                )
            }
        }

        val keeperPin = compose.onNode(
            hasTestTag("duplicate-keeper-badge") and
                hasAnyAncestor(hasContentDescription("${copies.first().displayName} 비교 대상")),
            useUnmergedTree = true,
        )
        keeperPin.assertIsDisplayed()
        compose.onNodeWithContentDescription("${candidate.displayName} 비교 대상").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("사진 미리보기: ${candidate.displayName}")
                .fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                    .fetchSemanticsNodes().size == copies.size
        }
        compose.runOnIdle { assertEquals(emptySet<String>(), selected) }
        val toggle = compose.onNodeWithContentDescription("선택 파일 정리 후보 선택")
        toggle.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("이 묶음에 남는 파일 2개").assertIsDisplayed()
        compose.onNodeWithText("선택 1개 (${bytesLabel(candidate.sizeBytes)})").assertIsDisplayed()
        compose.onNodeWithContentDescription("사진 미리보기: ${candidate.displayName}").assertIsDisplayed()
        keeperPin.assertIsDisplayed()
        compose.onAllNodesWithTag("duplicate-keeper-badge", useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(
            hasText("미리보기") and hasAnyAncestor(hasContentDescription("${candidate.displayName} 비교 대상")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        compose.runOnIdle { assertEquals(setOf(candidate.uri), selected) }
        compose.captureDesignEvidence("04-compare", dark, dialog = true)

        toggle.performClick().assertIsOff()
        compose.onNodeWithText("이 묶음에 남는 파일 3개").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptySet<String>(), selected) }
        copies.forEach { assertArrayEquals(jpeg, File(requireNotNull(Uri.parse(it.uri).path)).readBytes()) }
    }
}
