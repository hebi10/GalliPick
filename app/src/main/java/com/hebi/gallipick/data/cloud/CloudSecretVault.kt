package com.hebi.gallipick.data.cloud

import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal fun validVaultPassword(value: String): Boolean =
    value.length in 8..256 && Character.codePointCount(value, 0, value.length) >= 8 &&
        value.toByteArray(Charsets.UTF_8).size <= 256

internal class CloudSecretVault(
    private val control: CloudBackupTransport,
    private val tokenFor: suspend (String) -> String,
    private val openBackup: (() -> String) -> CloudBackup,
) {
    private val lockScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun configured(uid: String): Boolean {
        val response = control.call("secretCloud", tokenFor(uid), JSONObject().put("action", "status"))
        return response.opt("configured") as? Boolean ?: failBackup(CloudBackupResult.FAILED)
    }

    suspend fun unlock(uid: String, password: String, setup: Boolean): CloudSecretSession {
        val request = JSONObject().put("action", if (setup) "setup" else "unlock").put("password", password)
        val accountToken = tokenFor(uid)
        // An in-flight unlock can succeed after the screen stops. Let its caller receive and close the session.
        val response = withContext(NonCancellable) {
            withTimeoutOrNull(UNLOCK_TIMEOUT_MS) { control.call("secretCloud", accountToken, request) }
        } ?: failBackup(CloudBackupResult.NETWORK_ERROR)
        val sessionToken = response.opt("token") as? String ?: failBackup(CloudBackupResult.FAILED)
        val duration = response.optLong("expiresInMs")
        if (!VAULT_TOKEN.matches(sessionToken) || duration !in 1..MAX_SESSION_DURATION_MS) {
            failBackup(CloudBackupResult.FAILED)
        }
        val expiresAt = SystemClock.elapsedRealtime() + duration
        val credential = VaultSessionCredential(sessionToken, expiresAt)
        return CloudSecretSession(openBackup(credential::requireToken), expiresAt) {
            credential.clear()
            // Use the opening account's token even if Firebase has already signed out of that account.
            lockScope.launch {
                val remaining = expiresAt - SystemClock.elapsedRealtime()
                if (remaining <= 0) return@launch
                try {
                    withTimeoutOrNull(minOf(LOCK_TIMEOUT_MS, remaining)) {
                        val lock = JSONObject().put("action", "lock").put("token", sessionToken)
                        control.call("secretCloud", accountToken, lock)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Local access is already closed, and the server session expires automatically.
                }
            }
        }
    }

    private class VaultSessionCredential(initialToken: String, private val expiresAt: Long) {
        @Volatile private var token: String? = initialToken

        fun requireToken(): String {
            if (SystemClock.elapsedRealtime() >= expiresAt) clear()
            return token ?: failBackup(CloudBackupResult.TEST_ACCESS_REQUIRED)
        }

        fun clear() { token = null }
    }

    private companion object {
        val VAULT_TOKEN = Regex("[A-Za-z0-9_-]{43,64}")
        const val MAX_SESSION_DURATION_MS = 20 * 60 * 1000L
        const val UNLOCK_TIMEOUT_MS = 50_000L
        const val LOCK_TIMEOUT_MS = 10_000L
    }
}

internal class CloudSecretSession(
    val backup: CloudBackup,
    val expiresAtElapsedMs: Long,
    close: () -> Unit,
) : Closeable {
    private val closeAction = AtomicReference<(() -> Unit)?>(close)

    override fun close() {
        closeAction.getAndSet(null)?.invoke()
    }
}
