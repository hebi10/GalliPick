package com.hebi.gallipick.data.cloud

import android.graphics.Bitmap
import android.graphics.Color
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
                CompositionLocalProvider(LocalCloudManualUpload provides manualUpload) {
                    CloudScreen(connection) { route ->
                        if (route == CloudRoute.BACKUP) {
                            TextAction("전송 시작", {
                                manualUpload.start(owner, item, onVerified = { verified.complete(Unit) }) { _, phase ->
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

    private suspend fun verifyOrdinaryMedia(name: String, mimeType: String, bytes: ByteArray) {
        val namespace = CloudBackupNamespace.PRODUCTION
        val size = bytes.size.toLong()
        assertTrue(size in 1..CLOUD_BACKUP_MAX_BYTES)
        val sha256 = MediaHasher.sha256(bytes.inputStream())
        val uploadId = "$sha256-$size"
        val ownerHash = MediaHasher.sha256(uid.byteInputStream())
        val objectUrl = "https://storage.googleapis.com/$storageBucket/${namespace.objectPrefix}/$ownerHash/$uploadId"
        val uploadUrl = "$objectUrl?X-Goog-Signature=fixture"
        val generation = "12345"
        val downloadUrl = "$objectUrl?generation=$generation&X-Goog-Algorithm=GOOG4-RSA-SHA256" +
            "&X-Goog-Credential=fixture&X-Goog-Date=20261208T000000Z&X-Goog-Expires=120" +
            "&X-Goog-SignedHeaders=host&X-Goog-Signature=${"a".repeat(128)}"
        val headers = mapOf(
            "Content-Type" to mimeType,
            "x-goog-content-length-range" to "$size,$size",
            "x-goog-if-generation-match" to "0",
        )
        val verifiedAtMs = 1_700_000_000_000L
        val original = CloudOriginal(uploadId, name, mimeType, size, sha256, verifiedAtMs)
        val metadata = JSONObject()
            .put("uploadId", uploadId).put("displayName", name).put("mimeType", mimeType)
            .put("sizeBytes", size).put("sha256", sha256).put("verifiedAtMs", verifiedAtMs)
        val calls = ArrayDeque<Request>()
        calls.addLast(Request("$callableEndpoint/beginBackup", "POST", result(
            "state" to "UPLOAD", "uploadId" to uploadId, "uploadUrl" to uploadUrl, "headers" to JSONObject(headers),
        ), protocolVersion = 1) {
            assertEquals(name, it.getString("displayName"))
            assertEquals(mimeType, it.getString("mimeType"))
            assertEquals(size, it.getLong("sizeBytes"))
            assertEquals(sha256, it.getString("sha256"))
        })
        calls.addLast(Request(uploadUrl, "PUT", status = HttpURLConnection.HTTP_OK, size = size,
            headers = headers, digest = MessageDigest.getInstance("SHA-256").digest(bytes)))
        calls.addLast(Request("$callableEndpoint/listBackups", "POST", result("items" to JSONArray()),
            protocolVersion = 1) { assertTrue(!it.has("cursor")) })
        calls.addLast(Request("$callableEndpoint/finishBackup", "POST", result("state" to "VERIFIED"),
            protocolVersion = 1) { assertEquals(uploadId, it.getString("uploadId")) })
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
        assertTrue("Every scripted request must be used", calls.isEmpty())
    }

    private fun scriptedTransport(calls: ArrayDeque<Request>) = CloudBackupTransport(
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

    private fun result(vararg fields: Pair<String, Any>): String =
        JSONObject().put("result", JSONObject(fields.toMap())).toString()
}
