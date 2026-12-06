package org.opentreadecg.app.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class AndroidSafDocumentGateway(private val resolver: ContentResolver) : SafDocumentGateway {
    /** Call with the result of `ACTION_OPEN_DOCUMENT_TREE` so the grant survives restarts. */
    fun persistTreePermission(treeUri: Uri) = resolver.takePersistableUriPermission(
        treeUri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )

    override fun displayName(documentUri: String): String? = try {
        resolver.query(Uri.parse(documentUri), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        // Providers report a deleted document with several exception types, SecurityException included.
        null
    }

    override fun findByName(treeUri: String, fileName: String): String? {
        val tree = Uri.parse(treeUri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val cursor = resolver.query(children, columns, null, null, null)
            ?: throw IOException("Folder cannot be listed")
        return cursor.use {
            while (it.moveToNext()) {
                if (it.getString(1) == fileName && it.getString(2) != Document.MIME_TYPE_DIR) {
                    return@use DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)).toString()
                }
            }
            null
        }
    }

    override fun create(treeUri: String, mimeType: String, fileName: String): String {
        val tree = Uri.parse(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return DocumentsContract.createDocument(resolver, parent, mimeType, fileName)?.toString()
            ?: throw IOException("Document was not created")
    }

    override fun openForOverwrite(documentUri: String): OutputStream =
        resolver.openOutputStream(Uri.parse(documentUri), "wt") ?: throw FileNotFoundException()

    override fun openForRead(documentUri: String): InputStream =
        resolver.openInputStream(Uri.parse(documentUri)) ?: throw FileNotFoundException()

    override fun delete(documentUri: String) {
        DocumentsContract.deleteDocument(resolver, Uri.parse(documentUri))
    }
}
