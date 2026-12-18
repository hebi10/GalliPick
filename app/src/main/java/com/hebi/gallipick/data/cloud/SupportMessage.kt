package com.hebi.gallipick.data.cloud

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val SUPPORT_MESSAGE_LIMIT = 2_000
private val emailLocal = Regex("[A-Za-z0-9._%+-]{1,64}")
private val emailHost = Regex("""(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,63}""")
private val supportReceipt = Regex("GP-[0-9A-F]{20}")

internal fun validSupportDraft(message: String, replyEmail: String?): Boolean {
    if (message.isBlank() || message.length > SUPPORT_MESSAGE_LIMIT) return false
    return replyEmail == null || validSupportEmail(replyEmail)
}

internal fun validSupportEmail(replyEmail: String): Boolean {
    if (replyEmail.length > 254 || '@' !in replyEmail) return false
    val local = replyEmail.substringBefore('@')
    return local.matches(emailLocal) && !local.startsWith('.') && !local.endsWith('.') && ".." !in local &&
        replyEmail.substringAfter('@').matches(emailHost)
}

// A regular class avoids placing the message and contact address in generated toString output.
internal class SupportMessage(
    val requestId: String,
    val topic: String,
    val message: String,
    val replyEmail: String?,
)

internal sealed interface SupportResult {
    class Accepted(val receiptId: String) : SupportResult
    enum class Error : SupportResult { OFFLINE, UNCERTAIN, INVALID, CONFLICT, LIMIT, UNAVAILABLE }
}

internal fun interface SupportSender {
    suspend fun send(inquiry: SupportMessage): SupportResult
}

/** Do not reuse the authenticated backup or callable client, even for a signed-in user. */
internal class FirebaseSupportSender(
    runtime: CloudRuntimeTarget,
    private val appCheckToken: suspend () -> String?,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) : SupportSender {
    private val destination = URL(runtime.functionsEndpoint + "/submitSupportInquiry")

    override suspend fun send(inquiry: SupportMessage): SupportResult {
        if (!validSupportDraft(inquiry.message, inquiry.replyEmail)) return SupportResult.Error.INVALID
        val proof = try {
            appCheckToken()?.takeIf { it.isNotBlank() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } ?: return SupportResult.Error.UNAVAILABLE

        return withContext(Dispatchers.IO) {
            val bytes = JSONObject().apply {
                put("requestId", inquiry.requestId)
                put("topic", inquiry.topic)
                put("message", inquiry.message.trim())
                inquiry.replyEmail?.let { put("replyEmail", it) }
            }.toString().toByteArray(Charsets.UTF_8)
            suspendCancellableCoroutine { continuation ->
                var written = false
                var pending: HttpsURLConnection? = null
                val result = try {
                    val http = open(destination)
                    pending = http
                    continuation.invokeOnCancellation { http.disconnect() }
                    http.connectTimeout = 10_000
                    http.readTimeout = 30_000
                    http.instanceFollowRedirects = false
                    http.useCaches = false
                    http.requestMethod = "POST"
                    http.doOutput = true
                    http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    http.setRequestProperty("X-Firebase-AppCheck", proof)
                    http.setFixedLengthStreamingMode(bytes.size)
                    continuation.context.ensureActive()
                    http.outputStream.use {
                        continuation.context.ensureActive()
                        written = true
                        it.write(bytes)
                    }
                    readResponse(http)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    if (written) SupportResult.Error.UNCERTAIN else SupportResult.Error.OFFLINE
                } finally {
                    pending?.disconnect()
                }
                if (continuation.isActive) continuation.resumeWith(Result.success(result))
            }
        }
    }

    private fun readResponse(connection: HttpsURLConnection): SupportResult = when (connection.responseCode) {
        200 -> {
            val body = connection.inputStream.use { input ->
                val bytes = ByteArray(1025)
                var n = 0
                while (n < bytes.size) {
                    val count = input.read(bytes, n, bytes.size - n)
                    if (count < 0) break
                    n += count
                }
                if (n == bytes.size) null else String(bytes, 0, n, Charsets.UTF_8)
            }
            val receipt = body?.let { JSONObject(it).optString("receiptId") }
            if (receipt != null && supportReceipt.matches(receipt)) SupportResult.Accepted(receipt)
            else SupportResult.Error.UNCERTAIN
        }
        400 -> SupportResult.Error.INVALID
        409 -> SupportResult.Error.CONFLICT
        429 -> SupportResult.Error.LIMIT
        401, 403, 404, 503 -> SupportResult.Error.UNAVAILABLE
        else -> SupportResult.Error.UNCERTAIN
    }
}
