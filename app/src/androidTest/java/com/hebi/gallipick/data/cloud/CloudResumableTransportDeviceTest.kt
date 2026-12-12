package com.hebi.gallipick.data.cloud

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlayerMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.data.MediaStoreReader
import com.hebi.gallipick.domain.MediaHasher
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.ui.CloudManualUploadOwner
import com.hebi.gallipick.ui.CloudRoute
import com.hebi.gallipick.ui.CloudScreen
import com.hebi.gallipick.ui.GalliPickTheme
import com.hebi.gallipick.ui.LocalCloudManualUpload
import com.hebi.gallipick.ui.MediaDetail
import com.hebi.gallipick.ui.TextAction
import com.hebi.gallipick.ui.bytesLabel
import com.hebi.gallipick.ui.decodeCloudVideoThumbnail
import com.hebi.gallipick.ui.rememberCloudManualUpload
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudResumableTransportDeviceTest {
    private val callableEndpoint = "https://callable.example.invalid"
    private val storageBucket = "fixture.firebasestorage.app"
    private val uid = "fixture-owner"
    private val auth = "fixture-token"
    private val mime = "video/mp4"
    private val uploadPartBytes = 64L * 1024L * 1024L
    private val finalPartBytes = 23L
    private val totalBytes = uploadPartBytes + finalPartBytes
    private val transferId = "d".repeat(32)

    @get:Rule val compose = createComposeRule()

    @Test fun movingFromBackupToLibraryKeepsTheManualTransferRunning() {
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity(uid, null, null))
            override suspend fun signIn(googleIdToken: String) = error("No real account")
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val backup = fixtureBackup(backend.account)
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend), backupTransport = backup, getGoogleIdToken = { "" },
        )
        val owner = CloudManualUploadOwner(uid, CloudBackupNamespace.DEVELOPMENT)
        val item = fixtureVideo()
        val releasePart = CompletableDeferred<Unit>()
        val verified = CompletableDeferred<Unit>()

        compose.setContent {
            GalliPickTheme {
                val manualUpload = rememberCloudManualUpload()
                val result = manualUpload.stateFor(owner)?.result
                LaunchedEffect(result) {
                    if (result == CloudBackupResult.VERIFIED) verified.complete(Unit)
                }
                CompositionLocalProvider(LocalCloudManualUpload provides manualUpload) {
                    CloudScreen(connection) { route ->
                        if (route == CloudRoute.BACKUP) {
                            TextAction("전송 시작", {
                                manualUpload.start(owner, item) { _, phase ->
                                    phase(CloudBackupPhase.UPLOADING)
                                    releasePart.await()
                                    CloudBackupResult.VERIFIED
                                }
                            })
                        }
                        if (route == CloudRoute.LIBRARY) Text("보관함 테스트")
                    }
                }
            }
        }

        compose.onNodeWithTag("cloud-route-BACKUP").performScrollTo().performClick()
        compose.onNodeWithText("전송 시작").performClick()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithTag("cloud-route-LIBRARY").performScrollTo().performClick()
        compose.onNodeWithText("보관함 테스트").assertIsDisplayed()
        val notice = compose.onNodeWithText("클라우드에 원본을 올리는 중입니다.")
        notice.assertIsDisplayed()
        compose.runOnIdle { releasePart.complete(Unit) }
        compose.waitUntil(timeoutMillis = 5_000) { verified.isCompleted }
        notice.assertDoesNotExist()
    }

    @Test fun uploadStatusAndStopButtonShareTheSameRowAndStoppingPausesTheUpload() {
        val item = fixtureVideo()
        val owner = CloudManualUploadOwner(uid, CloudBackupNamespace.DEVELOPMENT)
        val backup = fixtureBackup(MutableStateFlow(CloudAccountIdentity(uid, null, null)))
        val progress = CloudBackupProgress(512, 1024)
        compose.setContent {
            GalliPickTheme {
                val upload = rememberCloudManualUpload()
                LaunchedEffect(upload) {
                    upload.start(owner, item) { onProgress, onPhase ->
                        onPhase(CloudBackupPhase.UPLOADING)
                        onProgress(progress)
                        awaitCancellation()
                    }
                }
                CompositionLocalProvider(LocalCloudManualUpload provides upload) {
                    Box(Modifier.width(320.dp)) {
                        MediaDetail(item, {}, {}, cloudBackup = backup, accountUid = owner.uid)
                    }
                }
            }
        }

        val stop = compose.onNodeWithText("보관 중지").performScrollTo().assertIsDisplayed()
        stop.assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val status = compose.onNodeWithText("클라우드 업로드 중").assertIsDisplayed()
        val statusBounds = status.getUnclippedBoundsInRoot()
        val stopBounds = stop.getUnclippedBoundsInRoot()
        assertTrue("Upload status should come before the stop button", statusBounds.right <= stopBounds.left)
        assertEquals(
            (statusBounds.top.value + statusBounds.bottom.value) / 2,
            (stopBounds.top.value + stopBounds.bottom.value) / 2,
            1f,
        )
        val progressLabel = bytesLabel(progress.uploadedBytes) + " / " + bytesLabel(progress.totalBytes)
        compose.onNodeWithText(progressLabel).assertExists()

        stop.performClick()
        compose.onNodeWithText("보관을 중단했습니다.", substring = true).performScrollTo().assertIsDisplayed()
        stop.assertDoesNotExist()
    }

    private fun fixtureBackup(account: StateFlow<CloudAccountIdentity?>): CloudBackup = CloudBackup(
        InstrumentationRegistry.getInstrumentation().targetContext, account, { uid }, { error("No real tokens") },
        scriptedTransport(ArrayDeque()),
    )

    private fun fixtureVideo() = MediaItem(
        "content://fixture/video/1", 1, "external", "fixture.mp4", MediaKind.VIDEO, mime,
        "Movies/", totalBytes, 1920, 1080, 500, 0, 0, 0,
    )

    @Test fun twoPartTransferWaitsForServerVerificationAfterSendingExactBytes() = runBlocking {
        val uploadHash = MediaHasher.sha256(original())
        val uploadId = "$uploadHash-$totalBytes"
        val ownerHash = MediaHasher.sha256(uid.byteInputStream())
        val stage = "https://storage.googleapis.com/$storageBucket/cloud02/production/users/" +
            "$ownerHash/v2/staging/$uploadId/$transferId/parts"
        val calls = ArrayDeque<Request>()
        calls.addLast(Request("$callableEndpoint/beginBackup", "POST", result(
            "state" to "RESUMABLE", "uploadId" to uploadId, "transferId" to transferId,
            "partSizeBytes" to uploadPartBytes, "partCount" to 2, "nextPartIndex" to 0,
        )) { request ->
            assertEquals(uploadHash, request.getString("sha256"))
            assertEquals(totalBytes, request.getLong("sizeBytes"))
        })
        for ((index, length) in listOf(uploadPartBytes, finalPartBytes).withIndex()) {
            val partUrl = "$stage/$index?X-Goog-Signature=fixture"
            val headers = mapOf(
                "Content-Type" to mime,
                "x-goog-content-length-range" to "$length,$length",
                "x-goog-if-generation-match" to "0",
            )
            calls.addLast(Request("$callableEndpoint/getBackupPart", "POST", result(
                "state" to "UPLOAD", "offsetBytes" to index * uploadPartBytes, "sizeBytes" to length,
                "uploadUrl" to partUrl, "headers" to JSONObject(headers),
            )) { request ->
                assertEquals(uploadId, request.getString("uploadId"))
                assertEquals(index, request.getInt("partIndex"))
            })
            calls.addLast(Request(partUrl, "PUT", status = HttpURLConnection.HTTP_OK,
                size = length, headers = headers, digest = repeatedDigest(index + 31, length)))
        }
        calls.addLast(Request("$callableEndpoint/finishBackup", "POST", result(
            "uploadId" to uploadId, "state" to "VERIFYING",
        )) { assertEquals(uploadId, it.getString("uploadId")) })
        calls.addLast(Request("$callableEndpoint/getBackupStatus", "POST", result(
            "uploadId" to uploadId, "state" to "VERIFIED",
        )) { assertEquals(uploadId, it.getString("uploadId")) })

        val transport = scriptedTransport(calls)
        val (upload, state) = transport.beginResumable(auth, uploadHash, totalBytes, mime, "fixture.mp4", CloudUploadMetadata())
        assertEquals(CloudResumableState.RESUMABLE, state)
        assertEquals(0, upload.nextPartIndex)
        CloudResumableSource(::original).use { source ->
            repeat(upload.partCount) { index ->
                val part = checkNotNull(upload.part(index))
                val target = transport.resumablePart(uid, auth, upload, part, mime, CloudBackupNamespace.PRODUCTION)
                assertNotNull(target)
                transport.putResumablePart(checkNotNull(target), part, source) {}
            }
        }
        assertEquals(CloudResumableState.VERIFYING, transport.finishResumable(upload.id, auth))
        assertEquals(CloudResumableState.VERIFIED, transport.resumableStatus(upload.id, auth))
        assertTrue("Every scripted request must be used", calls.isEmpty())
    }

    @Test fun interruptedMultipartTransferResumesWithoutResendingTheCommittedPart() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val displayName = "gallipick-resume-fixture-${System.nanoTime()}.mp4"
        val clip = instrumentation.context.assets.open("preview-baseline.mp4").use { it.readBytes() }
        // Extend the playable fixture with an MP4 free atom so MediaStore can read it as video.
        val prefix = clip + ByteBuffer.allocate(8).putInt((totalBytes - clip.size).toInt())
            .put("free".encodeToByteArray()).array()
        fun openFixture(): InputStream = SequenceInputStream(prefix.inputStream(), original().also {
            assertEquals(prefix.size.toLong(), it.skip(prefix.size.toLong()))
        })
        val uploadHash = openFixture().use { MediaHasher.sha256(it) }
        val firstPartDigest = openFixture().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var remaining = uploadPartBytes
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                check(count > 0)
                digest.update(buffer, 0, count)
                remaining -= count
            }
            digest.digest()
        }
        val lastPartDigest = repeatedDigest(32, finalPartBytes)
        val uploadId = "$uploadHash-$totalBytes"
        val ownerHash = MediaHasher.sha256(uid.byteInputStream())
        val namespace = CloudBackupNamespace.PRODUCTION
        val stage = "https://storage.googleapis.com/$storageBucket/${namespace.objectPrefix}/" +
            "$ownerHash/v2/staging/$uploadId/$transferId/parts"

        fun beginRequest(nextPartIndex: Int, state: String = "RESUMABLE") = Request("$callableEndpoint/beginBackup", "POST", result(
            "state" to state, "uploadId" to uploadId, "transferId" to transferId,
            "partSizeBytes" to uploadPartBytes, "partCount" to 2, "nextPartIndex" to nextPartIndex,
        )) { request ->
            assertEquals(uploadHash, request.getString("sha256"))
            assertEquals(totalBytes, request.getLong("sizeBytes"))
            assertEquals(displayName, request.getString("displayName"))
        }

        fun ArrayDeque<Request>.enqueuePart(index: Int, size: Long, status: Int = HttpURLConnection.HTTP_OK) {
            val partUrl = "$stage/$index?X-Goog-Signature=fixture"
            val headers = mapOf(
                "Content-Type" to mime,
                "x-goog-content-length-range" to "$size,$size",
                "x-goog-if-generation-match" to "0",
            )
            addLast(Request("$callableEndpoint/getBackupPart", "POST", result(
                "state" to "UPLOAD", "offsetBytes" to index * uploadPartBytes, "sizeBytes" to size,
                "uploadUrl" to partUrl, "headers" to JSONObject(headers),
            )) { request ->
                assertEquals(uploadId, request.getString("uploadId"))
                assertEquals(index, request.getInt("partIndex"))
            })
            addLast(Request(partUrl, "PUT", status = status, size = size, headers = headers,
                digest = if (index == 0) firstPartDigest else lastPartDigest))
        }

        val product = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        val access = CloudBackupAccessState(currentUid = { uid }).apply {
            observe(uid, CloudBillingPlan(
                enabled = true, products = listOf(product), activeProductId = product.productId,
                activeBasePlanId = product.basePlanId, quotaBytes = product.quotaBytes, expiresAtMs = Long.MAX_VALUE,
                testPurchasesOnly = false, backupAvailable = true, maxOriginalBytes = uploadPartBytes,
                backupObjectPrefix = namespace.objectPrefix, cloudReadAllowed = true,
                supportsResumableTransfers = true, resumableUploadAllowed = true,
            ))
        }
        val calls = ArrayDeque<Request>().apply {
            addLast(beginRequest(nextPartIndex = 0))
            enqueuePart(0, uploadPartBytes)
            repeat(3) { enqueuePart(1, finalPartBytes, HttpURLConnection.HTTP_UNAVAILABLE) }
        }
        val backup = CloudBackup(context, MutableStateFlow(CloudAccountIdentity(uid, null, null)), { uid },
            { accountUid -> assertEquals(uid, accountUid); auth }, scriptedTransport(calls), access)
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/GalliPick_TEST/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
                openFixture().use { input -> assertEquals(totalBytes, input.copyTo(output)) }
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            val item = checkNotNull(MediaStoreReader(context).current(uri.toString()))
            assertEquals(totalBytes, item.sizeBytes)

            val interruptedProgress = mutableListOf<CloudBackupProgress>()
            assertEquals(CloudBackupResult.NETWORK_ERROR, backup.upload(item, uid, onProgress = interruptedProgress::add))
            assertEquals(listOf(CloudBackupProgress(0, totalBytes), CloudBackupProgress(uploadPartBytes, totalBytes)),
                interruptedProgress)
            assertTrue("The interrupted transfer must stop before finish or verification", calls.isEmpty())
            assertEquals(0L, backup.catalogRevision.value)
            assertTrue(backup.verifiedGalleryUploads.value.isEmpty())

            calls.addLast(beginRequest(nextPartIndex = 1))
            calls.enqueuePart(1, finalPartBytes)
            calls.addLast(Request("$callableEndpoint/finishBackup", "POST", result(
                "uploadId" to uploadId, "state" to "VERIFYING",
            )) { assertEquals(uploadId, it.getString("uploadId")) })
            calls.addLast(Request("$callableEndpoint/getBackupStatus", "POST", result(
                "uploadId" to uploadId, "state" to "VERIFIED",
            )) {
                assertEquals(uploadId, it.getString("uploadId"))
                assertEquals(0L, backup.catalogRevision.value)
                assertTrue(backup.verifiedGalleryUploads.value.isEmpty())
            })
            val resumedProgress = mutableListOf<CloudBackupProgress>()
            assertEquals(CloudBackupResult.VERIFIED, backup.upload(item, uid, onProgress = resumedProgress::add))
            assertEquals(listOf(CloudBackupProgress(uploadPartBytes, totalBytes), CloudBackupProgress(totalBytes, totalBytes)),
                resumedProgress)
            assertTrue("The resumed transfer must use only the remaining requests", calls.isEmpty())
            assertEquals(1L, backup.catalogRevision.value)
            val receipt = VerifiedGalleryUpload(namespace, VerifiedGalleryMatch(
                uid, item.uri, item.fingerprint, item.volumeVersion, uploadId, uploadHash,
            ))
            assertEquals(listOf(receipt), backup.verifiedGalleryUploads.value)

            calls.addLast(beginRequest(nextPartIndex = 2, state = "VERIFIED"))
            assertEquals(CloudBackupResult.VERIFIED, backup.upload(item, uid))
            assertTrue("The already verified upload must not send any parts", calls.isEmpty())
            assertEquals(listOf(receipt), backup.verifiedGalleryUploads.value)
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun ordinaryJpegAppearsInTheCatalogAfterVerificationAndRestoresTheOriginal() = runBlocking {
        val output = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
        } finally {
            bitmap.recycle()
        }
        verifyOrdinaryMedia("fixture.jpg", "image/jpeg", output.toByteArray())
    }

    @Test fun standardMp4AppearsInTheCatalogAfterVerificationAndSupportsReadingAndRestore() = runBlocking {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val bytes = assets.open("preview-baseline.mp4").use { it.readBytes() }
        verifyOrdinaryMedia("fixture.mp4", mime, bytes)
    }

    @Test fun wholeBackupRetainsProofsForUnchangedRowsIncludingAlreadyVerifiedUploads() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assetNames = listOf("preview-baseline.mp4", "store-coast-preview.mp4")
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val namespace = CloudBackupNamespace.DEVELOPMENT
        val ownerHash = MediaHasher.sha256(uid.byteInputStream())
        val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity(uid, null, null))
        val calls = ArrayDeque<Request>()
        val backup = CloudBackup(context, account, { account.value?.uid }, { auth }, scriptedTransport(calls))
        val inserted = mutableListOf<android.net.Uri>()
        val expected = mutableListOf<VerifiedGalleryUpload>()
        try {
            for ((index, asset) in assetNames.withIndex()) {
                val bytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
                val hash = bytes.inputStream().use { MediaHasher.sha256(it) }
                val size = bytes.size.toLong()
                val uploadId = "$hash-$size"
                val name = "gallipick-upload-proof-${System.nanoTime()}-$index.mp4"
                val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/GalliPick_TEST/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
                inserted += uri
                checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                val item = checkNotNull(MediaStoreReader(context).current(uri.toString()))
                val url = "https://storage.googleapis.com/$storageBucket/${namespace.objectPrefix}/" +
                    "$ownerHash/$uploadId?X-Goog-Signature=fixture"
                val headers = mapOf(
                    "Content-Type" to mime,
                    "x-goog-content-length-range" to "$size,$size",
                    "x-goog-if-generation-match" to "0",
                )
                val reply = if (index == 0) result(
                    "state" to "UPLOAD", "uploadId" to uploadId, "uploadUrl" to url, "headers" to JSONObject(headers),
                ) else result("state" to "VERIFIED", "uploadId" to uploadId)
                calls.addLast(Request("$callableEndpoint/beginBackup", "POST", reply, protocolVersion = 1) {
                    assertEquals(hash, it.getString("sha256"))
                    assertEquals(size, it.getLong("sizeBytes"))
                    assertEquals(name, it.getString("displayName"))
                })
                if (index == 0) {
                    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                    calls.addLast(Request(url, "PUT", size = size, headers = headers, digest = digest))
                    calls.addLast(Request("$callableEndpoint/finishBackup", "POST", result("state" to "VERIFIED"),
                        protocolVersion = 1) {
                        assertEquals(uploadId, it.getString("uploadId"))
                        assertTrue(backup.verifiedGalleryUploads.value.isEmpty())
                    })
                }
                assertEquals(CloudBackupResult.VERIFIED, backup.upload(item, uid))
                assertTrue("Only the first upload requires a PUT", calls.isEmpty())
                expected.add(0, VerifiedGalleryUpload(namespace, VerifiedGalleryMatch(
                    uid, item.uri, item.fingerprint, item.volumeVersion, uploadId, hash,
                )))
                assertEquals(expected, backup.verifiedGalleryUploads.value)
            }
            account.value = CloudAccountIdentity("different-fixture-owner", null, null)
            assertTrue(backup.verifiedGalleryUploads.value.isEmpty())
            account.value = CloudAccountIdentity(uid, null, null)
            assertTrue(backup.verifiedGalleryUploads.value.isEmpty())
        } finally {
            inserted.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun verifiedMp4ProgressivelyDecodedIntoAScaledCloudThumbnail() = runBlocking {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val bytes = assets.open("preview-baseline.mp4").use { it.readBytes() }
        val size = bytes.size.toLong()
        val end = size - 1L
        val url = URI("https://storage.googleapis.com/fixture?X-Goog-Signature=fixture")
        val stream = CloudVideoStreamCapability(url, "12345", obtainedAtElapsedMs = 0L, mayRead = { true })
        var requests = 0
        val source = CloudVideoThumbnailSource(stream, size, openConnection = {
            requests++
            FixtureConnection(url.toURL(), Request(url.toString(), "GET", status = HttpURLConnection.HTTP_PARTIAL,
                headers = mapOf("Range" to "bytes=0-$end", "Accept-Encoding" to "identity"),
                responseHeaders = mapOf("Content-Range" to "bytes 0-$end/$size",
                    "Content-Length" to size.toString(), "x-goog-generation" to "12345"), responseBytes = bytes))
        })
        val frame = checkNotNull(decodeCloudVideoThumbnail(source))
        try {
            assertTrue(frame.width in 1..384 && frame.height in 1..384)
            assertEquals(1, requests)
        } finally {
            frame.recycle()
        }
    }

    @OptIn(UnstableApi::class)
    @Test fun media3CloudSourceLimitsRangesAndRevokesAnOpenReader() {
        val bytes = "abcdefgh".encodeToByteArray()
        val signed = URI("https://storage.googleapis.com/fixture?X-Goog-Signature=fixture")
        val connections = mutableListOf<PlaybackRangeConnection>()
        var elapsedMs = 0L
        val capability = CloudVideoStreamCapability(signed, "12345", obtainedAtElapsedMs = 0L, mayRead = { true })
        CloudVideoDataSourceFactory(capability, bytes.size.toLong(), elapsedRealtime = { elapsedMs }, openConnection = {
            PlaybackRangeConnection(signed.toURL(), bytes).also(connections::add)
        }).use { factory ->
            val source = factory.createDataSource()
            try {
                val requested = DataSpec.Builder().setUri(factory.playbackUri).setPosition(2L).setLength(3L).build()
                assertEquals(3L, source.open(requested))
                assertEquals("gallipick-cloud-video", source.uri?.scheme)
                val buffer = ByteArray(6)
                assertEquals(3, source.read(buffer, 0, buffer.size))
                assertEquals("cde", buffer.decodeToString(0, 3))
                assertEquals("bytes=2-4", connections.single().getRequestProperty("Range"))
                assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, buffer.size))

                elapsedMs = 90_000L
                assertThrows(IOException::class.java) { source.read(buffer, 0, buffer.size) }
                assertTrue(connections.single().disconnected)
            } finally {
                source.close()
            }
            assertNull(source.uri)
        }
    }

    @OptIn(UnstableApi::class)
    @Test fun media3PreparesACloudMp4AndSeeksUsingTheGuardedDataSource() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bytes = instrumentation.context.assets.open("preview-baseline.mp4").use { it.readBytes() }
        val signed = URI("https://storage.googleapis.com/fixture?X-Goog-Signature=fixture")
        val connections = CopyOnWriteArrayList<PlaybackRangeConnection>()
        val capability = CloudVideoStreamCapability(signed, "12345", obtainedAtElapsedMs = 0L, mayRead = { true })
        val factory = CloudVideoDataSourceFactory(capability, bytes.size.toLong(), elapsedRealtime = { 0L }, openConnection = {
            PlaybackRangeConnection(signed.toURL(), bytes).also(connections::add)
        })
        withContext(Dispatchers.Main) {
            val player = ExoPlayer.Builder(instrumentation.targetContext).build()
            try {
                val ready = CompletableDeferred<Unit>()
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) ready.complete(Unit)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        ready.completeExceptionally(error)
                    }
                })
                val item = PlayerMediaItem.Builder().setUri(factory.playbackUri).setMimeType(mime).build()
                player.setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(item))
                player.prepare()
                withTimeout(15_000L) { ready.await() }
                assertTrue(player.currentTracks.containsType(C.TRACK_TYPE_VIDEO))
                assertTrue(player.duration > 1L)
                val midpoint = player.duration / 2
                player.seekTo(midpoint)
                assertEquals(midpoint, player.currentPosition)
                assertTrue(connections.isNotEmpty())
            } finally {
                factory.close()
                player.release()
            }
        }
        assertTrue(connections.all { it.disconnected })
    }

    @Test fun cancelledRestoreAndRestartRemoveOnlyIncompleteCopies() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val journal = context.getSharedPreferences("cloud_restore", Context.MODE_PRIVATE)
        val key = "pending_media_uri"
        val store = CloudRestoreStore(context)
        val name = "gp-cancelled-${System.nanoTime()}.mp4"
        val original = CloudOriginal("fixture", name, mime, 12L, "fixture", 1L)
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        fun hasRow(uri: Uri): Boolean = checkNotNull(
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), args, null),
        ).use { it.moveToFirst() }
        val started = CompletableDeferred<Uri>()
        val writer = async {
            store.save(original, CloudRestoreDestination.GALLERY, {}) { stream ->
                stream.write(1)
                started.complete(Uri.parse(checkNotNull(journal.getString(key, null))))
                awaitCancellation()
            }
        }
        val current = withTimeout(5_000L) { started.await() }
        assertTrue(hasRow(current))
        writer.cancelAndJoin()
        assertTrue(!hasRow(current))
        assertNull(journal.getString(key, null))

        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val interrupted = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/GalliPick/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            assertTrue(journal.edit().putString(key, interrupted.toString()).commit())
            CloudRestoreStore(context).recoverIncomplete()
            assertTrue(!hasRow(interrupted))
            assertNull(journal.getString(key, null))
        } finally {
            resolver.delete(interrupted, null, null)
        }
    }

    @Test fun vaultExportRequiresFreshUnlockConsentAndAnExplicitFolder() = runBlocking {
        checkVaultExport(VaultOutcome.SAVED)
        checkVaultExport(VaultOutcome.BAD_PASSWORD)
    }

    @Test fun vaultExportDiscardsPendingCopiesOnIntegrityLockAndAccountFailures() = runBlocking {
        checkVaultExport(VaultOutcome.CORRUPT_BYTES)
        checkVaultExport(VaultOutcome.SESSION_REVOKED)
        checkVaultExport(VaultOutcome.SCREEN_LOCKED)
        checkVaultExport(VaultOutcome.ACCOUNT_CHANGED)
    }

    private enum class VaultOutcome { SAVED, BAD_PASSWORD, CORRUPT_BYTES, SESSION_REVOKED, SCREEN_LOCKED, ACCOUNT_CHANGED }

    private suspend fun checkVaultExport(outcome: VaultOutcome) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open("preview-baseline.mp4").use { it.readBytes() }
        val hash = MediaHasher.sha256(bytes.inputStream())
        val size = bytes.size.toLong()
        val name = "gp-export-${System.nanoTime()}.mp4"
        val original = CloudOriginal("$hash-$size", name, mime, size, hash, 1_700_000_000_000L)
        val calls = ArrayDeque<Request>()
        val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity(uid, null, null))
        var currentUid: String? = uid
        var unlocked = true
        fun backup(token: () -> String) = CloudBackup(context, account, { currentUid }, { auth },
            scriptedTransport(calls, token))
        val source = backup {
            if (!unlocked) failBackup(CloudBackupResult.TEST_ACCESS_REQUIRED)
            "o".repeat(43)
        }
        val vault = CloudSecretVault(scriptedTransport(calls), { auth }, ::backup)
        val destination = CloudRestoreDestination.DOWNLOADS
        val password = "example-only"
        suspend fun reject(expected: CloudBackupResult, attempt: suspend () -> Unit) {
            val failure = runCatching { attempt() }.exceptionOrNull()
            assertEquals(expected, (failure as? CloudBackupException)?.result)
            assertTrue(calls.isEmpty())
        }
        reject(CloudBackupResult.UNSUPPORTED_MEDIA) { source.restore(original, uid) }
        reject(CloudBackupResult.TEST_ACCESS_REQUIRED) {
            source.exportVaultOriginal(original, uid, vault, password, destination, false)
        }
        reject(CloudBackupResult.TEST_ACCESS_REQUIRED) {
            source.exportVaultOriginal(original, uid, vault, password, null, true)
        }
        reject(CloudBackupResult.TEST_ACCESS_REQUIRED) {
            source.exportVaultOriginal(original, uid, vault, "", destination, true)
        }

        val fresh = "n".repeat(43)
        val endpoint = "$callableEndpoint/secretCloud"
        val forbidden = HttpURLConnection.HTTP_FORBIDDEN
        calls.addLast(Request(endpoint, "POST", result("token" to fresh, "expiresInMs" to 60_000L),
            status = if (outcome == VaultOutcome.BAD_PASSWORD) forbidden else 200, protocolVersion = 1) {
            assertEquals("unlock", it.getString("action"))
            assertEquals(password, it.getString("password"))
        })
        val closed = CompletableDeferred<Unit>()
        if (outcome != VaultOutcome.BAD_PASSWORD) {
            val prefix = backupOwnerObjectPrefix(uid, CloudBackupNamespace.DEVELOPMENT, privateVault = true)
            val generation = "12345"
            val url = "https://storage.googleapis.com/$storageBucket/$prefix/${original.uploadId}" +
                "?generation=$generation&X-Goog-Algorithm=GOOG4-RSA-SHA256" +
                "&X-Goog-Credential=fixture&X-Goog-Date=20261208T000000Z&X-Goog-Expires=120" +
                "&X-Goog-SignedHeaders=host&X-Goog-Signature=${"a".repeat(128)}"
            fun downloadGrant(final: Boolean) = Request(endpoint, "POST", result(
                "uploadId" to original.uploadId, "displayName" to name, "mimeType" to mime,
                "sizeBytes" to size, "sha256" to hash, "downloadUrl" to url, "generation" to generation,
            ), status = if (final && outcome == VaultOutcome.SESSION_REVOKED) forbidden else 200,
                protocolVersion = 1) {
                assertEquals("getBackupDownload", it.getString("action"))
                assertEquals(original.uploadId, it.getString("uploadId"))
                assertEquals(fresh, it.getString("token"))
                if (final && outcome == VaultOutcome.SCREEN_LOCKED) unlocked = false
                if (final && outcome == VaultOutcome.ACCOUNT_CHANGED) currentUid = null
            }
            calls.addLast(downloadGrant(final = false))
            val received = if (outcome == VaultOutcome.CORRUPT_BYTES) bytes.reversedArray() else bytes
            calls.addLast(Request(url, "GET", headers = mapOf("Accept-Encoding" to "identity"),
                responseHeaders = mapOf("Content-Length" to "$size", "x-goog-generation" to generation),
                responseBytes = received))
            if (outcome != VaultOutcome.CORRUPT_BYTES) calls.addLast(downloadGrant(final = true))
            calls.addLast(Request(endpoint, "POST", result("locked" to true), protocolVersion = 1) {
                assertEquals("lock", it.getString("action"))
                assertEquals(fresh, it.getString("token"))
                closed.complete(Unit)
            })
        }

        val exported = runCatching { source.exportVaultOriginal(original, uid, vault, password, destination, true) }
        val resolver = context.contentResolver
        try {
            if (outcome != VaultOutcome.BAD_PASSWORD) withTimeout(5_000L) { closed.await() }
            assertTrue(calls.isEmpty())
            val expectedFailure = when (outcome) {
                VaultOutcome.SAVED -> null
                VaultOutcome.CORRUPT_BYTES -> CloudBackupResult.INTEGRITY_ERROR
                VaultOutcome.ACCOUNT_CHANGED -> CloudBackupResult.ACCOUNT_CHANGED
                else -> CloudBackupResult.TEST_ACCESS_REQUIRED
            }
            if (expectedFailure != null) {
                assertEquals(expectedFailure, (exported.exceptionOrNull() as? CloudBackupException)?.result)
            } else {
                val uri = exported.getOrThrow()
                assertArrayEquals(bytes, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                // A crash after publication but before clearing the journal must not delete the copy.
                val journal = context.getSharedPreferences("cloud_restore", Context.MODE_PRIVATE)
                assertTrue(journal.edit().putString("pending_media_uri", uri.toString()).commit())
                CloudRestoreStore(context).recoverIncomplete()
                assertNull(journal.getString("pending_media_uri", null))
            }
            val query = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(name))
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val columns = arrayOf(MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.RELATIVE_PATH)
            checkNotNull(resolver.query(collection, columns, query, null)).use { cursor ->
                assertEquals(if (outcome == VaultOutcome.SAVED) 1 else 0, cursor.count)
                if (cursor.moveToFirst()) {
                    assertEquals(0, cursor.getInt(0))
                    assertEquals("Download/GalliPick/", cursor.getString(1))
                }
            }
        } finally {
            exported.getOrNull()?.let { resolver.delete(it, null, null) }
        }
    }

    private suspend fun verifyOrdinaryMedia(name: String, mimeType: String, bytes: ByteArray) {
        val namespace = CloudBackupNamespace.PRODUCTION
        val size = bytes.size.toLong()
        assertTrue(size in 1..CLOUD_BACKUP_MAX_BYTES)
        val sha256 = MediaHasher.sha256(bytes.inputStream())
        val uploadId = "$sha256-$size"
        val ownerHash = MediaHasher.sha256(uid.byteInputStream())
        val objectRoot = "https://storage.googleapis.com/$storageBucket/${namespace.objectPrefix}/$ownerHash"
        val objectUrl = "$objectRoot/$uploadId"
        val generation = "12345"
        val downloadUrl = "$objectUrl?generation=$generation&X-Goog-Algorithm=GOOG4-RSA-SHA256" +
            "&X-Goog-Credential=fixture&X-Goog-Date=20261208T000000Z&X-Goog-Expires=120" +
            "&X-Goog-SignedHeaders=host&X-Goog-Signature=${"a".repeat(128)}"
        val verifiedAtMs = 1_700_000_000_000L
        val original = CloudOriginal(uploadId, name, mimeType, size, sha256, verifiedAtMs)
        val metadata = JSONObject()
            .put("uploadId", uploadId).put("displayName", name).put("mimeType", mimeType)
            .put("sizeBytes", size).put("sha256", sha256).put("verifiedAtMs", verifiedAtMs)
        val calls = ArrayDeque<Request>()
        val (beginUpload, putUpload, finishUpload) = ordinaryUploadRequests(original, objectUrl, bytes)
        calls.addLast(beginUpload)
        calls.addLast(putUpload)
        calls.addLast(Request("$callableEndpoint/listBackups", "POST", result("items" to JSONArray()),
            protocolVersion = 1) { assertTrue(!it.has("cursor")) })
        calls.addLast(finishUpload)
        calls.addLast(Request("$callableEndpoint/listBackups", "POST", result("items" to JSONArray().put(metadata)),
            protocolVersion = 1) { assertTrue(!it.has("cursor")) })
        calls.addLast(Request("$callableEndpoint/getBackupDownload", "POST",
            JSONObject().put("result", JSONObject(metadata.toString())
                .put("downloadUrl", downloadUrl).put("generation", generation)).toString(),
            protocolVersion = 1) { assertEquals(uploadId, it.getString("uploadId")) })
        if (mimeType == mime) {
            calls.addLast(Request(downloadUrl, "GET", status = HttpURLConnection.HTTP_PARTIAL,
                headers = mapOf("Range" to "bytes=0-0", "Accept-Encoding" to "identity"),
                responseHeaders = mapOf("Content-Range" to "bytes 0-0/$size", "Content-Length" to "1",
                    "x-goog-generation" to generation), responseBytes = bytes.copyOf(1)))
        }
        calls.addLast(Request(downloadUrl, "GET", headers = mapOf("Accept-Encoding" to "identity"),
            responseHeaders = mapOf("Content-Length" to size.toString(), "x-goog-generation" to generation),
            responseBytes = bytes))

        val transport = scriptedTransport(calls)
        val target = checkNotNull(transport.begin(uid, auth, sha256, size, mimeType, name, namespace = namespace))
        assertEquals(uploadId, target.id)
        bytes.inputStream().use { transport.put(target, it, size, wifiNetwork = null) {} }
        assertTrue(transport.listOriginals(auth, namespace).isEmpty())
        transport.finish(uploadId, auth, namespace)
        val listed = transport.listOriginals(auth, namespace).single()
        assertEquals(original, listed)
        val download = transport.getDownload(uid, auth, listed, namespace)
        if (mimeType == mime) transport.verifyVideoRange(download, listed) {}
        val restored = ByteArrayOutputStream()
        transport.download(download, listed, restored) {}
        assertArrayEquals(bytes, restored.toByteArray())
        if (mimeType == "image/jpeg") {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val clip = instrumentation.context.assets.open("preview-baseline.mp4").use { it.readBytes() }
            val clipHash = MediaHasher.sha256(clip.inputStream())
            val clipId = "$clipHash-${clip.size}"
            val clipName = "gallipick-preview-upload-${System.nanoTime()}.mp4"
            val video = CloudOriginal(clipId, clipName, mime, clip.size.toLong(), clipHash, verifiedAtMs)
            val (beginVideo, putVideo, finishVideo) = ordinaryUploadRequests(video, "$objectRoot/$clipId", clip)
            calls.addLast(beginVideo)
            calls.addLast(putVideo)
            calls.addLast(Request("$callableEndpoint/getBackupDownload", "POST",
                JSONObject().put("result", JSONObject(metadata.toString())
                    .put("downloadUrl", downloadUrl).put("generation", generation)).toString(),
                protocolVersion = 1) { assertEquals(uploadId, it.getString("uploadId")) })
            calls.addLast(Request(downloadUrl, "GET", headers = mapOf("Accept-Encoding" to "identity"),
                responseHeaders = mapOf("Content-Length" to size.toString(), "x-goog-generation" to generation),
                responseBytes = bytes))
            calls.addLast(finishVideo)
            val product = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
            val access = CloudBackupAccessState(currentUid = { uid }).apply {
                observe(uid, CloudBillingPlan(enabled = true, products = listOf(product), activeProductId = product.productId,
                    activeBasePlanId = product.basePlanId, quotaBytes = product.quotaBytes,
                    expiresAtMs = Long.MAX_VALUE, testPurchasesOnly = false,
                    uploadAllowed = true, backupAvailable = true, maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
                    backupObjectPrefix = namespace.objectPrefix, cloudReadAllowed = true))
            }
            val context = instrumentation.targetContext
            val resolver = context.contentResolver
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val localUri = checkNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, clipName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/GalliPick_TEST/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                checkNotNull(resolver.openOutputStream(localUri)).use { it.write(clip) }
                assertEquals(1, resolver.update(localUri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                val item = checkNotNull(MediaStoreReader(context).current(localUri.toString()))
                val previewStarted = CompletableDeferred<Unit>()
                val uploadAwaitingVerification = CompletableDeferred<Unit>()
                val allowPreview = CompletableDeferred<Unit>()
                val allowVerification = CompletableDeferred<Unit>()
                var tokenRequests = 0
                val backup = CloudBackup(context, MutableStateFlow(CloudAccountIdentity(uid, null, null)), { uid }, {
                    when (++tokenRequests) {
                        1 -> {
                            previewStarted.complete(Unit)
                            allowPreview.await()
                        }
                        3 -> {
                            uploadAwaitingVerification.complete(Unit)
                            allowVerification.await()
                        }
                    }
                    auth
                }, transport, access)
                assertTrue(backup.accessFor(uid)?.allowsUpload(System.currentTimeMillis()) == true)
                coroutineScope {
                    val preview = async { backup.previewPhoto(listed, uid) }
                    withTimeout(15_000L) { previewStarted.await() }
                    val upload = async { backup.upload(item, uid) }
                    withTimeout(15_000L) {
                        select<Unit> {
                            uploadAwaitingVerification.onAwait { }
                            upload.onAwait { error("Upload stopped before verification while preview was active: $it") }
                        }
                    }
                    allowPreview.complete(Unit)
                    val bitmap = withTimeout(15_000L) { preview.await() }
                    try {
                        assertEquals(16, bitmap.width)
                        assertEquals(12, bitmap.height)
                        val pixel = bitmap.getPixel(8, 6)
                        assertTrue(Color.blue(pixel) > 200 && Color.red(pixel) < 30 && Color.green(pixel) < 30)
                    } finally {
                        bitmap.recycle()
                    }
                    assertTrue("The upload must still be active when preview finishes", upload.isActive)
                    allowVerification.complete(Unit)
                    assertEquals(CloudBackupResult.VERIFIED, withTimeout(15_000L) { upload.await() })
                    assertEquals(clipId, backup.verifiedGalleryUploads.value.single().match.cloudUploadId)
                }
            } finally {
                resolver.delete(localUri, null, null)
            }
        }
        assertTrue("Every scripted request must be used", calls.isEmpty())
    }

    private fun ordinaryUploadRequests(original: CloudOriginal, objectUrl: String, bytes: ByteArray): List<Request> {
        val uploadUrl = "$objectUrl?X-Goog-Signature=fixture"
        val size = original.sizeBytes
        val headers = mapOf(
            "Content-Type" to original.mimeType,
            "x-goog-content-length-range" to "$size,$size",
            "x-goog-if-generation-match" to "0",
        )
        return listOf(
            Request("$callableEndpoint/beginBackup", "POST", result(
                "state" to "UPLOAD", "uploadId" to original.uploadId, "uploadUrl" to uploadUrl,
                "headers" to JSONObject(headers),
            ), protocolVersion = 1) {
                assertEquals(original.displayName, it.getString("displayName"))
                assertEquals(original.mimeType, it.getString("mimeType"))
                assertEquals(size, it.getLong("sizeBytes"))
                assertEquals(original.sha256, it.getString("sha256"))
            },
            Request(uploadUrl, "PUT", size = size, headers = headers,
                digest = MessageDigest.getInstance("SHA-256").digest(bytes)),
            Request("$callableEndpoint/finishBackup", "POST", result("state" to "VERIFIED"),
                protocolVersion = 1) { assertEquals(original.uploadId, it.getString("uploadId")) },
        )
    }

    private fun scriptedTransport(calls: ArrayDeque<Request>, vaultToken: (() -> String)? = null) = CloudBackupTransport(
        vaultSessionToken = vaultToken,
        endpoint = callableEndpoint,
        buckets = setOf(storageBucket),
        productionProtocol = true,
        openConnection = { url, network ->
            assertNull(network)
            val request = calls.removeFirst()
            assertEquals(request.url, url.toExternalForm())
            FixtureConnection(url, request)
        },
    )

    private fun original(): InputStream = object : InputStream() {
        private var position = 0L

        override fun read(): Int {
            if (position == totalBytes) return -1
            return if (position++ < uploadPartBytes) 31 else 32
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position == totalBytes) return -1
            val firstPart = position < uploadPartBytes
            val end = if (firstPart) uploadPartBytes else totalBytes
            val count = minOf(length.toLong(), end - position).toInt()
            buffer.fill(if (firstPart) 31.toByte() else 32.toByte(), offset, offset + count)
            position += count
            return count
        }
    }

    private fun repeatedDigest(value: Int, size: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(64 * 1024) { value.toByte() }
        var remaining = size
        while (remaining > 0L) {
            val count = minOf(remaining, bytes.size.toLong()).toInt()
            digest.update(bytes, 0, count)
            remaining -= count
        }
        return digest.digest()
    }

    private class Request(
        val url: String,
        val method: String,
        val response: String = "",
        val status: Int = HttpURLConnection.HTTP_OK,
        val size: Long? = null,
        val headers: Map<String, String> = emptyMap(),
        val digest: ByteArray? = null,
        val responseHeaders: Map<String, String> = emptyMap(),
        val responseBytes: ByteArray? = null,
        val protocolVersion: Int = CLOUD_RESUMABLE_PROTOCOL_VERSION,
        val inspectCallableInput: ((JSONObject) -> Unit)? = null,
    )

    private inner class FixtureConnection(url: URL, private val request: Request) : HttpsURLConnection(url) {
        private val body = request.inspectCallableInput?.let { ByteArrayOutputStream() }
        private val bodyDigest = request.digest?.let { MessageDigest.getInstance("SHA-256") }
        private var written = 0L
        private val sink = object : OutputStream() {
            override fun write(value: Int) {
                body?.write(value)
                bodyDigest?.update(value.toByte())
                written++
            }

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                body?.write(buffer, offset, length)
                bodyDigest?.update(buffer, offset, length)
                written += length
            }
        }

        override fun getOutputStream(): OutputStream = sink
        override fun getInputStream(): InputStream = request.responseBytes?.inputStream() ?: request.response.byteInputStream()

        override fun getHeaderField(name: String?): String? = name?.let(request.responseHeaders::get)

        override fun getResponseCode(): Int {
            assertEquals(request.method, requestMethod)
            assertEquals(request.method != "GET", doOutput)
            if (request.method != "POST") assertNull(getRequestProperty("Authorization"))
            if (doOutput) {
                val fixedLength = if (fixedContentLengthLong >= 0L) fixedContentLengthLong else fixedContentLength.toLong()
                assertEquals(request.size ?: written, fixedLength)
                assertEquals(fixedLength, written)
            }
            request.headers.forEach { (name, value) -> assertEquals(value, getRequestProperty(name)) }
            request.digest?.let { assertArrayEquals(it, checkNotNull(bodyDigest).digest()) }
            request.inspectCallableInput?.let { inspect ->
                assertEquals("Bearer $auth", getRequestProperty("Authorization"))
                val data = JSONObject(checkNotNull(body).toString(Charsets.UTF_8.name())).getJSONObject("data")
                assertEquals(request.protocolVersion, data.getInt("cloudProtocolVersion"))
                inspect(data)
            }
            return request.status
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }

    private class PlaybackRangeConnection(url: URL, private val bytes: ByteArray) : HttpsURLConnection(url) {
        @Volatile var disconnected = false
        private val range get() = getRequestProperty("Range").removePrefix("bytes=").split('-')
        private val first get() = range[0].toInt()
        private val last get() = range[1].toInt()

        override fun getResponseCode(): Int {
            assertEquals("GET", requestMethod)
            assertEquals("identity", getRequestProperty("Accept-Encoding"))
            assertTrue(first in bytes.indices && last in first until bytes.size)
            return HttpURLConnection.HTTP_PARTIAL
        }

        override fun getHeaderField(name: String?): String? = when (name) {
            "Content-Range" -> "bytes $first-$last/${bytes.size}"
            "Content-Length" -> (last - first + 1).toString()
            "x-goog-generation" -> "12345"
            else -> null
        }

        override fun getInputStream(): InputStream = bytes.inputStream(first, last - first + 1)
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }

    private fun result(vararg fields: Pair<String, Any>): String =
        JSONObject().put("result", JSONObject(fields.toMap())).toString()
}
