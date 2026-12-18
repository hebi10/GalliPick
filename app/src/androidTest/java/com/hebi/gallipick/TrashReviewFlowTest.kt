package com.hebi.gallipick

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.ui.CleanupResultStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashReviewFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun changingSelectionClosesTheReviewBeforeAnySystemRequest() = runBlocking {
        withReviewedFile { vm, _ ->
            compose.runOnIdle { vm.clearSelection() }
            compose.onNodeWithText("휴지통 이동 요청").assertDoesNotExist()
            compose.onNodeWithText("선택이 변경되어 확인창을 닫았습니다. 이동할 파일을 다시 확인해 주세요.").assertIsDisplayed()
        }
    }

    @Test fun changedFileIsRejectedAgainAfterTheReviewBeforeTheSystemRequest() = runBlocking {
        withReviewedFile { vm, uri ->
            val messages = CopyOnWriteArrayList<String>()
            val job = CoroutineScope(Dispatchers.Unconfined).launch { vm.ui.collect { it.message?.let(messages::add) } }
            val pauses = AtomicInteger()
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) pauses.incrementAndGet()
            }
            compose.runOnUiThread { compose.activity.lifecycle.addObserver(lifecycleObserver) }
            try {
                val changedName = "changed-after-review-${System.nanoTime()}.png"
                compose.activity.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, changedName)
                }, null, null)
                compose.onNodeWithText("휴지통 이동 요청").performClick()
                compose.waitUntil(15_000) { messages.any { it.contains("확인 중 파일 상태가 변경되었습니다") } }
                withTimeout(15_000) { vm.ui.first { state ->
                    !state.loading && state.items.any { it.uri == uri.toString() && it.displayName == changedName }
                } }
                compose.onNodeWithText("휴지통 이동 요청").assertDoesNotExist()
                saveReviewDiagnostics(pauses.get())
                compose.onNodeWithText("확인 중 파일 상태가 변경되었습니다. 새로고침 후 다시 선택해 주세요.").assertIsDisplayed()
                assertFalse(vm.repository.reader.current(uri.toString())!!.isTrashed)
                // Accessibility may still expose the dismissed platform Dialog's
                // root. Verify our activity never yielded to a system request instead.
                compose.runOnIdle {
                    assertTrue(vm.ui.value.selected.isEmpty())
                    assertEquals(0, pauses.get())
                    assertEquals(Lifecycle.State.RESUMED, compose.activity.lifecycle.currentState)
                }
                val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
                    ?.let(::File) ?: File(compose.activity.filesDir, "test-screenshots")
                directory.mkdirs()
                File(directory, "review-edited-file-rejected.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                compose.runOnUiThread { compose.activity.lifecycle.removeObserver(lifecycleObserver) }
                job.cancel()
            }
        }
    }

    @Test fun cloudCopyMustStillBeAvailableBeforeLaunchingAndroidApproval() = runBlocking {
        val checks = AtomicInteger()
        withReviewedFile(verifyCloudCopy = {
            checks.incrementAndGet()
            false
        }) { vm, uri ->
            val launchCount = AtomicInteger()
            compose.runOnIdle {
                vm.trashReview.proceed(isResumed = { true }) { _, _ -> launchCount.incrementAndGet() }
            }
            withTimeout(15_000) {
                vm.ui.first { it.message == "클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다." }
            }
            assertEquals(1, checks.get())
            assertEquals(0, launchCount.get())
            assertFalse(vm.repository.reader.current(uri.toString())!!.isTrashed)
        }
    }

    @Test fun cloudBatchRequiresEveryProofBeforeOneAndroidPrompt() = runBlocking<Unit> {
        val app = compose.activity.application as GalliPickApplication
        val samples = mutableListOf<Stage7aFixtureMedia.Sample>()
        val launches = CopyOnWriteArrayList<List<String>>()
        try {
            repeat(2) { index ->
                samples += Stage7aFixtureMedia.insert(
                    app, "cloud-review-${System.nanoTime()}-$index.jpg", "image/jpeg",
                    Stage7aFixtureMedia.sceneJpeg(index + 2), System.currentTimeMillis(), "Pictures/GalliPickReviewTests/",
                )
            }
            val uris = samples.map { it.uri.toString() }
            val vm = compose.runOnIdle {
                ViewModelProvider(compose.activity)[AppViewModel::class.java].also {
                    it.setAccess(MediaAccess.FULL)
                    it.refresh()
                }
            }
            val ready = withTimeout(15_000) {
                vm.ui.first { state -> !state.loading && state.catalogReady && uris.all { uri -> state.items.any { it.uri == uri } } }
            }
            val selected = uris.map { uri -> ready.items.single { it.uri == uri } }
            for (allowSecond in listOf(false, true)) {
                val checks = CopyOnWriteArrayList<String>()
                compose.runOnIdle {
                    vm.trashReview.review(selected, restore = false, isResumed = { true },
                        cloudCopy = CloudDeviceCopyCheck({ item ->
                            checks.add(item.uri)
                            item.uri == uris.first() || allowSecond
                        }) { true })
                }
                compose.waitUntil(15_000) { vm.trashReview.pending.value != null }
                compose.runOnIdle {
                    vm.trashReview.proceed({ true }) { items, restore ->
                        assertFalse(restore)
                        launches.add(items.map { it.uri })
                    }
                }
                compose.waitUntil(15_000) { launches.isNotEmpty() || !vm.trashReview.hasActiveWork }
                assertEquals(uris, checks.toList())
                if (allowSecond) {
                    assertEquals(listOf(uris), launches.toList())
                    compose.runOnIdle { vm.trashReview.onApprovalResult(approved = false) }
                } else assertTrue(launches.isEmpty())
            }
            for (uri in uris) assertFalse(checkNotNull(vm.repository.reader.current(uri)).isTrashed)
        } finally {
            samples.forEach { app.contentResolver.delete(it.uri, null, null) }
            app.repository.refresh()
        }
    }

    @Test fun verifiedCloudCopyAllowsASeparateAndroidApprovalRequestForThatFile() = runBlocking {
        withReviewedFile(verifyCloudCopy = { true }) { vm, uri ->
            val launched = CopyOnWriteArrayList<String>()
            compose.runOnIdle {
                assertTrue(vm.ui.value.selected.isEmpty())
                vm.trashReview.proceed(isResumed = { true }) { items, restore ->
                    assertFalse(restore)
                    launched.addAll(items.map { it.uri })
                }
            }
            compose.waitUntil(15_000) { launched.isNotEmpty() }
            assertEquals(listOf(uri.toString()), launched.toList())
            assertFalse(vm.repository.reader.current(uri.toString())!!.isTrashed)
            compose.runOnIdle { vm.trashReview.onApprovalResult(approved = false) }
        }
    }

    @Test fun verifiedCloudCopyMovesSyntheticFileAfterAndroidApproval() = runBlocking {
        assertMediaStoreTrashApproval(approved = true)
    }

    @Test fun verifiedCloudCopyKeepsSyntheticFileWhenAndroidApprovalIsCancelled() = runBlocking {
        assertMediaStoreTrashApproval(approved = false)
    }

    private suspend fun assertMediaStoreTrashApproval(approved: Boolean) {
        withReviewedFile(verifyCloudCopy = { true }) { vm, uri ->
            compose.onNodeWithText("휴지통 이동 요청").performClick()
            respondToAndroidTrashDialog(approved)

            val result = checkNotNull(withTimeout(15_000) { vm.trashReview.result.first { it != null } })
            assertEquals(if (approved) CleanupResultStatus.SUCCESS else CleanupResultStatus.CANCELED, result.status)
            assertEquals(1, result.requestedCount)
            assertEquals(if (approved) 1 else 0, result.completedCount)
            assertEquals(approved, checkNotNull(vm.repository.reader.current(uri.toString())).isTrashed)
        }
    }

    private suspend fun respondToAndroidTrashDialog(approved: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = serviceInfo
        val providerPackages = setOf("com.android.providers.media", "com.android.providers.media.module",
            "com.google.android.providers.media.module")
        val response = if (approved) "approve" else "cancel"
        val observedPackages = mutableSetOf<String>()
        fun windowRoots(): List<AccessibilityNodeInfo> =
            (listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root })
                .distinctBy { it.windowId }
        try {
            val clicked = withTimeoutOrNull(15_000) {
                var responded = false
                while (!responded) {
                    for (root in windowRoots()) {
                        val owner = root.packageName?.toString() ?: continue
                        observedPackages.add(owner)
                        if (owner !in providerPackages) continue
                        val positive = findAndroidTrashButton(root, "android:id/button1", listOf("Allow", "허용"))
                        val negative = findAndroidTrashButton(root, "android:id/button2",
                            listOf("Deny", "Don't allow", "거부", "허용 안 함"))
                        if (positive != null && negative != null && positive != negative) {
                            saveAndroidTrashDialogScreenshot(response)
                            val button = if (approved) positive else negative
                            responded = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            if (responded) break
                        }
                    }
                    if (!responded) delay(100)
                }
                responded
            }
            if (clicked != true) {
                saveAndroidTrashDialogScreenshot("timeout-$response")
                val providerTree = windowRoots().filter { it.packageName?.toString() in providerPackages }
                    .flatMap { root ->
                        val nodes = ArrayDeque(listOf(root))
                        buildList {
                            while (nodes.isNotEmpty() && size < 80) {
                                val node = nodes.removeFirst()
                                add("${node.viewIdResourceName} ${node.className} text=${node.text} " +
                                    "visible=${node.isVisibleToUser} enabled=${node.isEnabled} clickable=${node.isClickable}")
                                (0 until node.childCount).mapNotNull(node::getChild).forEach(nodes::addLast)
                            }
                        }
                    }
                val diagnostics = "Observed window owners: $observedPackages\n${providerTree.joinToString("\n")}"
                val output = androidTrashTestOutput().apply { mkdirs() }
                File(output, "cloud-device-copy-android-timeout-$response.txt").writeText(diagnostics)
                fail("Could not click Android MediaProvider action for $response. $diagnostics")
            }
        } finally {
            serviceInfo.flags = previousFlags
            automation.serviceInfo = serviceInfo
        }
    }

    private fun findAndroidTrashButton(root: AccessibilityNodeInfo, id: String, labels: List<String>): AccessibilityNodeInfo? {
        val candidates = root.findAccessibilityNodeInfosByViewId(id) + labels.flatMap { label ->
            root.findAccessibilityNodeInfosByText(label).filter { it.text?.toString() == label }
        }
        return candidates.firstNotNullOfOrNull { node ->
            generateSequence(node) { it.parent }.take(4).firstOrNull { candidate ->
                candidate.packageName == root.packageName && candidate.isVisibleToUser && candidate.isEnabled && candidate.isClickable
            }
        }
    }

    private fun androidTrashTestOutput(): File =
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
            ?: File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "test-screenshots")

    private fun saveAndroidTrashDialogScreenshot(response: String) {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        try {
            val directory = androidTrashTestOutput().apply { mkdirs() }
            File(directory, "cloud-device-copy-android-$response.png").outputStream().use {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun saveReviewDiagnostics(pauses: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File) ?: File(compose.activity.filesDir, "test-screenshots")
        directory.mkdirs()
        val automation = instrumentation.uiAutomation
        val root = automation.rootInActiveWindow
        File(directory, "review-rejection-diagnostics.txt").writeText(
            "pauses=$pauses\nlifecycle=${compose.activity.lifecycle.currentState}\n" +
                "windowPackage=${root?.packageName}\nwindowClass=${root?.className}\nwindowText=${root?.text}\n" +
                compose.onRoot(useUnmergedTree = true).printToString(),
        )
        automation.takeScreenshot()?.let { bitmap ->
            File(directory, "review-rejection-system-screen.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private suspend fun withReviewedFile(
        verifyCloudCopy: (suspend () -> Boolean)? = null,
        check: suspend (AppViewModel, Uri) -> Unit,
    ) {
        val app = compose.activity.application as GalliPickApplication
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "review-selection-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GalliPickReviewTests/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = app.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            app.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            lateinit var vm: AppViewModel
            compose.runOnUiThread {
                vm = ViewModelProvider(compose.activity)[AppViewModel::class.java]
                vm.setAccess(MediaAccess.PARTIAL)
                vm.setFilter(MediaFilter(query = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)))
                vm.refresh()
            }
            withTimeout(15_000) { vm.ui.first { !it.loading && it.filtered.any { item -> item.uri == uri.toString() } } }
            compose.onAllNodesWithText("파일").onFirst().performClick()
            if (verifyCloudCopy == null) {
                compose.runOnIdle { vm.toggleSelection(uri.toString()) }
                compose.onNode(hasText("휴지통") and hasAnyAncestor(hasTestTag("files-selection-actions"))).performClick()
            } else {
                compose.runOnIdle {
                    val item = vm.ui.value.items.single { it.uri == uri.toString() }
                    vm.trashReview.review(listOf(item), restore = false, isResumed = { true },
                        cloudCopy = CloudDeviceCopyCheck({ verifyCloudCopy() }) { true })
                }
            }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("휴지통 이동 요청").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("휴지통 이동 요청").assertIsDisplayed()
            check(vm, uri)
        } finally {
            app.contentResolver.delete(uri, null, null)
            compose.runOnUiThread { ViewModelProvider(compose.activity)[AppViewModel::class.java].setFilter(MediaFilter()) }
        }
    }
}
