package com.hebi.gallipick

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.data.cloud.CloudBillingSnapshot
import com.hebi.gallipick.data.cloud.CloudBillingUpdate
import com.hebi.gallipick.data.cloud.GALLIPICK_STANDALONE_AD_FREE
import com.hebi.gallipick.data.cloud.productionBillingProduct
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.ui.AppBackground
import com.hebi.gallipick.ui.CloudBillingSection
import com.hebi.gallipick.ui.CloudRoute
import com.hebi.gallipick.ui.CloudScreen
import com.hebi.gallipick.ui.GalliPickTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Capture-only instrumentation: launches the real activity and reads real MediaStore rows.
 * The EXAMPLE files are public, repository-owned fixtures, never a user's photo library.
 * The CI job controls display size/density; this test deliberately never changes rotation.
 */
@RunWith(AndroidJUnit4::class)
class NativeScreenCaptureTest {
    // QA-only invocation on the emulator. Keep the original store capture and its checks intact.
    companion object {
        @org.junit.AfterClass
        @JvmStatic
        fun verifyFolderScopeAndInbox() {
            if (InstrumentationRegistry.getArguments().getString("captureProfile") != "store-listing") return
            val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "native-screen-captures")
            val classes = listOf(
                com.hebi.gallipick.ui.ProtectedFolderSettingsTest::class.java,
                com.hebi.gallipick.ui.FileFolderBrowserTest::class.java,
                com.hebi.gallipick.ui.FolderStorageScreenTest::class.java,
                com.hebi.gallipick.ui.PhotoReviewInboxScreenTest::class.java
            )
            val lines = mutableListOf<String>()
            val junit = org.junit.runner.JUnitCore()
            junit.addListener(object : org.junit.runner.notification.RunListener() {
                override fun testFinished(description: org.junit.runner.Description) {
                    lines += description.className + "#" + description.methodName
                }
            })
            val result = junit.run(*classes.toTypedArray())
            check(result.wasSuccessful() && result.runCount == 18 && result.ignoreCount == 0 && lines.distinct().size == 18) {
                "Folder and inbox cases " + result.runCount + ", ignored " + result.ignoreCount +
                    "\n" + result.failures.joinToString("\n") { it.description.toString() + "\n" + it.trace.take(1450) }
            }
            File(folder, "QA022-18-passed.txt").writeText(lines.joinToString("\n"))
        }
    }

    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as GalliPickApplication
    private val created = mutableListOf<Uri>()
    private val fixtureSamples = mutableListOf<Stage7aFixtureMedia.Sample>()
    private val captures = JSONArray()
    private val detailFailures = JSONArray()
    private val progress = JSONArray()
    private val systemUiAnrEvents = JSONArray()
    private val keyboardObservations = JSONArray()
    private var systemUiWaitClicks = 0
    private var currentStage = "not-started"
    private var failureStage: String? = null
    private val arguments = InstrumentationRegistry.getArguments()
    private val profile = (arguments.getString("captureProfile") ?: "viewport")
        .replace(Regex("[^A-Za-z0-9_-]"), "_")
    private val storeListingProfile = profile == "store-listing"
    private val captureTheme = when (arguments.getString("captureTheme")?.lowercase()) {
        "dark" -> AppThemeMode.DARK
        else -> AppThemeMode.LIGHT
    }
    private val capturePrefix = "native-example-media-$profile-${System.currentTimeMillis()}"
    private val outputDirectory by lazy {
        val requested = arguments.getString("additionalTestOutputDir")
        val directory = requested?.let(::File) ?: File(app.filesDir, "native-screen-captures")
        Log.i("NativeScreenCapture", "Output preflight: path=$directory source=${if (requested == null) "app.filesDir" else "additionalTestOutputDir"} uid=${android.os.Process.myUid()}")
        try {
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create capture directory" }
            val probe = File(directory, "$capturePrefix-write-probe.tmp")
            try {
                probe.outputStream().use { it.write(1) }
            } finally {
                probe.delete()
            }
        } catch (failure: Exception) {
            throw IllegalStateException("Capture output is not writable: path=$directory exists=${directory.exists()} directory=${directory.isDirectory} canWrite=${directory.canWrite()} uid=${android.os.Process.myUid()}", failure)
        }
        Log.i("NativeScreenCapture", "Output preflight passed: $directory")
        directory
    }

    @Test fun captureRealActivityWithExampleMedia() {
        val playStoreProfile = profile == "play-store" || profile == "stabilization"
        if (playStoreProfile || storeListingProfile) {
            check(!app.resources.getBoolean(R.bool.gallipick_ads_enabled) &&
                !app.resources.getBoolean(R.bool.gallipick_ads_preview)) {
                "Play Store captures require a build with ads and ad previews disabled."
            }
            check(app.cloudAccount?.session?.account?.value == null &&
                (!playStoreProfile || app.cloudAccount?.session?.available == true)) {
                "Play Store captures must not use a signed-in account."
            }
            grantMediaAccess()
            runBlocking {
                app.repository.refresh()
                check(app.repository.catalogReady.value && app.repository.media.first().isEmpty()) {
                    "Play Store captures require an empty media catalog on a dedicated emulator."
                }
            }
        }
        val prefs = app.getSharedPreferences("filters", Context.MODE_PRIVATE)
        val originalFilter = prefs.getString("default_filter", null)
        val originalTheme = prefs.getString("theme_mode", null)
        val originalFileListView = prefs.getBoolean("file_list_view", false).takeIf { prefs.contains("file_list_view") }
        val folderView = prefs.getBoolean("file_folder_view", false).takeIf { prefs.contains("file_folder_view") }
        var scenario: ActivityScenario<MainActivity>? = null
        var testFailure: Throwable? = null
        try {
            recordStage("prepare-output")
            outputDirectory
            // createEmptyComposeRule does not launch an activity before permissions/fixtures exist.
            recordStage("grant-media-access")
            if (!playStoreProfile && !storeListingProfile) grantMediaAccess()
            prefs.edit().remove("default_filter").putString("theme_mode", captureTheme.name)
                .putBoolean("file_list_view", false).putBoolean("file_folder_view", false).commit()
            recordStage("seed-example-media")
            seedExampleMedia()
            recordStage("load-example-catalog")
            runBlocking {
                app.repository.clearAnalysisCache()
                withTimeout(30_000) {
                    while (true) {
                        app.repository.refresh()
                        val visible = app.repository.media.first()
                        if (created.all { uri -> visible.any { it.uri == uri.toString() && it.sizeBytes > 0 } }) break
                        delay(150)
                    }
                }
            }
            recordStage("launch-main-activity")
            scenario = ActivityScenario.launch(MainActivity::class.java)
            recordStage("await-initial-catalog")
            awaitCatalog()
            if (storeListingProfile) {
                captureStoreListingScreens()
                return
            }
            if (playStoreProfile) {
                capturePlayStoreScreens()
                if (profile == "stabilization") captureStabilizationStates()
                return
            }
            captureHomeWithPhotoPreview()

            // Save the primary screens first, so detail-step failures cannot erase the evidence.
            navigate("파일")
            compose.onNodeWithContentDescription("파일 조건 선택").assertIsDisplayed()
            if (profile == "file-selection") {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                        .fetchSemanticsNodes().size >= 9 &&
                        compose.onAllNodesWithContentDescription("미리보기 불러오는 중", useUnmergedTree = true)
                            .fetchSemanticsNodes().isEmpty()
                }
                saveViewport("files-browsing")
                val gallery = compose.onNode(
                    hasContentDescription("미디어 파일 목록") or hasContentDescription("기기와 클라우드 미디어 파일 목록"),
                )
                val galleryOrigin = gallery.fetchSemanticsNode().boundsInRoot.topLeft
                val tiles = compose.onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and
                        (hasContentDescription("EXAMPLE_", substring = true) or hasText("EXAMPLE_", substring = true)),
                ).fetchSemanticsNodes()
                val first = tiles[0].boundsInRoot.center - galleryOrigin
                val second = tiles[1].boundsInRoot.center - galleryOrigin
                gallery.performTouchInput {
                    down(first)
                    advanceEventTime(1_600)
                    moveTo(first)
                }
                compose.onNodeWithText("1개 선택").assertIsDisplayed()
                gallery.performTouchInput {
                    moveTo(second)
                    up()
                }
                compose.onNodeWithText("2개 선택").assertIsDisplayed()
                saveViewport("files-selection")
                return
            }
            saveViewport("02-files")
            captureDetail("02b-files-list") {
                compose.onNodeWithContentDescription("파일 추가 작업").performClick()
                compose.onNodeWithText("목록 보기").performClick()
            }
            compose.onNodeWithContentDescription("파일 추가 작업").performClick()
            compose.onNodeWithText("격자 보기").performClick()
            captureDetail("02c-real-jpeg-detail", ::openCapturedPhotoDetails)
            closeCapturedPhotoDetails()
            navigate("정리")
            compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
            compose.onNodeWithContentDescription("정리로 돌아가기").assertIsDisplayed()
            compose.onNodeWithText("중복 정리").assertIsDisplayed()
            saveViewport("03-duplicates-before-scan")
            recordStage("return-from-duplicates")
            // Exercise the Activity's actual BackHandler on the main thread rather than
            // racing a raw key event against UiAutomation screenshot/window synchronization.
            checkNotNull(scenario).onActivity { activity ->
                activity.onBackPressedDispatcher.onBackPressed()
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("중복 찾기").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithContentDescription("정리로 돌아가기").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("중복 찾기").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").assertIsDisplayed()
            compose.onNode(hasText("정리") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assertIsSelected()
            compose.onNodeWithContentDescription("정리로 돌아가기").assertDoesNotExist()
            saveViewport("04-cleanup")
            recordStage("stage9g-real-history")
            compose.onNodeWithContentDescription("정리 기록 열기").performScrollTo().performClick()
            compose.onNodeWithText("정리 기록이 없습니다").performScrollTo().assertIsDisplayed()
            saveStage9GMainViewport("01-cleanup-history-empty")
            compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
            compose.onNodeWithText("중복 찾기").performScrollTo().assertIsDisplayed()
            recordStage("stage9g-real-photo-analysis")
            compose.onNodeWithText("분석").performScrollTo().performClick()
        compose.onNodeWithContentDescription("유사 사진 분석 열기").performScrollTo().performClick()
            compose.onNodeWithText("사진 분석 시작").performScrollTo().assertIsDisplayed()
            saveStage9GMainViewport("02-photo-analysis-idle")
            compose.onNodeWithContentDescription("사진 분석 닫기").performScrollTo().performClick()
            compose.onNodeWithText("중복 찾기").performScrollTo().assertIsDisplayed()
            recordStage("stage9a-open-folder-storage")
            compose.onNodeWithContentDescription("폴더별 용량 분석 열기").performScrollTo().performClick()
            compose.onNodeWithText("폴더별 용량 분석").assertIsDisplayed()
            saveStage9AFolderViewport()
            compose.onNodeWithContentDescription("폴더별 용량 분석 닫기").performClick()
            compose.onNodeWithText("중복 찾기").performScrollTo().assertIsDisplayed()
            navigate("설정")
            compose.onNodeWithText("다크 모드").performScrollTo().performClick().assertIsSelected()
            saveViewport("05-settings-dark")
            compose.onNodeWithText("라이트 모드").performScrollTo().performClick().assertIsSelected()
            saveViewport("05b-settings-light")
            if (captureTheme == AppThemeMode.DARK) {
                compose.onNodeWithText("다크 모드").performScrollTo().performClick().assertIsSelected()
            }
            // Capture the real app's status-bar-safe trash route, not just the standalone modal fixture.
            compose.onNodeWithText("휴지통 열기").performScrollTo().performClick()
            compose.onNodeWithText("휴지통이 비어 있습니다").assertIsDisplayed()
            saveViewport("05c-trash-empty-real-activity")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("화면 테마").performScrollTo().assertIsDisplayed()

            captureDetail("06-files-size-descending") {
                navigate("파일")
                chooseSort("촬영일", "파일 크기")
            }
            captureDetail("07-files-video-duration-descending") {
                navigate("파일")
                chooseSort("파일 크기", "동영상 길이")
            }
            captureDetail("08-files-filter-dialog") {
                navigate("파일")
                compose.onNodeWithContentDescription("파일 조건 선택").performScrollTo().performClick()
                compose.onNodeWithContentDescription("필터 닫기").assertIsDisplayed()
                compose.onNodeWithText("날짜 범위").assertIsDisplayed()
            }
            captureDetail("08b-filter-with-keyboard") {
                if (compose.onAllNodesWithText("고급 조건 열기").fetchSemanticsNodes().isNotEmpty()) {
                    compose.onNodeWithText("고급 조건 열기").performScrollTo().performClick()
                }
                compose.onNodeWithText("파일 이름 검색").performScrollTo().performClick().performTextInput("EXAMPLE")
                compose.onNodeWithText("필터 적용").assertIsDisplayed()
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            dismissDialogIfPresent("취소")

            captureDetail("09-duplicates-scanned") {
                navigate("정리")
                compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
                compose.onNodeWithText("검사 시작").performScrollTo().performClick()
                val groups = runBlocking {
                    withTimeout(90_000) {
                        app.repository.scan.first { it.phase == ScanPhase.COMPLETE }
                        app.repository.duplicates.first { it.size >= Stage7aFixtureMedia.MIN_DUPLICATE_GROUPS }
                    }
                }
                assertTrue("Rich fixture must yield at least three exact-duplicate groups", groups.size >= 3)
                compose.waitUntil(timeoutMillis = 30_000) {
                    compose.onAllNodesWithContentDescription("중복 파일 목록")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                // Lazy grid rows need not be composed in a short landscape viewport.
                compose.onNodeWithContentDescription("중복 파일 목록")
                    .performScrollToNode(hasContentDescription("중복 묶음 1 비교"))
                compose.onNodeWithContentDescription("중복 묶음 1 비교").assertIsDisplayed()
            }
            captureDetail("10-duplicate-comparison") {
                compose.onNodeWithContentDescription("중복 파일 목록")
                    .performScrollToNode(hasContentDescription("중복 묶음 1 비교"))
                compose.onNodeWithContentDescription("중복 묶음 1 비교").performClick()
                compose.onNodeWithContentDescription("선택 파일 파일 비교 패널").assertIsDisplayed()
            }
            dismissDialogIfPresent("비교 닫기", contentDescription = true)

            assertTrue("All fifteen rich-fixture captures must exist", captures.length() == 15)
            assertTrue("Every detail capture must succeed: $detailFailures", detailFailures.length() == 0)
        } catch (failure: Throwable) {
            testFailure = failure
            failureStage = currentStage
            Log.e("NativeScreenCapture", "Capture failed at stage=$currentStage captures=${captures.length()} seeded=${created.size}", failure)
            throw failure
        } finally {
            var finalizationFailure: Throwable? = null
            fun finish(label: String, action: () -> Unit) {
                try {
                    action()
                } catch (failure: Throwable) {
                    Log.e("NativeScreenCapture", "Finalization failed: $label (originalStage=$failureStage)", failure)
                    val original = testFailure ?: finalizationFailure
                    if (original != null) original.addSuppressed(failure) else finalizationFailure = failure
                }
            }
            finish("close-activity") { scenario?.close() }
            finish("remove-example-media") {
                // All inserted URIs are owned by this test's target app, so no delete dialog is needed.
                runBlocking {
                    app.repository.clearAnalysisCache()
                    fixtureSamples.filter { it.protected }.forEach { app.repository.setProtected(it.uri.toString(), false) }
                    created.forEach { uri -> app.contentResolver.delete(uri, null, null) }
                    app.repository.refresh()
                }
            }
            finish("restore-settings") {
                prefs.edit().apply {
                    if (originalFilter == null) remove("default_filter") else putString("default_filter", originalFilter)
                    if (originalTheme == null) remove("theme_mode") else putString("theme_mode", originalTheme)
                    if (folderView == null) remove("file_folder_view") else putBoolean("file_folder_view", folderView)
                    if (originalFileListView == null) remove("file_list_view") else putBoolean("file_list_view", originalFileListView)
                }.commit()
            }
            finish("write-manifest") { writeManifest(testFailure) }
            if (testFailure == null) finalizationFailure?.let { throw it }
        }
    }

    private fun captureStoreListingScreens() {
        val sampleUris = created.mapTo(hashSetOf()) { it.toString() }
        val videoSamples = fixtureSamples.filter {
            it.kind == MediaKind.VIDEO && it.name != Stage7aFixtureMedia.STORE_PORTRAIT_VIDEO_NAME
        }
        val videoUris = videoSamples.mapTo(hashSetOf()) { it.uri.toString() }
        check(runBlocking { app.repository.media.first().all { it.uri in sampleUris } }) {
            "Store captures may only show media inserted by the test."
        }

        captureHomeWithPhotoPreview()

        navigate("파일")
        val galleryVideo = Stage7aFixtureMedia.STORE_PORTRAIT_VIDEO_NAME
        val original = hasContentDescription(galleryVideo) or hasText(galleryVideo)
        compose.onNode(
            hasContentDescription("미디어 파일 목록") or hasContentDescription("기기와 클라우드 미디어 파일 목록"),
        ).performScrollToNode(original)
        awaitStoreThumbnails()
        compose.onNode(original).performClick()
        compose.onAllNodesWithTag("media-gallery-pager").onFirst().assertIsDisplayed()
        compose.onAllNodesWithTag("media-gallery-thumbnails").onFirst().assertIsDisplayed()
        awaitStoreThumbnails(minimumReady = 2)
        captureStorePlayback("02-video-viewer", setOf(galleryVideo))
        compose.onNodeWithContentDescription("뒤로").performClick()

        navigate("정리")
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        compose.onNodeWithText("검사 시작").performScrollTo().performClick()
        val videoGroupIndex = runBlocking {
            withTimeout(90_000) {
                app.repository.scan.first { it.phase == ScanPhase.COMPLETE }
                val groups = app.repository.duplicates.first { groups -> groups.any { group ->
                    group.items.mapTo(hashSetOf()) { it.uri } == videoUris
                } }
                groups.indexOfFirst { group -> group.items.mapTo(hashSetOf()) { it.uri } == videoUris } + 1
            }
        }
        val compareVideo = hasContentDescription("중복 묶음 $videoGroupIndex 비교")
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(compareVideo)
        compose.onNode(compareVideo).assertIsDisplayed()
        awaitStoreThumbnails()
        saveViewport("03-duplicates")
        compose.onNode(compareVideo).performClick()
        compose.onNodeWithContentDescription("선택 파일 파일 비교 패널").assertIsDisplayed()
        awaitStoreThumbnails()
        captureStorePlayback("04-comparison", videoSamples.mapTo(hashSetOf()) { it.name }, comparison = true)
        compose.onNodeWithContentDescription("비교 닫기").performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()

        navigate("파일")
        compose.onNodeWithContentDescription("파일 조건 선택").performClick()
        compose.onNodeWithText("최근 7일").performScrollTo().performClick()
        compose.onNodeWithText("필터 적용").performClick()
        compose.onNodeWithText("조건 지우기").assertIsDisplayed()
        awaitStoreThumbnails()
        saveViewport("05-date-filter")
        compose.onNodeWithText("조건 지우기").performClick()

        chooseSort("촬영일", "파일 크기")
        compose.onNodeWithText("용량 큰 순", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("목록 보기").performClick()
        awaitStoreThumbnails()
        saveViewport("06-large-files")

        navigate("정리")
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        val selectCandidates = hasContentDescription("중복 묶음 $videoGroupIndex 후보 선택")
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(selectCandidates)
        compose.onNode(selectCandidates).performClick()
        compose.onNodeWithText("이번에 담은 파일 ${videoSamples.size - 1}개 확인").performClick()
        // Opening the sheet revalidates both the selected files and the surviving copy on IO.
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("휴지통 이동 확인").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("휴지통 이동 확인").assertIsDisplayed()
        compose.onNodeWithText("휴지통 이동 요청").assertIsDisplayed()
        awaitStoreThumbnails(minimumReady = 1)
        saveViewport("08-trash")
        compose.onNodeWithText("돌아가기").performClick()
        assertTrue("Seven store listing scenes must be captured", captures.length() == 7)
    }

    private fun captureHomeWithPhotoPreview() {
        compose.onNodeWithText("갤러리픽").assertIsDisplayed()
        // The seeded movies are below 500 MB. Suggest comparing photos before reviewing small clips.
        awaitStoreThumbnails(minimumReady = 2)
        compose.onNodeWithContentDescription("비교할 사진 1", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("비교할 사진 2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("비슷한 사진 찾기").assertHasClickAction()
        compose.onNodeWithText("큰 영상부터 살펴볼까요?").assertDoesNotExist()
        saveViewport("01-home")
    }

    private fun awaitStoreThumbnails(minimumReady: Int = 3) {
        compose.waitUntil(timeoutMillis = 25_000) {
            compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                .fetchSemanticsNodes().size >= minimumReady &&
                listOf("미리보기 불러오는 중", "미리보기 없음").all { placeholder ->
                    compose.onAllNodesWithContentDescription(placeholder, useUnmergedTree = true)
                        .fetchSemanticsNodes().isEmpty()
                }
        }
    }

    private fun captureStorePlayback(screen: String, sampleNames: Set<String>, comparison: Boolean = false) {
        fun playbackAction(label: String) = if (comparison) hasContentDescription("선택 파일 영상 $label")
            else hasText(label)

        val play = playbackAction("재생")
        val pause = playbackAction("일시정지")
        val elapsed = hasText("0:01 /", substring = true) or hasText("0:02 /", substring = true)
        val opening = hasContentDescription("영상을 여는 중")
        // The player can be ready before the gallery's TextureView receives its first frame.
        compose.waitUntil(timeoutMillis = 25_000) {
            val nodes = compose.onAllNodes(play or opening).fetchSemanticsNodes()
            nodes.none { opening.matches(it) } &&
                nodes.any { play.matches(it) && !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNode(play).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick) {
            assertTrue("The visible play control must accept the action", it())
        }
        // Read both conditions from one UI snapshot. Multiple idle synchronizations can
        // miss the short capture window on a busy runner, while Media3 uses wall time.
        var sawPlaying = false
        var sawProgress = false
        var lastClock: String? = null
        val clock = hasText(" / ", substring = true)
        val timestamp = Regex("""\d+:\d\d / \d+:\d\d""")
        try {
            compose.waitUntil(timeoutMillis = 12_000) {
                // VideoPreviewContent polls the real ExoPlayer every 250 ms in a
                // LaunchedEffect. Advance that coroutine clock, not the media position.
                compose.mainClock.advanceTimeBy(250L)
                val snapshot = compose.onAllNodes(pause or clock).fetchSemanticsNodes()
                snapshot.filter { it.config.contains(SemanticsProperties.Text) }
                    .flatMap { it.config[SemanticsProperties.Text] }
                    .firstOrNull { timestamp.matches(it.text) }?.let { lastClock = it.text }
                val playing = snapshot.any { pause.matches(it) }
                val progressed = snapshot.any { elapsed.matches(it) }
                sawPlaying = sawPlaying || playing
                sawProgress = sawProgress || progressed
                playing && progressed
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Playback check failed at $screen (pause=$sawPlaying, time=$sawProgress, clock=$lastClock)", timeout)
        }
        compose.onNode(pause).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick) {
            assertTrue("The visible pause control must accept the action", it())
        }
        compose.onNode(play).assertIsDisplayed()
        compose.onNodeWithContentDescription("영상을 여는 중").assertDoesNotExist()
        compose.onNodeWithText("영상을 재생할 수 없습니다.", substring = true).assertDoesNotExist()
        val surface = sampleNames.map { hasContentDescription("영상 미리보기: $it") }.reduce { a, b -> a or b }
        val frame = compose.onNode(surface, useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInWindow
        saveViewport(screen, Rect(frame.left.toInt(), frame.top.toInt(), frame.right.toInt(), frame.bottom.toInt()))
    }

    private fun capturePlayStoreScreens() {
        val sampleUris = created.mapTo(hashSetOf()) { it.toString() }
        runBlocking {
            check(app.repository.media.first().all { it.uri in sampleUris }) {
                "Play Store captures may only show media inserted by the test."
            }
        }

        captureHomeWithPhotoPreview()

        navigate("파일")
        compose.onNodeWithContentDescription("파일 조건 선택").assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 25_000) {
            compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                .fetchSemanticsNodes().size >= 6 &&
                compose.onAllNodesWithContentDescription("미리보기 불러오는 중", useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty()
        }
        saveViewport("02-files")

        navigate("정리")
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        compose.onNodeWithText("검사 시작").performScrollTo().performClick()
        val videoGroupIndex = runBlocking {
            withTimeout(90_000) {
                val groups = app.repository.duplicates.first { groups ->
                    groups.size >= Stage7aFixtureMedia.MIN_DUPLICATE_GROUPS &&
                        groups.any { group -> group.items.all { it.kind == MediaKind.VIDEO && it.uri in sampleUris } }
                }
                app.repository.scan.first { it.phase == ScanPhase.COMPLETE }
                groups.indexOfFirst { group -> group.items.all { it.kind == MediaKind.VIDEO && it.uri in sampleUris } } + 1
            }
        }
        val compareVideo = hasContentDescription("중복 묶음 $videoGroupIndex 비교")
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(compareVideo)
        compose.onNode(compareVideo).assertIsDisplayed()
        saveViewport("03-duplicates")
        compose.onNode(compareVideo).performClick()
        compose.onNodeWithText("중복 파일 비교").assertIsDisplayed()
        compose.onNodeWithContentDescription("선택 파일 파일 비교 패널").assertIsDisplayed()
        val playVideo = "선택 파일 영상 재생"
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithContentDescription(playVideo).fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNodeWithContentDescription(playVideo).performClick()
        compose.waitUntil(timeoutMillis = 12_000) {
            listOf("0:01 /", "0:02 /", "0:03 /").any { elapsed ->
                compose.onAllNodesWithText(elapsed, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        saveViewport("04-comparison")
        compose.onNodeWithContentDescription("비교 닫기").performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithText("중복 찾기").assertIsDisplayed()
        saveViewport("05-cleanup")

        navigate("설정")
        compose.onNodeWithText("파일 보기 방식").assertIsDisplayed()
        compose.onNodeWithText("화면 테마").assertIsDisplayed()
        saveViewport("06-settings")

        navigate("파일")
        openCapturedPhotoDetails()
        saveViewport("07-file-detail")
        closeCapturedPhotoDetails()

        navigate("보관")
        compose.onNodeWithText("클라우드에 원본 보관").assertIsDisplayed()
        check(app.cloudAccount?.session?.account?.value == null) { "Cloud screenshots require a signed-out session." }
        saveViewport("08-cloud")
        assertTrue("All eight Play Store screenshots must be saved", captures.length() == 8)
    }

    private fun captureStabilizationStates() {
        navigate("홈")
        compose.onNodeWithContentDescription("저장공간 상세 보기").performScrollTo().performClick()
        compose.onNodeWithText("오래된 파일").performScrollTo().performClick()
        compose.onNodeWithText("조건 지우기").assertIsDisplayed()
        compose.onNodeWithText("이전", substring = true).assertIsDisplayed()
        saveViewport("09-files-applied-condition")
        compose.onNodeWithText("조건 지우기").performClick()

        navigate("정리")
        compose.onNodeWithContentDescription("휴지통 확인 및 복원 열기").performScrollTo().performClick()
        compose.onNodeWithText("휴지통이 비어 있습니다").assertIsDisplayed()
        saveViewport("10-trash-empty")
        navigate("보관")
        compose.onNodeWithText("계정·구독 관리").performScrollTo().performClick()
        compose.onNodeWithText("Google Play 구독 취소·관리").assertIsDisplayed()
        saveViewport("11-cloud-account-management")
    }

    @Test fun captureDuplicateAccessRequired() {
        assumeTrue(profile == "duplicate-access")
        ActivityScenario.launch(MainActivity::class.java).use {
            navigate("정리")
            compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
            compose.onNodeWithText("미디어 접근이 필요합니다").assertIsDisplayed()
            compose.onNodeWithText("접근 허용").assertIsDisplayed()
            compose.onNodeWithText("검사 완료", substring = true).assertDoesNotExist()
            saveViewport("duplicate-access-required")
        }
    }

    @Test fun captureSecretCloudSettingsAndOverview() {
        assumeTrue(profile == "secret-cloud-settings")
        val before = arguments.getString("captureVaultBefore") == "true"
        check(app.cloudAccount?.session?.account?.value == null) { "These captures require a signed-out emulator." }
        val prefs = app.getSharedPreferences("filters", Context.MODE_PRIVATE)
        val previousTheme = prefs.getString("theme_mode", null)
        val previousVisibility = prefs.getBoolean("secret_cloud_visible", false)
            .takeIf { prefs.contains("secret_cloud_visible") }
        prefs.edit().putString("theme_mode", AppThemeMode.LIGHT.name)
            .putBoolean("secret_cloud_visible", false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                navigate("설정")
                val entry = if (before) compose.onNodeWithContentDescription("시크릿 클라우드 표시")
                    else compose.onNodeWithText("비밀번호 설정")
                entry.performScrollTo().assertIsDisplayed()
                saveViewport("vault-settings")
                navigate("보관")
                val description = compose.onNodeWithText("사진과 동영상을 기기와 별도로 보관하고 관리합니다.")
                if (before) description.assertDoesNotExist() else description.assertIsDisplayed()
                saveViewport("cloud-overview")
            }
        } finally {
            prefs.edit().apply {
                if (previousTheme == null) remove("theme_mode") else putString("theme_mode", previousTheme)
                if (previousVisibility == null) remove("secret_cloud_visible")
                else putBoolean("secret_cloud_visible", previousVisibility)
            }.commit()
        }
    }

    @Test fun captureRefinedSettingsWithLargeText() {
        assumeTrue(profile == "refined-settings")
        val prefs = app.getSharedPreferences("filters", Context.MODE_PRIVATE)
        val previousTheme = prefs.getString("theme_mode", null)
        check(app.resources.configuration.fontScale >= 1.9f) { "Large-text capture requires Android font scale 200%." }
        prefs.edit().putString("theme_mode", AppThemeMode.DARK.name).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                navigate("설정")
                compose.onNodeWithText("파일 보기").assertIsDisplayed()
                compose.onNodeWithText("6개").performScrollTo().assertIsDisplayed()
                val labelLayout = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText("보관", useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayout) }
                assertTrue("Cloud tab label must fit on one line", labelLayout.single().lineCount == 1)
                saveViewport("settings-dark-200-percent")
            }
        } finally {
            prefs.edit().apply {
                if (previousTheme == null) remove("theme_mode") else putString("theme_mode", previousTheme)
            }.commit()
        }
    }

    @Test fun captureBillingPlanSelection() {
        assumeTrue(
            "The subscription fixture is enabled only by captureBillingSelection",
            arguments.getString("captureBillingSelection") == "true",
        )
        val offers = billingCaptureOffers()
        val connection = billingCaptureConnection(offers)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    GalliPickTheme(captureTheme) {
                        Surface(Modifier.fillMaxSize(), color = AppBackground) {
                            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                                CloudScreen(connection, onBackFromCheckout = {}) { route ->
                                    check(route == CloudRoute.BILLING)
                                    CloudBillingSection(connection, activity, adRemovalSalesEnabled = true) { _, _ -> }
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithText("요금제·결제").assertIsDisplayed()
            for (row in listOf("클라우드 월간", "10 GB", "50 GB", "100 GB", "광고 제거")) {
                compose.onNodeWithText(row).performScrollTo().assertIsDisplayed()
            }
            compose.onNodeWithText("10 GB").performClick()
            compose.onNodeWithText("10 GB 구독하기 · 월 ₩1,900").assertIsDisplayed()
            saveViewport("billing-monthly-10gb")

            compose.onNodeWithText("연간").performScrollTo().performClick()
            compose.onNodeWithText("광고 제거만 구독하기 · 연 ₩9,900").assertIsDisplayed()
            if (app.resources.configuration.fontScale >= 1.9f) {
                for (label in listOf("구매 복구", "구독 정보 새로고침")) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    assertTrue("$label should fit on one line in the large-font footer", layouts.single().lineCount == 1)
                }
            }
            saveViewport("billing-annual-ad-free")
        }
        File(outputDirectory, "$capturePrefix-billing-manifest.json").writeText(JSONObject()
            .put("screen", "CloudScreen/CloudBillingSection")
            .put("fixture", "synthetic KR quotes for four products; no Google Play or Firebase calls")
            .put("theme", captureTheme.name.lowercase(Locale.ROOT))
            .put("fontScale", app.resources.configuration.fontScale)
            .put("densityDpi", app.resources.configuration.densityDpi)
            .put("offers", JSONArray(offers.map { offer -> JSONObject()
                .put("productId", offer.product.productId)
                .put("basePlanId", offer.product.basePlanId)
                .put("formattedPrice", offer.formattedPrice) }))
            .put("captures", captures)
            .toString(2))
    }

    private fun billingCaptureOffers(): List<CloudBillingOffer> = listOf(
        Triple("gallipick_cloud_10gb", 1_900, null),
        Triple("gallipick_cloud_50gb", 8_900, null),
        Triple("gallipick_cloud_100gb", 15_900, null),
        Triple(GALLIPICK_STANDALONE_AD_FREE, 1_000, 9_900),
    ).flatMap { (productId, monthly, annual) ->
        listOfNotNull("monthly" to monthly, annual?.let { "annual" to it }).map { (basePlanId, price) ->
            val product = checkNotNull(productionBillingProduct(productId, basePlanId))
            val title = if (product.isStandaloneAdFree) "광고 제거만" else "${product.quotaBytes / 1_000_000_000L} GB"
            CloudBillingOffer(product, title, String.format(Locale.KOREA, "₩%,d", price), price * 1_000_000L, "KRW")
        }
    }

    private fun billingCaptureConnection(offers: List<CloudBillingOffer>): CloudAccountConnection {
        val identity = CloudAccountIdentity("billing-capture", "화면 확인 계정", null)
        val account = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(identity)
            override suspend fun signIn(googleIdToken: String): Unit = error("Capture fixture is already signed in")
            override fun signOut() { account.value = null }
            override suspend fun clearGoogleState() = Unit
        }
        val snapshot = CloudBillingSnapshot(
            CloudBillingPlan(enabled = true, products = offers.map { it.product }, testPurchasesOnly = false,
                cloudCheckoutAllowed = true),
            offers,
        )
        return CloudAccountConnection(
            session = CloudAccountSession(account),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession {
                    check(uid == identity.uid)
                    return object : CloudBillingSession {
                        override suspend fun loadPlan(): CloudBillingPlan = snapshot.plan
                        override suspend fun load(): CloudBillingSnapshot = snapshot
                        override suspend fun recover(): CloudBillingUpdate = error("Capture fixture cannot recover purchases")
                        override suspend fun purchase(activity: Activity, offer: CloudBillingOffer): CloudBillingUpdate =
                            error("Capture fixture cannot launch checkout")
                        override fun close() = Unit
                    }
                }
            },
            getGoogleIdToken = { error("Capture fixture cannot access Google accounts") },
        )
    }

    private fun grantMediaAccess() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(app.packageName, it) }
    }

    private fun seedExampleMedia() {
        fixtureSamples += Stage7aFixtureMedia.seed(app, instrumentation.context.assets, storeListingProfile)
        created += fixtureSamples.map { it.uri }
        runBlocking {
            fixtureSamples.filter { it.protected }.forEach { sample ->
                app.repository.setProtected(sample.uri.toString(), true)
            }
        }
    }

    private fun awaitCatalog() {
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithText("불러오는 중").fetchSemanticsNodes().isEmpty()
                && app.repository.catalogReady.value
        }
        compose.waitForIdle()
    }

    private fun navigate(title: String) {
        recordStage("navigate-$title")
        val navigation = hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(navigation).assertIsDisplayed().performClick()
        compose.onNode(navigation).assertIsSelected()
        awaitCatalog()
    }

    private fun chooseSort(current: String, label: String) {
        compose.onNodeWithContentDescription("파일 조건 선택").performClick()
        compose.onNodeWithText("$current  ▾").performScrollTo().performClick()
        compose.onNodeWithText(label).performScrollTo().performClick()
        compose.onNodeWithText("내림차순").performScrollTo().performClick()
        compose.onNodeWithText("필터 적용").performClick()
        compose.waitForIdle()
    }

    private fun captureDetail(name: String, action: () -> Unit) {
        try {
            recordStage("detail-$name")
            action()
            saveViewport(name)
        } catch (failure: Throwable) {
            Log.e("NativeScreenCapture", "Detail failed: $name", failure)
            detailFailures.put(JSONObject().put("step", name).put("error", failure.toString()))
            // Preserve the actual failed viewport too; do not substitute a synthetic UI.
            runCatching { saveViewport("$name-FAILED") }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
        }
    }

    private fun openCapturedPhotoDetails() {
        val mediaList = hasContentDescription("미디어 파일 목록") or
            hasContentDescription("기기와 클라우드 미디어 파일 목록")
        val examplePhoto = "EXAMPLE_scene_20.jpg"
        val photoTile = hasContentDescription(examplePhoto) or hasText(examplePhoto)
        compose.onNode(mediaList).performScrollToNode(photoTile)
        compose.onNode(photoTile).performClick()
        compose.onAllNodesWithTag("media-gallery-pager").onFirst().assertIsDisplayed()
        compose.onNodeWithText("세부정보").performClick()
        compose.onNodeWithText("파일 상세").assertIsDisplayed()
    }

    private fun closeCapturedPhotoDetails() {
        dismissDialogIfPresent("닫기", contentDescription = true)
        if (compose.onAllNodesWithTag("media-gallery-pager").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription("뒤로").performClick()
        }
    }

    private fun dismissDialogIfPresent(label: String, contentDescription: Boolean = false) {
        val nodes = if (contentDescription) compose.onAllNodesWithContentDescription(label)
            else compose.onAllNodesWithText(label)
        if (nodes.fetchSemanticsNodes().isNotEmpty()) nodes.onFirst().performClick()
        compose.waitForIdle()
    }

    private fun saveStage9GMainViewport(name: String) {
        recordStage("stage9g-$name")
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        clearKnownSystemUiAnr(name)
        assertSystemUiAnrAbsent(name)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "Android did not provide a Stage9G real-app viewport for $name"
        }
        try {
            val directory = File(app.filesDir, "stage9g-native-captures")
            check(directory.isDirectory || directory.mkdirs()) { "Could not create Stage 9-G native directory" }
            val file = File(directory, "$name.png")
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Log.i("NativeScreenCapture", "Saved Stage9G real-app capture $file ${bitmap.width}x${bitmap.height}")
        } finally {
            bitmap.recycle()
        }
    }

    private fun saveStage9AFolderViewport() {
        val name = "stage9a-folder-storage"
        recordStage(name)
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        clearKnownSystemUiAnr(name)
        assertSystemUiAnrAbsent(name)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "Android did not provide a folder-usage viewport"
        }
        try {
            val directory = File(app.filesDir, "stage9a-screen-captures")
            check(directory.isDirectory || directory.mkdirs()) { "Could not create Stage 9-A screenshot directory" }
            val file = File(directory, "$capturePrefix-$name.png")
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Log.i("NativeScreenCapture", "Saved Stage9A screenshot $file ${bitmap.width}x${bitmap.height}")
        } finally {
            bitmap.recycle()
        }
    }

    private fun saveViewport(name: String, videoFrame: Rect? = null) {
        recordStage("capture-$name")
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        // Android compositor/thumbnail work can finish after Compose reports itself idle.
        SystemClock.sleep(500)
        clearKnownSystemUiAnr(name)
        assertSystemUiAnrAbsent(name)
        if (name == "08b-filter-with-keyboard") {
            awaitVisibleKeyboard(name)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(300)
            val focusedQuery = compose.onNodeWithText("파일 이름 검색")
            // The real IME can resize the form after the initial pre-focus scroll.
            focusedQuery.assertIsFocused().performScrollTo().assertIsFocused().assertIsDisplayed()
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            compose.onNodeWithText("필터 적용").assertIsDisplayed()
            val field = focusedQuery.fetchSemanticsNode()
            assertTrue("The focused field must remain fully visible above the keyboard: visible=${field.boundsInRoot}, measured=${field.size}", field.boundsInRoot.height >= field.size.height - 1f)
            val actions = compose.onNodeWithContentDescription("필터 작업").fetchSemanticsNode().boundsInRoot
            assertTrue("The focused field must stay above the fixed filter actions", field.boundsInRoot.bottom <= actions.top + 1f)
        }
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "Android did not provide a full viewport screenshot for $name"
        }
        val filename = "$capturePrefix-$name.png"
        try {
            // Also reject an ANR that appeared between the preflight and the raw screenshot.
            assertSystemUiAnrAbsent(name)
            if (videoFrame != null) requireStoreVideoPixels(bitmap, videoFrame)
            File(outputDirectory, filename).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            captures.put(JSONObject().put("screen", name).put("file", filename)
                .put("widthPixels", bitmap.width).put("heightPixels", bitmap.height).apply {
                    if (videoFrame != null) put("renderedVideoFrame", true)
                })
            Log.i("NativeScreenCapture", "Saved $filename ${bitmap.width}x${bitmap.height}")
        } finally {
            bitmap.recycle()
        }
    }

    private fun requireStoreVideoPixels(bitmap: Bitmap, frame: Rect) {
        check(frame.width() >= 100 && frame.height() >= 60 &&
            frame.left >= 0 && frame.top >= 0 && frame.right <= bitmap.width && frame.bottom <= bitmap.height) {
            "The rendered video must have a visible area in the captured window: $frame."
        }
        // Sample the center of the actual SurfaceView, excluding legitimate side letterboxing.
        val colorBuckets = mutableSetOf<Int>()
        var nonBlack = 0
        for (y in 3..9) {
            for (x in 3..9) {
                val pixel = bitmap.getPixel(frame.left + frame.width() * x / 12, frame.top + frame.height() * y / 12)
                val red = Color.red(pixel)
                val green = Color.green(pixel)
                val blue = Color.blue(pixel)
                if (maxOf(red, green, blue) > 20) nonBlack++
                colorBuckets += red / 32 * 64 + green / 32 * 8 + blue / 32
            }
        }
        check(nonBlack >= 42 && colorBuckets.size >= 5) {
            "The Android screenshot does not contain the rendered coastal scene."
        }
    }

    private fun awaitVisibleKeyboard(screen: String) {
        val automation = instrumentation.uiAutomation
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        var observed: Rect? = null
        try {
            serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = serviceInfo
            compose.waitUntil(timeoutMillis = 20_000) {
                observed = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                    ?.let { window -> Rect().also { window.getBoundsInScreen(it) } }
                    ?.takeIf { it.width() > 0 && it.height() >= 100 }
                observed != null
            }
            compose.waitForIdle()
            keyboardObservations.put(JSONObject().put("screen", screen).put("visible", true)
                .put("left", observed!!.left).put("top", observed!!.top)
                .put("right", observed!!.right).put("bottom", observed!!.bottom))
            Log.i("NativeScreenCapture", "Visible input-method window for $screen: $observed")
        } finally {
            serviceInfo.flags = previousFlags
            automation.serviceInfo = serviceInfo
        }
    }

    private fun clearKnownSystemUiAnr(screen: String) {
        repeat(3) { attempt ->
            val root = systemUiAnrRoot() ?: return
            val owner = root.packageName?.toString()
            check(owner == "android" || owner == "com.android.systemui") {
                "Refusing to interact with System UI ANR title from unexpected package: $owner"
            }
            val wait = root.findAccessibilityNodeInfosByText("Wait")
                .firstOrNull { it.text?.toString() == "Wait" }
            var button = wait
            // Some Android versions put the Wait label inside a clickable button row.
            repeat(3) { if (button != null && button?.isClickable != true) button = button?.parent }
            val clicked = button?.takeIf { it.isClickable }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (clicked) systemUiWaitClicks++
            systemUiAnrEvents.put(JSONObject().put("screen", screen).put("attempt", attempt + 1)
                .put("title", "System UI isn't responding").put("ownerPackage", owner)
                .put("action", "Wait").put("clicked", clicked)
                .put("elapsedRealtimeMs", SystemClock.elapsedRealtime()))
            Log.i("NativeScreenCapture", "Emulator System UI ANR: screen=$screen attempt=${attempt + 1} owner=$owner WaitClicked=$clicked; this is not a GalliPick ANR")
            // A missing/stale Wait node is handled by rereading the active root next iteration.
            SystemClock.sleep(500)
        }
        assertSystemUiAnrAbsent(screen)
    }

    private fun systemUiAnrRoot(): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return root.takeIf {
            it.findAccessibilityNodeInfosByText("System UI isn't responding")
                .any { node -> node.text?.toString() == "System UI isn't responding" }
        }
    }

    private fun assertSystemUiAnrAbsent(screen: String) {
        assertTrue("Refusing to save $screen while the emulator's System UI ANR dialog is visible",
            systemUiAnrRoot() == null)
    }

    private fun recordStage(stage: String) {
        currentStage = stage
        progress.put(JSONObject().put("stage", stage).put("elapsedRealtimeMs", SystemClock.elapsedRealtime()))
        Log.i("NativeScreenCapture", "Stage=$stage captures=${captures.length()} seeded=${created.size}")
    }

    private fun writeManifest(testFailure: Throwable?) {
        File(outputDirectory, "$capturePrefix-manifest.json").writeText(JSONObject()
            .put("activity", MainActivity::class.java.name)
            .put("profile", profile)
            .put("captureTheme", captureTheme.name.lowercase())
            .put("fontScale", app.resources.configuration.fontScale)
            .put("densityDpi", app.resources.configuration.densityDpi)
            .put("captureMethod", "UiAutomation.takeScreenshot: full Android viewport")
            .put("fixture", if (storeListingProfile) "store-listing-coastal-media-v1" else "stage7a-rich-media-v1")
            .put("fixtureKind", "test-owned decoded JPEG/PNG and playable MP4; procedural scenes")
            .put("photos", fixtureSamples.count { it.kind == MediaKind.PHOTO })
            .put("videos", fixtureSamples.count { it.kind == MediaKind.VIDEO })
            .put("protectedMedia", fixtureSamples.count { it.protected })
            .put("minimumDuplicateGroups", Stage7aFixtureMedia.MIN_DUPLICATE_GROUPS)
            .put("exampleMedia", JSONArray(fixtureSamples.map { it.name }))
            .put("captures", captures)
            .put("detailFailures", detailFailures)
            .put("keyboardObservations", keyboardObservations)
            .put("systemUiAnrWaitClicks", systemUiWaitClicks)
            .put("systemUiAnrEvents", systemUiAnrEvents)
            .put("progress", progress)
            .put("failureStage", failureStage ?: JSONObject.NULL)
            .put("testFailure", testFailure?.toString() ?: JSONObject.NULL)
            .toString(2))
    }
}
