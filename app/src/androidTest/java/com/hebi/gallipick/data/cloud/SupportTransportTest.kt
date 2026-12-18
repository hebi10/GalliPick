package com.hebi.gallipick.data.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupportTransportTest {
    private val runtime = requireNotNull(cloudRuntimeFor("gallipick-dev"))
    private val id = "b1182817-8087-4d8a-901e-d8fb4657180b"
    private val anonymous = SupportMessage(id, "CLOUD_ACCOUNT", "앱에서 문의합니다.", null)

    @Test fun sendsOnlyExplicitFieldsAndAttestation() = runBlocking {
        val http = Capture()
        val sender = FirebaseSupportSender(runtime, { "app-verification" }) { url ->
            assertEquals(runtime.functionsEndpoint + "/submitSupportInquiry", url.toString())
            http
        }
        val receipt = sender.send(anonymous) as SupportResult.Accepted
        assertEquals("GP-1234567890ABCDEF1234", receipt.receiptId)
        assertFalse(http.instanceFollowRedirects)
        assertNull(http.getRequestProperty("Authorization"))
        assertEquals("app-verification", http.getRequestProperty("X-Firebase-AppCheck"))
        val json = JSONObject(http.body.toString("UTF-8"))
        assertEquals(setOf("requestId", "topic", "message"), json.keys().asSequence().toSet())
        assertEquals(id, json.getString("requestId"))
        assertEquals("CLOUD_ACCOUNT", json.getString("topic"))
        assertEquals("앱에서 문의합니다.", json.getString("message"))
        assertTrue(http.closed)
    }

    @Test fun replyEmailOnlyWhenRequestedAndInvalidReceiptsAreNotAccepted() = runBlocking {
        val http = Capture(response = "{}")
        val sender = FirebaseSupportSender(runtime, { "app-verification" }) { http }
        val result = sender.send(SupportMessage(id, "BILLING", "문의", "test@example.org"))
        assertEquals(SupportResult.Error.UNCERTAIN, result)
        assertEquals("test@example.org", JSONObject(http.body.toString("UTF-8")).getString("replyEmail"))
    }

    @Test fun failsClosedWhenAttestationIsMissingAndLimitsCanBeRetried() = runBlocking {
        val noCheck = FirebaseSupportSender(runtime, { null }) { error("No HTTP without attestation") }
        assertEquals(SupportResult.Error.UNAVAILABLE, noCheck.send(anonymous))
        for ((code, expected) in listOf(
            403 to SupportResult.Error.UNAVAILABLE, 409 to SupportResult.Error.CONFLICT,
            429 to SupportResult.Error.LIMIT,
            503 to SupportResult.Error.UNAVAILABLE, 500 to SupportResult.Error.UNCERTAIN,
            400 to SupportResult.Error.INVALID,
        )) {
            val sender = FirebaseSupportSender(runtime, { "app-verification" }) { Capture(code) }
            assertEquals(expected, sender.send(anonymous))
        }
    }

    private class Capture(
        private val status: Int = 200,
        private val response: String = """{"receiptId":"GP-1234567890ABCDEF1234"}""",
    ) : HttpsURLConnection(URL("https://example.invalid")) {
        val body = ByteArrayOutputStream()
        var closed = false
        override fun getOutputStream() = body
        override fun getResponseCode() = status
        override fun getInputStream() = response.byteInputStream()
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
