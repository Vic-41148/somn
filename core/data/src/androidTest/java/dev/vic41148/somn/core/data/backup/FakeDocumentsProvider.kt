package dev.vic41148.somn.core.data.backup

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal flat-folder [DocumentsProvider] for instrumented SAF tests. A real picker
 * grant cannot be obtained inside a test process, so tests point the backup folder
 * preference at a tree URI of this provider instead — the production code path
 * (DocumentFile tree → create/write/verify/prune) runs unchanged against real files.
 *
 * Flat only: root document "root" plus one level of file children whose docIds are
 * their file names. [failWrites] and [slowWrites] inject write failures/delays;
 * [activeWriters]/[maxConcurrentWriters] observe write concurrency.
 * [truncateWritesAfterBytes] (>= 0) makes writes land in a staging file and only
 * the first N bytes are copied to the real document when it is next read/listed,
 * simulating a provider that silently short-writes.
 */
class FakeDocumentsProvider : DocumentsProvider() {

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        row(cursor, ROOT_DOC_ID, DocumentsContract.Document.MIME_TYPE_DIR, rootDir, rootFlags(true))
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        finalizeStagedWrites()
        val cursor = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        addDocumentRow(cursor, documentId)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        finalizeStagedWrites()
        val cursor = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        rootDir.listFiles()?.sortedBy { it.name }?.forEach { file ->
            addDocumentRow(cursor, file.name)
        }
        return cursor
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        var file = File(rootDir, displayName)
        var counter = 1
        while (file.exists()) {
            file = File(rootDir, "$displayName (${counter++})")
        }
        file.createNewFile()
        return file.name
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        if (!mode.contains("w")) finalizeStagedWrites()
        val file = fileFor(documentId)
        if (!file.exists()) throw FileNotFoundException("No such document: $documentId")
        val writing = mode.contains("w")
        if (writing && failWrites.get()) {
            throw FileNotFoundException("Injected write failure")
        }
        if (writing && truncateWritesAfterBytes.get() >= 0) {
            val staging = stagingFileFor(file)
            val flags = if (mode.contains("a")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_APPEND or
                    ParcelFileDescriptor.MODE_CREATE
            } else {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE or
                    ParcelFileDescriptor.MODE_CREATE
            }
            return ParcelFileDescriptor.open(staging, flags)
        }
        if (writing && slowWrites.get()) {
            Thread.sleep(WRITE_DELAY_MS)
        }
        val flags = when {
            mode.contains("w") && mode.contains("a") -> ParcelFileDescriptor.MODE_APPEND
            writing -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
        return if (writing) {
            val now = activeWriters.incrementAndGet()
            maxConcurrentWriters.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            ParcelFileDescriptor.open(
                file, flags, android.os.Handler(android.os.Looper.getMainLooper())
            ) { activeWriters.decrementAndGet() }
        } else {
            ParcelFileDescriptor.open(file, flags)
        }
    }

    /** Copies truncated prefixes of staged writes into their real documents. */
    private fun finalizeStagedWrites() {
        val limit = truncateWritesAfterBytes.get()
        if (limit < 0) return
        rootDir.listFiles()?.filter { it.name.endsWith(STAGING_SUFFIX) }?.forEach { staging ->
            val target = File(rootDir, staging.name.removeSuffix(STAGING_SUFFIX))
            val bytes = staging.readBytes()
            target.writeBytes(bytes.copyOf(minOf(limit, bytes.size)))
            staging.delete()
        }
    }

    private fun stagingFileFor(file: File): File = File(rootDir, file.name + STAGING_SUFFIX)

    override fun deleteDocument(documentId: String) {
        fileFor(documentId).let { file ->
            if (!file.delete()) throw FileNotFoundException("Could not delete $documentId")
        }
    }

    override fun isChildDocument(parentDocId: String, docId: String): Boolean =
        parentDocId == ROOT_DOC_ID

    private fun addDocumentRow(cursor: MatrixCursor, documentId: String) {
        val row = cursor.newRow()
        val cols = cursor.columnNames
        val isRoot = documentId == ROOT_DOC_ID
        val file = fileFor(documentId)
        for (column in cols) {
            when (column) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID ->
                    row.add(documentId)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME ->
                    row.add(if (isRoot) "root" else file.name)
                DocumentsContract.Document.COLUMN_MIME_TYPE ->
                    row.add(
                        if (isRoot || file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR
                        else "application/octet-stream"
                    )
                DocumentsContract.Document.COLUMN_FLAGS -> row.add(
                    if (isRoot) {
                        DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                    } else {
                        fileFlags()
                    }
                )
                DocumentsContract.Document.COLUMN_SIZE ->
                    row.add(if (file.isDirectory) 0L else file.length())
                DocumentsContract.Document.COLUMN_LAST_MODIFIED ->
                    row.add(file.lastModified())
                else -> row.add(null)
            }
        }
    }

    private fun rootFlags(isRootList: Boolean): Int =
        DocumentsContract.Root.FLAG_LOCAL_ONLY or
            DocumentsContract.Root.FLAG_SUPPORTS_CREATE

    private fun fileFlags(): Int =
        DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
            DocumentsContract.Document.FLAG_SUPPORTS_DELETE

    private fun row(cursor: MatrixCursor, docId: String, mime: String, file: File, flags: Int) {
        val r = cursor.newRow()
        for (column in cursor.columnNames) {
            when (column) {
                DocumentsContract.Root.COLUMN_ROOT_ID -> r.add(ROOT_DOC_ID)
                DocumentsContract.Root.COLUMN_DOCUMENT_ID -> r.add(docId)
                DocumentsContract.Root.COLUMN_TITLE -> r.add("root")
                DocumentsContract.Root.COLUMN_FLAGS -> r.add(flags)
                DocumentsContract.Root.COLUMN_MIME_TYPES -> r.add("*/*")
                DocumentsContract.Root.COLUMN_AVAILABLE_BYTES -> r.add(Long.MAX_VALUE)
                else -> r.add(null)
            }
        }
    }

    private fun treeUri() =
        DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_DOC_ID)

    private fun fileFor(documentId: String): File =
        if (documentId == ROOT_DOC_ID) rootDir else File(rootDir, documentId)

    companion object {
        const val AUTHORITY = "dev.vic41148.somn.core.data.testfakeprovider"
        const val ROOT_DOC_ID = "root"
        private const val WRITE_DELAY_MS = 300L

        @Volatile
        var rootDir: File = File("/tmp")

        private const val STAGING_SUFFIX = ".trunc-staging"

        val failWrites = AtomicBoolean(false)
        val slowWrites = AtomicBoolean(false)
        val truncateWritesAfterBytes = AtomicInteger(-1)
        val activeWriters = AtomicInteger(0)
        val maxConcurrentWriters = AtomicInteger(0)

        fun reset() {
            failWrites.set(false)
            slowWrites.set(false)
            truncateWritesAfterBytes.set(-1)
            activeWriters.set(0)
            maxConcurrentWriters.set(0)
        }

        fun treeUriFor(folder: File): android.net.Uri {
            rootDir = folder
            return DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_DOC_ID)
        }

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
        )
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
    }
}
