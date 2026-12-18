package com.hebi.gallipick.data

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read exactly the declared bytes. A provider may return a partial stream or append data. */
internal suspend fun InputStream.copyDigest(expected: Long, target: OutputStream? = null): ByteArray {
    require(expected > 0)
    var remaining = expected
    val sha = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = read(buffer)
        if (read < 0) break
        check(read > 0 && read <= remaining)
        sha.update(buffer, 0, read)
        target?.write(buffer, 0, read)
        remaining -= read
    }
    check(remaining == 0L)
    return sha.digest()
}
