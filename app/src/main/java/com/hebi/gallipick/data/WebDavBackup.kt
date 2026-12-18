package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val davName = Regex("""[A-Za-z0-9_-]+(?:\.[A-Za-z0-9]+)?""")
private val encodedSeparator = Regex("""%(?:2f|5c|25)""", RegexOption.IGNORE_CASE)

internal fun validWebDavFolder(url: String): Boolean {
    if (url.length !in 1..4096) return false
    val uri = try { URI(url) } catch (_: URISyntaxException) { return false }
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.isOpaque || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.rawAuthority.endsWith(':') || '%' in uri.rawAuthority ||
        (uri.port != -1 && uri.port !in 1..65535)
    ) return false
    return !encodedSeparator.containsMatchIn(uri.rawPath) &&
        uri.path.none { it.isISOControl() || it == '\\' } &&
        uri.path.split('/').none { it == "." || it == ".." }
}

/** The caller owns the local stream and must revalidate the original before reporting success. */
internal suspend fun backupToWebDav(
    url: String, user: String, password: String, name: String, item: MediaItem, source: InputStream,
) = transferWebDav(url, user, password, name, item, source) { it.openConnection() as HttpsURLConnection }

internal suspend fun transferWebDav(
    url: String, user: String, password: String, name: String, item: MediaItem, source: InputStream,
    open: (URL) -> HttpsURLConnection,
) {
    require(validWebDavFolder(url) && name.length in 1..255 && davName.matches(name))
    require(user.isNotBlank() && ':' !in user && user.none { it.isISOControl() })
    require(password.isNotEmpty() && password.none { it.isISOControl() })
    require(!item.isTrashed && item.sizeBytes > 0L)
    // Return only an outcome across the dispatcher boundary. Coroutine stack-trace
    // recovery can otherwise attach a second exception as the cause of a failure.
    val verified = withContext(Dispatchers.IO) {
        try {
            sendAndVerify(url, user, password, name, item, source, open)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ensureActive()
            false
        }
    }
    if (!verified) throw IOException("WebDAV에 새 사본을 저장하고 검증하지 못했습니다.")
}

private suspend fun sendAndVerify(
    url: String, user: String, password: String, name: String, item: MediaItem, source: InputStream,
    open: (URL) -> HttpsURLConnection,
) {
    val target = URI(URI(url).toASCIIString().trimEnd('/') + "/" + name).toURL()
    val credentials = "$user:$password".toByteArray(Charsets.UTF_8)
    val authorization = try {
        "Basic " + Base64.getEncoder().encodeToString(credentials)
    } finally {
        credentials.fill(0)
    }
    withTimeoutOrNull(1_800_000L) {
        ensureActive()
        val uploaded = davExchange(open(target), authorization) { connection ->
            connection.requestMethod = "PUT"
            connection.doOutput = true
            connection.setRequestProperty("If-None-Match", "*")
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(item.sizeBytes)
            val digest = connection.outputStream.use { source.copyDigest(item.sizeBytes, it) }
            ensureActive()
            check(connection.responseCode == HttpURLConnection.HTTP_CREATED)
            digest
        }
        ensureActive()
        val downloaded = davExchange(open(target), authorization) { connection ->
            connection.requestMethod = "GET"
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            connection.inputStream.use { it.copyDigest(item.sizeBytes) }
        }
        ensureActive()
        check(MessageDigest.isEqual(uploaded, downloaded))
    } ?: throw IOException()
}

private suspend fun <T> davExchange(
    connection: HttpsURLConnection,
    authorization: String,
    block: suspend (HttpsURLConnection) -> T,
): T = coroutineScope {
    // Disconnect even when cancellation arrives during a blocking request body write.
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            connection.disconnect()
        }
    }
    try {
        ensureActive()
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.allowUserInteraction = false
        connection.setRequestProperty("Cache-Control", "no-cache, no-store")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Authorization", authorization)
        block(connection)
    } finally {
        closer.cancel()
    }
}
