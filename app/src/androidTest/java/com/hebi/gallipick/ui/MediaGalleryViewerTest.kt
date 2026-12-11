package com.hebi.gallipick.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.GalleryEntry
import com.hebi.gallipick.data.cloud.GalleryEntryKey
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaGalleryViewerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val fixtureFiles = mutableListOf<File>()

    @After fun removeFixtureFiles() {
        fixtureFiles.forEach { it.delete() }
    }

    @Test fun gallerySwipeAndThumbnailSelectTheCurrentDetails() {
        val first = photo("first", Color.RED)
        val second = photo("second", Color.BLUE)
        var details: GalleryEntryKey? = null
        var dismissed = 0

        compose.setContent {
            GalliPickTheme {
                MediaGalleryViewer(
                    entries = listOf(first, second), selectedKey = first.key, backup = null, accountUid = null,
                    onDismiss = { dismissed++ }, onShowDetails = { details = it.key },
                )
            }
        }

        waitForPhoto(first)
        compose.onNodeWithTag("media-gallery-pager").performTouchInput { swipeLeft() }
        waitForPhoto(second)
        compose.onNodeWithContentDescription("축소판: ${second.displayName}").assertIsSelected()
        compose.onNodeWithText("세부정보").performClick()
        compose.runOnIdle { assertEquals(second.key, details) }

        compose.onNodeWithContentDescription("축소판: ${first.displayName}").performClick()
        waitForPhoto(first)
        compose.onNodeWithContentDescription("축소판: ${first.displayName}").assertIsSelected()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun cloudEntryForAnotherAccountDoesNotRemainInViewer() {
        val account = mutableStateOf<String?>("other")
        val key = GalleryEntryKey.Cloud("owner", "original")
        val cloud = CloudOriginal("original", "private-account.jpg", "image/jpeg", 128, "a".repeat(64), 1)
        var dismissed = 0
        compose.setContent {
            GalliPickTheme {
                MediaGalleryViewer(
                    entries = listOf(GalleryEntry(key, cloud = cloud)), selectedKey = key,
                    backup = null, accountUid = account.value, onDismiss = { dismissed++ }, onShowDetails = {},
                )
            }
        }

        compose.onNodeWithContentDescription("축소판: ${cloud.displayName}").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun neighborsUseTheirFullPreviewBeforeTheSwipe() {
        val previous = photo("previous", Color.RED)
        val current = photo("current", Color.BLUE)
        val next = video()
        val distant = photo("distant", Color.GREEN)
        compose.setContent {
            GalliPickTheme {
                MediaGalleryViewer(
                    entries = listOf(previous, current, next, distant),
                    selectedKey = current.key,
                    backup = null,
                    accountUid = null,
                    onDismiss = {},
                    onShowDetails = {},
                )
            }
        }

        waitForPhoto(current)
        compose.onNodeWithText(current.displayName).assertDoesNotExist()
        compose.onNodeWithContentDescription("사진 확대").assertDoesNotExist()
        compose.onNodeWithContentDescription("사진 축소").assertDoesNotExist()
        compose.onNodeWithText("맞춤").assertDoesNotExist()
        val previousPreview = compose.onAllNodesWithContentDescription(
            "사진 미리보기: ${previous.displayName}", useUnmergedTree = true,
        )
        val nextPreview = compose.onAllNodesWithContentDescription(
            "영상 미리보기: ${next.displayName}", useUnmergedTree = true,
        )
        val nextLoading = compose.onAllNodesWithContentDescription("영상을 여는 중", useUnmergedTree = true)
        compose.waitUntil(timeoutMillis = 10_000) {
            previousPreview.fetchSemanticsNodes().isNotEmpty() &&
                nextPreview.fetchSemanticsNodes().isNotEmpty() && nextLoading.fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithContentDescription(
            "사진 미리보기: ${distant.displayName}", useUnmergedTree = true,
        ).assertDoesNotExist()
        compose.onNodeWithText("재생").assertDoesNotExist()

        compose.onNodeWithTag("media-gallery-pager").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("축소판: ${next.displayName}").assertIsSelected()
        val play = hasText("재생") and isEnabled()
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(play).assertIsDisplayed()
    }

    private fun waitForPhoto(entry: GalleryEntry) {
        val description = "사진 미리보기: ${entry.displayName}"
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(description).assertIsDisplayed()
    }

    private fun photo(name: String, color: Int): GalleryEntry {
        val file = File.createTempFile("gallery-$name-", ".jpg", compose.activity.cacheDir)
        fixtureFiles += file
        val bitmap = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        } finally {
            bitmap.recycle()
        }
        val uri = Uri.fromFile(file).toString()
        val item = MediaItem(uri, 0, "test", file.name, MediaKind.PHOTO, "image/jpeg",
            "Pictures/", file.length(), 160, 90, 0L, 0L, 0L, 0L)
        return GalleryEntry(GalleryEntryKey.Device(uri), device = item)
    }

    private fun video(): GalleryEntry {
        val file = File.createTempFile("gallery-preview-", ".mp4", compose.activity.cacheDir)
        fixtureFiles += file
        InstrumentationRegistry.getInstrumentation().context.assets.open("preview-baseline.mp4").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val uri = Uri.fromFile(file).toString()
        val item = MediaItem(uri, 1, "test", file.name, MediaKind.VIDEO, "video/mp4",
            "Movies/", file.length(), 160, 90, 0L, 0L, 0L, 0L)
        return GalleryEntry(GalleryEntryKey.Device(uri), device = item)
    }
}
