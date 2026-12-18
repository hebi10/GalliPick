package com.hebi.gallipick.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.hebi.gallipick.domain.MediaItem
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class TreeBackupFolder(parentId: String, private val requestedName: String) {
    private val existing = hashSetOf(parentId)

    fun record(id: String, name: String) {
        check(id.isNotBlank() && name.isNotBlank() && !name.equals(requestedName, ignoreCase = true))
        existing.add(id)
    }

    fun requireNew(id: String, name: String, size: Long?) {
        check(id.isNotBlank() && id !in existing && name == requestedName && size == 0L)
    }
}

/** Only write a newly created, empty document. Never delete an ambiguous provider result. */
internal suspend fun backupToTree(
    context: Context,
    tree: Uri,
    name: String,
    item: MediaItem,
    source: InputStream,
): Unit = withContext(Dispatchers.IO) {
    require(tree.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(tree))
    require(name.isNotBlank() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it.isISOControl() })
    require(item.sizeBytes > 0 && item.mimeType != Document.MIME_TYPE_DIR)
    val resolver = context.contentResolver
    val parentId = DocumentsContract.getTreeDocumentId(tree)
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
    val folder = TreeBackupFolder(parentId, name)
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
    checkNotNull(resolver.query(children, columns, null, null, null)).use { rows ->
        check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
        check(!rows.extras.containsKey(DocumentsContract.EXTRA_ERROR))
        check(rows.extras.getInt(ContentResolver.EXTRA_TOTAL_COUNT, -1) <= rows.count)
        val idColumn = rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
        val nameColumn = rows.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
        while (rows.moveToNext()) {
            ensureActive()
            folder.record(rows.getString(idColumn), rows.getString(nameColumn))
        }
    }

    ensureActive()
    val created = checkNotNull(DocumentsContract.createDocument(resolver, parent, item.mimeType, name))
    val id = requireNewTreeUri(tree, Uri.parse(item.uri), created)
    val metadata = columns + arrayOf(Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
    checkNotNull(resolver.query(created, metadata, null, null, null)).use { row ->
        check(row.count == 1 && row.moveToFirst())
        check(row.getString(row.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) == id)
        check(row.getString(row.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)) != Document.MIME_TYPE_DIR)
        val size = row.getColumnIndexOrThrow(Document.COLUMN_SIZE)
        folder.requireNew(id, row.getString(row.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)),
            if (row.isNull(size)) null else row.getLong(size))
    }
    // Require a seekable, empty file and never open it in a truncating mode.
    checkNotNull(resolver.openInputStream(created)).use { check(it.read() == -1) }
    writeTreeBackup(source, item.sizeBytes,
        open = {
            val fd = checkNotNull(resolver.openFileDescriptor(created, "rw"))
            try {
                check(fd.statSize == 0L)
                ParcelFileDescriptor.AutoCloseOutputStream(fd)
            } catch (error: Throwable) {
                fd.close()
                throw error
            }
        },
        reopen = { checkNotNull(resolver.openInputStream(created)) })
}

internal fun requireNewTreeUri(tree: Uri, original: Uri, created: Uri): String {
    check(created != original && created != tree)
    val id = DocumentsContract.getDocumentId(created)
    check(created == DocumentsContract.buildDocumentUriUsingTree(tree, id))
    check(id != DocumentsContract.getTreeDocumentId(tree))
    if (original.authority == created.authority) {
        check(DocumentsContract.getDocumentId(original) != id)
    }
    return id
}

internal suspend fun writeTreeBackup(
    source: InputStream,
    expected: Long,
    open: () -> OutputStream,
    reopen: () -> InputStream,
) {
    currentCoroutineContext().ensureActive()
    val written = open().use { out -> source.copyDigest(expected, out) }
    currentCoroutineContext().ensureActive()
    val saved = reopen().use { it.copyDigest(expected) }
    check(written.contentEquals(saved))
    currentCoroutineContext().ensureActive()
}
