package com.hebi.gallipick.data

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VerifiedCopyTest {
    @Test fun digestDescribesAllWrittenBytes() = runBlocking {
        val source = ByteArray(300_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        val digest = source.inputStream().copyDigest(source.size.toLong(), out)
        assertArrayEquals(source, out.toByteArray())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(source), digest)
    }

    @Test fun rejectsShortOrExtendedStreams() = runBlocking {
        for (expected in listOf(0L, 2L, 4L)) {
            assertTrue(runCatching { "abc".byteInputStream().copyDigest(expected) }.isFailure)
        }
    }

    @Test fun onlySmallerNonemptyResultsCanBeSaved() {
        assertTrue(smallerCopy(9, 10))
        for (bytes in listOf(-1L, 0L, 10L, 12L)) assertFalse(smallerCopy(bytes, 10))
    }
}
