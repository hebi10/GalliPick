package com.hebi.gallipick.ui

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.data.cloud.CloudGallerySnapshot
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.VerifiedGalleryMatch
import com.hebi.gallipick.domain.MediaHasher
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreCloudLibraryCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun captureCloudLibraryForStore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = compose.activity
        val video = instrumentation.context.assets.open("store-coast-preview.mp4").use { it.readBytes() }
        val now = System.currentTimeMillis()
        val inserted = mutableListOf<Stage7aFixtureMedia.Sample>()
        val uid = "store-listing-fixture"

        try {
            fun seed(name: String, mimeType: String, bytes: ByteArray, offset: Long): MediaItem {
                val folder = if (mimeType.startsWith("video/")) "Movies/GalliPick_STORE/" else "Pictures/GalliPick_STORE/"
                val sample = Stage7aFixtureMedia.insert(activity, name, mimeType, bytes, now - offset, folder)
                inserted += sample
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val isVideo = sample.kind == MediaKind.VIDEO
                val (width, height, duration) = if (isVideo) {
                    MediaMetadataRetriever().use { retriever ->
                        retriever.setDataSource(activity, sample.uri)
                        Triple(
                            checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)).toInt(),
                            checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)).toInt(),
                            checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong(),
                        )
                    }
                } else {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    Triple(options.outWidth, options.outHeight, 0L)
                }
                return MediaItem(
                    uri = sample.uri.toString(),
                    id = ContentUris.parseId(sample.uri),
                    volume = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                    displayName = name,
                    kind = sample.kind,
                    mimeType = mimeType,
                    relativePath = folder,
                    sizeBytes = bytes.size.toLong(),
                    width = width,
                    height = height,
                    durationMs = duration,
                    dateTakenMs = now - offset,
                    dateAddedMs = now - offset,
                    dateModifiedMs = now - offset,
                    volumeVersion = "store-listing-capture",
                )
            }

            val coast = seed("바닷가 산책.mp4", "video/mp4", video, 1_000L)
            val coastPhoto = extractCoastPhoto(coast)
            val originals = listOf(
                coast to video,
                seed("해안 풍경.jpg", "image/jpeg", coastPhoto, 2_000L) to coastPhoto,
            ) + listOf("호숫가.jpg", "오후 산책.jpg", "숲길.jpg", "저녁 하늘.jpg")
                .mapIndexed { index, name ->
                    val photo = Stage7aFixtureMedia.sceneJpeg(index * 3 + 8)
                    seed(name, "image/jpeg", photo, 3_000L + index * 1_000L) to photo
                }
            val localOnly = seed("기기에만 있는 사진.jpg", "image/jpeg", Stage7aFixtureMedia.sceneJpeg(33), 7_000L)
            // The account catalog is isolated fixture metadata for verified device/cloud copies.
            // The files stay in real MediaStore so the regular gallery thumbnail pipeline decodes them.
            val backed = originals.map { (item, bytes) ->
                val hash = MediaHasher.sha256(bytes.inputStream())
                CloudOriginal(
                    uploadId = "$hash-${item.sizeBytes}",
                    displayName = item.displayName,
                    mimeType = item.mimeType,
                    sizeBytes = item.sizeBytes,
                    sha256 = hash,
                    verifiedAtMs = now,
                    capturedAtMs = item.dateTakenMs,
                    sourceFolders = listOf(item.relativePath),
                    durationMs = item.durationMs.takeIf { it > 0 },
                )
            }
            val deviceItems = originals.map { it.first } + localOnly
            val files = CloudFilesUiState(
                enabled = true,
                accountUid = uid,
                snapshot = CloudGallerySnapshot(uid, backed),
                verifiedMatches = originals.zip(backed) { (item, _), cloud ->
                    VerifiedGalleryMatch(uid, item.uri, item.fingerprint, item.volumeVersion, cloud.uploadId, cloud.sha256)
                },
                hasCloudSubscription = true,
            )
            compose.setContent {
                GalliPickTheme(AppThemeMode.LIGHT) {
                    SideEffect {
                        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                            isAppearanceLightStatusBars = true
                            isAppearanceLightNavigationBars = true
                        }
                    }
                    Surface(Modifier.fillMaxSize(), color = AppBackground) {
                        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                            GalliFilesHeader(loading = false, onRefresh = {}, searchVisible = false, onToggleSearch = {})
                            FilesScreenContent(
                                state = AppUiState(
                                    access = MediaAccess.FULL,
                                    items = deviceItems,
                                    filtered = deviceItems,
                                    catalogReady = true,
                                ),
                                wide = false,
                                trash = { error("This capture cannot trash any media") },
                                open = {},
                                requestAccess = {},
                                actions = FilesScreenActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {}),
                                cloudFiles = files,
                                openedFromCloudLibrary = true,
                            )
                        }
                    }
                }
            }

            val expected = originals.size
            compose.onNodeWithTag("files-source-filter")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onAllNodes(hasContentDescription(localOnly.displayName), useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onNode(galleryFile(coast.displayName)).assertIsDisplayed()
            compose.onNode(galleryFile("해안 풍경.jpg")).assertIsDisplayed()
            compose.waitUntil(25_000L) {
                compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                    .fetchSemanticsNodes().size == expected
            }
            compose.onAllNodesWithContentDescription("클라우드에 보관됨", useUnmergedTree = true).assertCountEquals(expected)
            compose.onAllNodesWithContentDescription("미리보기 불러오는 중", useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodesWithContentDescription("미리보기 없음", useUnmergedTree = true).assertCountEquals(0)

            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            if (InstrumentationRegistry.getArguments().getString("captureProfile") == "store-listing") {
                val output = File(activity.filesDir, "store-listing-captures").apply { mkdirs() }
                val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    check(image.width >= 720 && image.height > image.width) { "Expected a portrait store screenshot" }
                    File(output, "cloud-library.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    image.recycle()
                }
            }
        } finally {
            inserted.forEach { activity.contentResolver.delete(it.uri, null, null) }
        }
    }

    private fun extractCoastPhoto(item: MediaItem): ByteArray {
        val frame = MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(compose.activity, android.net.Uri.parse(item.uri))
            checkNotNull(retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST))
        }
        try {
            return ByteArrayOutputStream().use { bytes ->
                check(frame.compress(Bitmap.CompressFormat.JPEG, 92, bytes))
                bytes.toByteArray()
            }
        } finally {
            frame.recycle()
        }
    }
}
