package com.hebi.gallipick.data.cloud

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.hebi.gallipick.ui.TextAction
import com.hebi.gallipick.ui.rememberCloudManualUpload
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val backup = CloudBackup(context, backend.account, { uid }, { error("No real tokens") },
            CloudBackupTransport(callableEndpoint, setOf(storageBucket)))
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend), backupTransport = backup, getGoogleIdToken = { "" },
        )
        val owner = CloudManualUploadOwner(uid, CloudBackupNamespace.DEVELOPMENT)
        val item = MediaItem("content://media/video/1", 1, "external", "fixture.mp4", MediaKind.VIDEO, mime,
            "Movies/", totalBytes, 1920, 1080, 500, 0, 0, 0)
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
        override fun getInputStream(): InputStream = request.response.byteInputStream()

        override fun getResponseCode(): Int {
            assertEquals(request.method, requestMethod)
            assertTrue(doOutput)
            if (request.method == "PUT") assertNull(getRequestProperty("Authorization"))
            val fixedLength = if (fixedContentLengthLong >= 0L) fixedContentLengthLong else fixedContentLength.toLong()
            assertEquals(request.size ?: written, fixedLength)
            assertEquals(fixedLength, written)
            request.headers.forEach { (name, value) -> assertEquals(value, getRequestProperty(name)) }
            request.digest?.let { assertArrayEquals(it, checkNotNull(bodyDigest).digest()) }
            request.inspectCallableInput?.let { inspect ->
                assertEquals("Bearer $auth", getRequestProperty("Authorization"))
                val data = JSONObject(checkNotNull(body).toString(Charsets.UTF_8.name())).getJSONObject("data")
                assertEquals(CLOUD_RESUMABLE_PROTOCOL_VERSION, data.getInt("cloudProtocolVersion"))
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
