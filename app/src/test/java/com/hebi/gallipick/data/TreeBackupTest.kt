package com.hebi.gallipick.data

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeBackupTest {
    @Test fun rejectsConflictingNameReusedIdAndNonemptyTargets() {
        val folder = TreeBackupFolder("parent", "backup.jpg")
        folder.record("old", "different.jpg")
        assertTrue(runCatching { folder.record("other", "BACKUP.jpg") }.isFailure)
        for (id in listOf("", "parent", "old")) {
            assertTrue(runCatching { folder.requireNew(id, "backup.jpg", 0L) }.isFailure)
        }
        assertTrue(runCatching { folder.requireNew("new", "different.jpg", 0L) }.isFailure)
        assertTrue(runCatching { folder.requireNew("new", "backup.jpg", 1L) }.isFailure)
        assertTrue(runCatching { folder.requireNew("new", "backup.jpg", null) }.isFailure)
        folder.requireNew("new", "backup.jpg", 0L)
    }

    @Test fun reopensAfterClosingOutputAndKeepsTheSourceOpen() = runBlocking {
        var sourceClosed = false
        var outputClosed = false
        val bytes = ByteArray(150_000) { it.toByte() }
        val source = object : java.io.ByteArrayInputStream(bytes) {
            override fun close() { sourceClosed = true }
        }
        val out = object : ByteArrayOutputStream() {
            override fun close() { outputClosed = true }
        }
        writeTreeBackup(source, bytes.size.toLong(), { out }) {
            check(outputClosed)
            out.toByteArray().inputStream()
        }
        assertArrayEquals(bytes, out.toByteArray())
        assertFalse(sourceClosed)
    }

    @Test fun rejectsCorruptReadbackAndPartialWrites() = runBlocking {
        for (result in listOf("abd", "ab", "abcd")) {
            val failure = runCatching {
                writeTreeBackup("abc".byteInputStream(), 3, { ByteArrayOutputStream() }) { result.byteInputStream() }
            }
            assertTrue(failure.isFailure)
        }
    }
}
