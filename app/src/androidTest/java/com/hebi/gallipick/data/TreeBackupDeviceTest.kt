package com.hebi.gallipick.data

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TreeBackupDeviceTest {
    @Test fun requiresNewDocumentInsideTheChosenTreeAndRejectsAliasesOfOriginal() {
        val authority = "test.documents"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "folder")
        val other = DocumentsContract.buildTreeDocumentUri(authority, "elsewhere")
        val original = DocumentsContract.buildDocumentUri(authority, "source")
        val created = DocumentsContract.buildDocumentUriUsingTree(tree, "new")
        val media = Uri.parse("content://media/external/images/media/1")
        assertEquals("new", requireNewTreeUri(tree, media, created))
        assertEquals("new", requireNewTreeUri(tree, original, created))
        assertTrue(runCatching { requireNewTreeUri(tree, created, created) }.isFailure)
        for (unsafe in listOf(
            tree, original, media,
            DocumentsContract.buildDocumentUriUsingTree(tree, "folder"),
            DocumentsContract.buildDocumentUriUsingTree(tree, "source"),
            DocumentsContract.buildDocumentUriUsingTree(other, "new"),
            DocumentsContract.buildDocumentUri("different.documents", "new"),
        )) {
            assertTrue(runCatching { requireNewTreeUri(tree, original, unsafe) }.isFailure)
        }
    }
}
