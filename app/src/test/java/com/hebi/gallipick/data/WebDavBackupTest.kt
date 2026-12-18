package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** No sockets or credentials. Both HTTPS exchanges are in-memory fixtures. */
class WebDavBackupTest {
    private val folder = "https://nas.invalid:5006/dav/album"
    private val name = "GP_90d6d2c0-a5c3-4821-ad48-48d99053ad31.jpg"
    private val item = MediaItem(
        "content://images/1", 1, "primary", "personal.jpg", MediaKind.PHOTO, "image/jpeg",
        "Pictures/", 4, 100, 100, 0, 1, 1, 1,
    )
    private val exchanges = mutableListOf<Fixture>()

    @Test fun acceptsOnlyExplicitHttpsFoldersWithoutCredentialsOrQuery() {
        assertTrue(validWebDavFolder(folder))
        assertTrue(validWebDavFolder("https://192.168.1.20:8443/사진%20폴더/"))
        for (invalid in listOf("", "http://nas.invalid", "file:///cache", "https://name@nas.invalid/dav",
            "https:///dav", "https://nas.invalid:99999/dav", "$folder?key=value", "$folder#part",
            "$folder/../other", "$folder/%2E%2E/other", "$folder/%2fother", "$folder/%0aother")) {
            assertFalse(validWebDavFolder(invalid))
        }
    }

    @Test fun createsOnlyANewObjectAndReadsItBackWithoutRedirectsOrCaching() = runBlocking {
        transfer()
        assertEquals(listOf("PUT", "GET"), exchanges.map { it.requestMethod })
        assertEquals("*", exchanges.first().getRequestProperty("If-None-Match"))
        assertEquals("data", exchanges.first().sent.toString("UTF-8"))
        for (request in exchanges) {
            assertEquals("$folder/$name", request.url.toString())
            assertTrue(request.getRequestProperty("Authorization").startsWith("Basic "))
            assertFalse(request.instanceFollowRedirects)
            assertFalse(request.useCaches)
            assertTrue(request.connectTimeout > 0 && request.readTimeout > 0)
            assertTrue(request.closed)
        }
    }

    @Test fun unexpectedPutAndGetStatusesOrWrongBytesNeverPassVerification() = runBlocking {
        for (status in listOf(200, 204, 301, 307, 401, 412)) {
            exchanges.clear()
            assertTrue(runCatching { transfer(putStatus = status) }.isFailure)
            assertTrue(exchanges.single().closed)
        }
        for (status in listOf(206, 302, 403)) {
            assertTrue(runCatching { transfer(getStatus = status) }.isFailure)
        }
        for (bad in listOf("dat", "other", "xxxx")) {
            assertTrue(runCatching { transfer(readBack = bad) }.isFailure)
        }
        assertTrue(exchanges.all { it.closed })
    }

    @Test fun rejectsAmbiguousDestinationAndInvalidSourceOrCredentials() = runBlocking {
        for (file in listOf("../x", "name/other", "name%2f.ext", "name?other", "a#x")) {
            assertTrue(runCatching { transfer(file = file) }.isFailure)
        }
        assertTrue(runCatching { transfer(user = "a:b") }.isFailure)
        assertTrue(exchanges.isEmpty())
        assertTrue(runCatching { transfer(body = "short") }.isFailure)
        assertTrue(exchanges.single().closed)
    }

    @Test fun cancellationDisconnectsAndTransportErrorsDoNotLeakDetails() = runBlocking {
        val failure = runCatching { transfer(error = IOException("private detail")) }.exceptionOrNull()
        assertTrue(failure is IOException && failure.cause == null && !failure.message.orEmpty().contains("private"))
        val cancelled = runCatching { transfer(error = CancellationException()) }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertTrue(exchanges.all { it.closed })
    }

    private suspend fun transfer(
        putStatus: Int = 201, getStatus: Int = 200, readBack: String = "data",
        file: String = name, user: String = "fixture", body: String = "data", error: Exception? = null,
    ) {
        var put = true
        transferWebDav(folder, user, "fixture", file, item, body.byteInputStream()) { target ->
            Fixture(target, if (put) putStatus else getStatus, readBack, error).also {
                exchanges += it
                put = false
            }
        }
    }

    private class Fixture(url: URL, val status: Int, val bytes: String, val failure: Exception?) :
        HttpsURLConnection(url) {
        val sent = ByteArrayOutputStream()
        var closed = false
        override fun getOutputStream() = sent
        override fun getInputStream() = bytes.byteInputStream()
        override fun getResponseCode(): Int = failure?.let { throw it } ?: status
        override fun disconnect() { closed = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
