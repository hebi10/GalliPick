package com.hebi.gallipick.ui

import android.content.ContentUris
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SimilarPhotoReviewScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val group = SimilarPhotoGroup("sample-group", listOf(
        photo("catA", "0000000000000000"), photo("catB", "0000000000000001"),
        photo("catC", "0000000000000003"),
    ))

    @Test fun bestCutReasonCanExpandWithoutSelectingAnyCleanupCandidate() {
        val rated = group.copy(photos = group.photos.mapIndexed { index, photo ->
            photo.copy(
                sharpnessScore = when (index) { 0 -> 180.0; 1 -> 25.0; else -> 10.0 },
                exposureScore = when (index) { 0 -> 0.92; 1 -> 0.45; else -> 0.48 },
            )
        })
        var selectionCalls = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 850.dp)) {
                        SimilarPhotoCompareScreen(
                            group = rated, groupIndex = 1, groupCount = 1,
                            selectedUris = emptySet(), protectedFolders = emptySet(),
                            onBack = {}, onToggleCandidate = { selectionCalls++ },
                            onOpenMedia = {}, onReview = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("similar-compare-summary").assertExists()
        compose.onNodeWithTag("similar-compare-recommendation").assertExists()
        compose.onNodeWithTag("similar-compare-choices").assertExists()
        compose.onNodeWithTag("similar-compare-info").assertExists()
        compose.onNodeWithTag("similar-compare-selection").assertExists()
        compose.onNodeWithText("추천 사진").performScrollTo().assertExists()
        compose.onNodeWithText("추천 이유 보기").performScrollTo().performClick()
        compose.onNodeWithText("선명도 추정값이 상대적으로 높습니다.")
            .performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, selectionCalls) }
    }

    @Test fun groupListShowsGenuineFilesAndOnlyOpensCompareOnTap() {
        var opened: String? = null
        var trashCount = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 760.dp)) {
                        SimilarPhotoResultsScreen(listOf(group), emptySet(), {}, { opened = it }, { trashCount++ })
                    }
                }
            }
        }
        compose.onNodeWithTag("similar-results-summary").assertExists()
        compose.onNodeWithTag("similar-results-group-sample-group").assertExists()
        compose.onNodeWithTag("similar-results-recommendation", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1개 묶음", substring = true).assertExists()
        compose.onNodeWithContentDescription("3장 유사 사진 비교").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(group.id, opened); assertEquals(0, trashCount) }
        compose.onNodeWithText("선택한", substring = true).assertDoesNotExist()
    }

    @Test fun comparisonKeepsMultiplePhotosAndNeverSelectsLastSurvivor() {
        val chosen = mutableStateOf(setOf<String>())
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 850.dp)) {
                        SimilarPhotoCompareScreen(
                            group = group, groupIndex = 1, groupCount = 1,
                            selectedUris = chosen.value, protectedFolders = emptySet(),
                            onBack = {}, onToggleCandidate = { id -> chosen.value =
                                if (id in chosen.value) chosen.value - id else chosen.value + id
                            },
                            onOpenMedia = {}, onReview = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("정리 후보 선택").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(setOf("catA"), chosen.value) }
        selectComparisonThumbnail(1, "catB.jpg")
        compose.onNodeWithText("정리 후보 선택").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(setOf("catA", "catB"), chosen.value) }
        selectComparisonThumbnail(2, "catC.jpg")
        compose.onNodeWithTag("similar-compare-selection").assertExists()
        compose.onNodeWithTag("similar-compare-focused-file").assertTextEquals("catC.jpg")
        compose.onNodeWithTag("similar-compare-candidate-action").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("묶음에서 최소 한 장은 남겨야 합니다.").assertExists()
        compose.runOnIdle { assertEquals(setOf("catA", "catB"), chosen.value) }
        selectComparisonThumbnail(0, "catA.jpg")
        compose.onNodeWithText("선택 취소 · 남길 사진으로 지정").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(setOf("catB"), chosen.value) }
    }

    @Test fun photoComparisonScrollsAsOnePageAndKeepsPhotoStripHorizontal() {
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 420.dp)) {
                        SimilarPhotoCompareScreen(
                            group = group, groupIndex = 1, groupCount = 1,
                            selectedUris = emptySet(), protectedFolders = emptySet(),
                            onBack = {}, onToggleCandidate = {}, onOpenMedia = {}, onReview = {},
                        )
                    }
                }
            }
        }
        val verticalScrolls = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).fetchSemanticsNodes()
        assertEquals("Photo detail and metadata must share one vertical page scroll", 1, verticalScrolls.size)
        compose.onNodeWithTag("similar-compare-preview").assertExists()
        compose.onNodeWithTag("similar-compare-info").assertExists()
        compose.onNodeWithTag("similar-compare-selection").assertExists()
        compose.onNodeWithContentDescription("유사 사진 가로 비교 목록").assertExists()
        compose.onNodeWithText("정리 후보 선택").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("원본 사진 외부 앱으로 열기").performScrollTo().assertIsDisplayed()
    }

    @Test fun tabletComparisonShowsLargePreviewAndReadableMetadataWithoutNestedScroll() {
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(1200.dp, 850.dp)) {
                        SimilarPhotoCompareScreen(
                            group = group, groupIndex = 1, groupCount = 1,
                            selectedUris = emptySet(), protectedFolders = emptySet(),
                            onBack = {}, onToggleCandidate = {}, onOpenMedia = {}, onReview = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("비교 사진 미리보기").assertIsDisplayed().assertHeightIsAtLeast(360.dp)
        compose.onNodeWithContentDescription("유사 사진 가로 비교 목록").assertExists()
        compose.onNodeWithText("선택한 사진 정보").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("정리 후보 선택").performScrollTo().assertIsDisplayed()
        val verticalScrolls = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).fetchSemanticsNodes()
        assertEquals("Tablet comparison must retain one vertical scroller", 1, verticalScrolls.size)
    }

    @Test fun startsWithDistinctPhotosAndSwitchingModePreservesManualSelection() {
        var selectionCalls = 0
        val selected = mutableStateOf(setOf<String>())
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 820.dp)) {
                        SimilarPhotoCompareScreen(
                            group = group, groupIndex = 1, groupCount = 1,
                            selectedUris = selected.value, protectedFolders = emptySet(),
                            onBack = {}, onToggleCandidate = {
                                selectionCalls++
                                selected.value = if (it in selected.value) selected.value - it else selected.value + it
                            }, onOpenMedia = {}, onReview = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("A 사진 미리보기", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("B 사진 미리보기", useUnmergedTree = true).assertExists()
        selectComparisonThumbnail(2, "catC.jpg")
        compose.runOnIdle { assertEquals(0, selectionCalls) }
        selectComparisonThumbnail(0, "catA.jpg")
        compose.onNodeWithText("정리 후보 선택").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(setOf("catA"), selected.value) }
        compose.onNodeWithContentDescription("슬라이더 비교 모드").performScrollTo().performClick()
        compose.onNodeWithContentDescription("A/B 슬라이더 위치").assertExists()
        selectComparisonThumbnail(1, "catB.jpg")
        compose.onNodeWithContentDescription("A/B 슬라이더 위치").assertExists()
        selectComparisonThumbnail(0, "catA.jpg")
        compose.onNodeWithContentDescription("A/B 사진 비교 전환").performScrollTo().performClick()
        compose.onNodeWithText("선택 취소 · 남길 사진으로 지정")
            .performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(setOf("catA"), selected.value) }
    }

    @Test fun draftAndSavedCandidateStayOutOfTheBasketUntilExplicitlyAdded() {
        val saved = group.photos[1].item
        val entries = listOf(PhotoReviewEntry(group.id, saved.uri, saved.fingerprint, saved.volumeVersion,
            PhotoReviewDecision.CANDIDATE, 1L))
        var savedDecisions: Map<String, PhotoReviewDecision>? = null
        var added: Set<String>? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 760.dp)) {
                        SimilarPhotoCompareScreen(
                            group, 1, 1, emptySet(), emptySet(), {},
                            { error("notes must not be promoted by toggling") }, {}, {},
                            entries = entries,
                            onApplyReview = { decisions, candidates, _ ->
                                savedDecisions = decisions
                                added = candidates
                            },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("review-keep-A").performScrollTo().performClick()
        compose.onNodeWithContentDescription("유사 사진 목록으로 돌아가기").performClick()
        compose.onNodeWithText("계속 고르기").performClick()
        compose.runOnIdle {
            assertEquals(null, savedDecisions)
            assertEquals(null, added)
        }
        compose.onNodeWithTag("review-apply").performScrollTo().performClick()
        compose.onNodeWithTag("review-save").performClick()
        compose.runOnIdle {
            assertEquals(mapOf("catA" to PhotoReviewDecision.KEEP, "catB" to PhotoReviewDecision.CANDIDATE),
                savedDecisions)
            assertEquals(emptySet<String>(), added)
        }
        compose.onNodeWithTag("review-apply").performScrollTo().performClick()
        compose.onNodeWithText("이번 후보에 담기").performScrollTo().performClick()
        compose.onNodeWithTag("review-save").performClick()
        compose.runOnIdle { assertEquals(setOf("catB"), added) }
    }

    @Test fun unexpectedMissingPhotoGivesAListExitWithoutAnySelection() {
        var exits = 0
        compose.setContent {
            GalliPickTheme {
                SimilarPhotoCompareScreen(
                    group.copy(photos = group.photos.take(1)), 1, 1, emptySet(), emptySet(), { exits++ },
                    { error("no selection") }, {}, {}, onApplyReview = { _, _, _ -> error("no save") },
                )
            }
        }
        compose.onNodeWithText("비교할 사진이 한 장만 남았어요.").assertExists()
        compose.onNodeWithText("목록으로 돌아가기").performClick()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    private fun selectComparisonThumbnail(index: Int, name: String) {
        compose.onNodeWithTag("similar-compare-choices").performScrollTo()
        compose.onNodeWithContentDescription("유사 사진 가로 비교 목록").performScrollToIndex(index)
        compose.onNodeWithContentDescription("$name 미리보기 선택").assertIsDisplayed().performClick()
    }

    @Test fun abZoomSyncAndTabletPreviewUseRealDecodableMedia() {
        val context = compose.activity
        val now = System.currentTimeMillis()
        val samples = (1..2).map { index ->
            Stage7aFixtureMedia.insert(
                context, "EXAMPLE_AB_compare_${index}.jpg", "image/jpeg",
                Stage7aFixtureMedia.sceneJpeg(index), now, "Pictures/GalliPick_AB_Test/",
            )
        }
        try {
            val photos = samples.mapIndexed { index, sample ->
                val item = photo("real${index}", "000000000000000${index}").item.copy(
                    uri = sample.uri.toString(), id = ContentUris.parseId(sample.uri),
                    volume = MediaStore.VOLUME_EXTERNAL_PRIMARY, displayName = sample.name,
                )
                SimilarPhoto(item, "000000000000000${index}")
            }
            val actual = SimilarPhotoGroup("ab-fixture", photos)
            compose.setContent {
                GalliPickTheme {
                    CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                        Surface(Modifier.requiredSize(1100.dp, 820.dp)) {
                            SimilarPhotoCompareScreen(
                                group = actual, groupIndex = 1, groupCount = 1,
                                selectedUris = emptySet(), protectedFolders = emptySet(),
                                onBack = {}, onToggleCandidate = {}, onOpenMedia = {}, onReview = {},
                            )
                        }
                    }
                }
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription("A 사진: ${samples[0].name}", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithContentDescription("B 사진: ${samples[1].name}", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("AB-A-preview", useUnmergedTree = true).assertIsDisplayed().assertHeightIsAtLeast(250.dp)
            compose.onNodeWithContentDescription("A/B 확대").performScrollTo().performClick()
            compose.onNodeWithContentDescription("A 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150% 확대"))
            compose.onNodeWithContentDescription("B 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150% 확대"))
            compose.onNodeWithContentDescription("A/B 확대 동기화")
                .performScrollTo().performClick().assertIsOff()
            compose.onNodeWithContentDescription("A/B 확대")
                .performScrollTo().performClick()
            compose.onNodeWithContentDescription("A 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "225% 확대"))
            compose.onNodeWithContentDescription("B 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150% 확대"))
            compose.onNodeWithContentDescription("B 확대 대상")
                .performScrollTo().performClick()
            compose.onNodeWithContentDescription("A/B 확대")
                .performScrollTo().performClick()
            compose.onNodeWithContentDescription("A 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "225% 확대"))
            compose.onNodeWithContentDescription("B 사진 미리보기", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "225% 확대"))
            val scrollers = compose.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            ).fetchSemanticsNodes()
            assertEquals("A/B tablet comparison must retain a single page scroller", 1, scrollers.size)
        } finally {
            samples.forEach { context.contentResolver.delete(it.uri, null, null) }
        }
    }

    @Test fun fullscreenCanReturnToVerticalWithoutResettingDecisionsOrZoom() {
        compose.setContent {
            GalliPickTheme {
                SimilarPhotoCompareScreen(group, 1, 1, emptySet(), emptySet(), {},
                    { error("unexpected selection") }, {}, {}, onApplyReview = { _, _, _ -> error("unexpected save") })
            }
        }
        compose.onNodeWithTag("review-keep-A").performClick()
        compose.onNodeWithContentDescription("A/B 확대").performScrollTo().performClick()
        compose.onNodeWithContentDescription("A/B 전체 화면").performScrollTo().performClick()
        compose.onNodeWithContentDescription("전체 화면 슬라이더 비교 모드").performClick()
        compose.onNodeWithContentDescription("전체 화면 위아래 비교 모드").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("A/B 전체 화면 닫기").performClick()
        compose.onNodeWithContentDescription("위아래 비교 모드").assertIsSelected()
        compose.onNodeWithTag("review-keep-A").assertIsOn()
        compose.onNodeWithContentDescription("A 사진 미리보기", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150% 확대"))
    }

    @Test fun pickedPhotoLayoutFollowsFirstOrientationAndKeepsEveryPhotoReachable() {
        val photos = mutableStateOf(group.items)
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 800.dp)) {
                        PicksScreen(PickSummary(photos.value, emptyList(), 0, 0), {}, {}, {}, {}, null)
                    }
                }
            }
        }
        fun photoBounds(name: String) = compose.onNodeWithContentDescription("원본 미리보기 · $name.jpg")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val first = photoBounds("catA")
        assertTrue(first.width > first.height && first.bottom <= photoBounds("catB").top)
        compose.runOnIdle { photos.value = listOf(group.items.first().copy(width = 200, height = 300)) + group.items.drop(1) }
        val upright = photoBounds("catA")
        assertTrue(upright.width < upright.height && upright.right <= photoBounds("catB").left)
        photoBounds("catC")
    }

    @Test fun protectedFoldersAndFavoritesAreNeverSelectable() {
        val favoriteGroup = group.copy(photos = group.photos.mapIndexed { i, entry ->
            if (i == 0) entry.copy(item = entry.item.copy(isFavorite = true)) else entry
        })
        assertFalse(SimilarPhotoReviewPolicy.maySelect(favoriteGroup, emptySet(), "catA", emptySet()))
        assertFalse(SimilarPhotoReviewPolicy.maySelect(
            group, emptySet(), "catB", setOf("DCIM/")
        ))
    }

    private fun photo(uri: String, phash: String): SimilarPhoto = SimilarPhoto(
        MediaItem(uri = uri, id = uri.hashCode().toLong(), volume = "external_primary",
            displayName = "$uri.jpg", kind = MediaKind.PHOTO,
            mimeType = "image/jpeg", relativePath = "DCIM/",
            sizeBytes = 11L * 1024 * 1024, width = 300, height = 200, durationMs = 0,
            dateTakenMs = 1L, dateAddedMs = 1L, dateModifiedMs = 1L),
        phash,
    )
}
