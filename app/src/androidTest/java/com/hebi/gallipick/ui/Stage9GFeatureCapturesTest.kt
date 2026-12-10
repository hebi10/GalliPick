package com.hebi.gallipick.ui

import android.content.ContentUris
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Android viewport captures of actual Compose feature components, supplied with test-owned
 * MediaStore photographs and sample history. These are not full MainActivity navigation captures.
 */
@RunWith(AndroidJUnit4::class)
class Stage9GFeatureCapturesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private enum class Screen {
        ANALYSIS_COMPLETE, ANALYSIS_SCROLLED, ANALYSIS_RUNNING,
        SIMILAR_RESULTS, SIMILAR_COMPARE, BURST_RESULTS, BURST_COMPARE,
        SOFT_FOCUS_RESULTS, HISTORY, HISTORY_CONFIRM, HISTORY_EMPTY, HISTORY_DARK
    }

    @Test fun captureAllStage9FeatureSurfaces() {
        val context = compose.activity
        val screenshots = File(context.filesDir, "stage9g-feature-captures").apply { mkdirs() }
        screenshots.listFiles()?.forEach { it.delete() }
        val captured = JSONArray()
        val names = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        val samples = (0..2).map { index ->
            Stage7aFixtureMedia.insert(
                context,
                "EXAMPLE_stage9g_${index + 1}.jpg",
                "image/jpeg",
                Stage7aFixtureMedia.sceneJpeg(index + 3),
                now - 30_000L + index * 2_000L,
                "Pictures/GalliPick_Stage9G_EXAMPLE/",
            )
        }
        try {
            val photos = samples.mapIndexed { index, sample ->
                MediaItem(
                    uri = sample.uri.toString(),
                    id = ContentUris.parseId(sample.uri),
                    volume = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                    displayName = sample.name,
                    kind = MediaKind.PHOTO,
                    mimeType = "image/jpeg",
                    relativePath = "Pictures/GalliPick_Stage9G_EXAMPLE/",
                    sizeBytes = 48_000L + index * 4_000L,
                    width = 1200, height = 900, durationMs = 0,
                    dateTakenMs = now - 30_000L + index * 2_000L,
                    dateAddedMs = now, dateModifiedMs = now,
                )
            }
            val similar = SimilarPhotoGroup(
                "similar:stage9g",
                photos.take(2).mapIndexed { index, item ->
                    SimilarPhoto(item, "0000000000000000",
                        sharpnessScore = if (index == 0) 120.0 else 26.0,
                        exposureScore = if (index == 0) 0.88 else 0.52)
                },
            )
            val burst = SimilarPhotoGroup(
                "burst:stage9g",
                photos.take(2).mapIndexed { index, item ->
                    SimilarPhoto(item, "0000000000000000",
                        sharpnessScore = if (index == 0) 120.0 else 26.0,
                        exposureScore = if (index == 0) 0.88 else 0.52)
                },
            )
            val focus = listOf(
                SoftFocusCandidate(photos[0], 4.25, similar.id),
                SoftFocusCandidate(photos[2], 7.50, null),
            )
            val completed = AppUiState(
                access = MediaAccess.FULL,
                items = photos,
                photoAnalysis = PhotoAnalysisState(
                    phase = PhotoAnalysisPhase.COMPLETE, completed = 3, total = 3,
                ),
                similarGroups = listOf(similar),
                burstGroups = listOf(burst),
                softFocusCandidates = focus,
            )
            val running = completed.copy(
                photoAnalysis = PhotoAnalysisState(
                    phase = PhotoAnalysisPhase.RUNNING, completed = 2, total = 3,
                ),
            )
            val historyDate = LocalDate.of(2026, 12, 10)
            val zone = ZoneId.systemDefault()
            val history = listOf(
                CleanupHistoryEntry(
                    "EXAMPLE-move", historyDate.atTime(12, 5).atZone(zone).toInstant().toEpochMilli(),
                    CleanupHistoryAction.MOVE_TO_TRASH,
                    3, 2, 7_500_000L,
                ),
                CleanupHistoryEntry(
                    "EXAMPLE-restore", historyDate.atTime(15, 20).atZone(zone).toInstant().toEpochMilli(),
                    CleanupHistoryAction.RESTORE,
                    1, 1, 3_500_000L,
                ),
                CleanupHistoryEntry(
                    "EXAMPLE-move-earlier", historyDate.minusDays(1).atTime(19, 40).atZone(zone)
                        .toInstant().toEpochMilli(),
                    CleanupHistoryAction.MOVE_TO_TRASH,
                    4, 4, 12_000_000L,
                ),
            )
            var screen by mutableStateOf(Screen.ANALYSIS_COMPLETE)
            val captureTheme = InstrumentationRegistry.getArguments().getString("captureTheme")?.lowercase()
            var dark by mutableStateOf(captureTheme == "dark")
            compose.setContent {
                SideEffect {
                    WindowCompat.getInsetsController(context.window, context.window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                    Surface(Modifier.fillMaxSize(), color = AppBackground) {
                        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                            when (screen) {
                            Screen.ANALYSIS_COMPLETE, Screen.ANALYSIS_SCROLLED ->
                                PhotoAnalysisScreen(
                                    state = completed, onBack = {}, onStart = {},
                                    onPause = {}, onResume = {}, requestAccess = {}, refresh = {},
                                )
                            Screen.ANALYSIS_RUNNING ->
                                PhotoAnalysisScreen(
                                    state = running, onBack = {}, onStart = {},
                                    onPause = {}, onResume = {}, requestAccess = {}, refresh = {},
                                )
                            Screen.SIMILAR_RESULTS ->
                                SimilarPhotoResultsScreen(listOf(similar), emptySet(), {}, {}, {})
                            Screen.SIMILAR_COMPARE ->
                                SimilarPhotoCompareScreen(
                                    group = similar, groupIndex = 1, groupCount = 1,
                                    selectedUris = emptySet(), protectedFolders = emptySet(),
                                    onBack = {}, onToggleCandidate = {}, onOpenMedia = {}, onReview = {},
                                )
                            Screen.BURST_RESULTS ->
                                BurstPhotoResultsScreen(listOf(burst), emptySet(), {}, {}, {})
                            Screen.BURST_COMPARE ->
                                SimilarPhotoCompareScreen(
                                    group = burst, groupIndex = 1, groupCount = 1,
                                    selectedUris = emptySet(), protectedFolders = emptySet(),
                                    onBack = {}, onToggleCandidate = {}, onOpenMedia = {}, onReview = {},
                                    title = "연속 촬영 사진 비교", groupTitle = "연속 촬영 묶음",
                                )
                            Screen.SOFT_FOCUS_RESULTS ->
                                SoftFocusResultsScreen(focus, emptySet(), {}, {}, {}, {})
                            Screen.HISTORY, Screen.HISTORY_CONFIRM, Screen.HISTORY_DARK -> {
                                val density = LocalDensity.current
                                val fontScale = if (screen == Screen.HISTORY_DARK) {
                                    density.fontScale.coerceAtLeast(1.35f)
                                } else density.fontScale
                                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                                    CleanupHistoryScreen(history, {}, {}, {}, onOpenTrash = {})
                                }
                            }
                            Screen.HISTORY_EMPTY ->
                                CleanupHistoryScreen(emptyList(), {}, {}, {}, onOpenTrash = {})
                            }
                        }
                    }
                }
            }

            compose.onNodeWithText("특징 분석 완료").assertExists()
            compose.onNodeWithTag("similar-analysis-status").assertExists()
            compose.onNodeWithTag("similar-analysis-groups").assertExists()
            compose.onNodeWithTag("similar-analysis-burst").assertExists()
            compose.onNodeWithTag("similar-analysis-focus").assertExists()
            screenshot(screenshots, captured, names, "01-analysis-complete")
            compose.runOnIdle { screen = Screen.ANALYSIS_SCROLLED }
            compose.onNodeWithText("선명도 확인").performScrollTo().assertIsDisplayed()
            screenshot(screenshots, captured, names, "02-analysis-scrolled")

            compose.runOnIdle { screen = Screen.ANALYSIS_RUNNING }
            compose.onNodeWithText("사진 특징 분석 중").assertExists()
            screenshot(screenshots, captured, names, "03-analysis-running")

            compose.runOnIdle { screen = Screen.SIMILAR_RESULTS }
            compose.onNodeWithText("비슷한 사진 찾기").assertExists()
            compose.onNodeWithTag("similar-results-summary").assertExists()
            screenshot(screenshots, captured, names, "04-similar-results")

            compose.runOnIdle { screen = Screen.SIMILAR_COMPARE }
            compose.onNodeWithText("사진 비교").assertExists()
            compose.onNodeWithTag("similar-compare-summary").assertExists()
            compose.onNodeWithTag("similar-compare-recommendation").assertExists()
            compose.onNodeWithTag("similar-compare-choices").assertExists()
            compose.onNodeWithTag("similar-compare-preview").assertExists()
            screenshot(screenshots, captured, names, "05-similar-compare")

            compose.runOnIdle { screen = Screen.BURST_RESULTS }
            compose.onNodeWithText("연속 촬영 사진").assertExists()
            screenshot(screenshots, captured, names, "06-burst-results")

            compose.runOnIdle { screen = Screen.BURST_COMPARE }
            compose.onNodeWithText("연속 촬영 사진 비교").assertExists()
            screenshot(screenshots, captured, names, "07-burst-compare")

            compose.runOnIdle { screen = Screen.SOFT_FOCUS_RESULTS }
            compose.onNodeWithText("선명도 확인").assertExists()
            screenshot(screenshots, captured, names, "08-soft-focus-results")

            compose.runOnIdle { screen = Screen.HISTORY }
            compose.onNodeWithText("정리 기록").assertExists()
            compose.onNodeWithText("총 3건").assertExists()
            compose.onNodeWithTag("cleanup-history-date-$historyDate").assertExists()
            compose.onNodeWithText("1개 복원").assertExists()
            screenshot(screenshots, captured, names, "09-history-records")

            compose.runOnIdle { screen = Screen.HISTORY_CONFIRM }
            compose.onNodeWithContentDescription("정리 기록 더보기").performClick()
            compose.onNodeWithText("전체 기록 삭제").performClick()
            compose.onNodeWithText("전체 삭제 확인").assertExists()
            screenshot(screenshots, captured, names, "10-history-confirm")

            compose.runOnIdle { screen = Screen.HISTORY_EMPTY }
            compose.onNodeWithText("정리 기록이 없습니다").assertExists()
            compose.onNodeWithText("휴지통·복원").assertExists()
            screenshot(screenshots, captured, names, "11-history-empty")

            compose.runOnIdle { dark = true; screen = Screen.HISTORY_DARK }
            compose.onNodeWithText("정리 기록").assertExists()
            compose.onNodeWithTag("cleanup-history-entry-EXAMPLE-restore").assertIsDisplayed()
            screenshot(screenshots, captured, names, "12-history-dark")

            assertEquals(Screen.entries.size, names.size)
            val arguments = InstrumentationRegistry.getArguments()
            val manifest = JSONObject()
                .put("fixture", "stage9g-test-owned-MediaStore-jpegs")
                .put("captureType", "Compose feature components, not MainActivity")
                .put("profile", arguments.getString("captureProfile") ?: "unknown")
                .put("captureTheme", captureTheme ?: "mixed-legacy")
                .put("count", names.size)
                .put("captures", captured)
            File(screenshots, "stage9g-manifest.json").writeText(manifest.toString(2))
        } finally {
            samples.forEach { context.contentResolver.delete(it.uri, null, null) }
        }
    }

    private fun screenshot(output: File, manifest: JSONArray, names: MutableSet<String>, name: String) {
        require(names.add(name)) { "Duplicate capture name $name" }
        var rendered: Bitmap? = null
        for (attempt in 1..8) {
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(280)
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) {
                "Android viewport screenshot unavailable for $name"
            }
            if (hasRenderedAppContent(bitmap)) {
                rendered = bitmap
                break
            }
            bitmap.recycle()
            if (attempt < 8) SystemClock.sleep(320)
        }
        val image = checkNotNull(rendered) {
            "Android did not render visible app content for $name after eight capture attempts"
        }
        try {
            val file = File(output, "$name.png")
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            manifest.put(JSONObject()
                .put("name", name)
                .put("file", file.name)
                .put("width", image.width)
                .put("height", image.height))
        } finally {
            image.recycle()
        }
    }

    private fun hasRenderedAppContent(bitmap: Bitmap): Boolean {
        val colors = HashSet<Int>()
        val xStep = (bitmap.width / 75).coerceAtLeast(1)
        val yStep = (bitmap.height / 100).coerceAtLeast(1)
        for (y in bitmap.height / 10 until bitmap.height * 9 / 10 step yStep) {
            for (x in bitmap.width / 20 until bitmap.width * 19 / 20 step xStep) {
                val pixel = bitmap.getPixel(x, y)
                val red = ((pixel ushr 16) and 255) / 24
                val green = ((pixel ushr 8) and 255) / 24
                val blue = (pixel and 255) / 24
                colors += (red shl 8) or (green shl 4) or blue
                if (colors.size >= 8) return true
            }
        }
        return false
    }
}
