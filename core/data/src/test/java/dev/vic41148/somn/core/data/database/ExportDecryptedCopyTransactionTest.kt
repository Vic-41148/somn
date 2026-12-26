package dev.vic41148.somn.core.data.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * F-B9 pt 2: the portable-backup export reads the live database page by page, so the
 * source reads run inside one read transaction. A tracking write landing mid-export
 * must not skew one table against the next, and the export must leave no transaction
 * open on the source handle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExportDecryptedCopyTransactionTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var keyManager: DatabaseKeyManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyManager = DatabaseKeyManager(context, EncryptionUtils())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun exportDecryptedCopy_writesAllRowsAndLeavesNoSourceTransactionOpen() {
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE probe_export (id INTEGER PRIMARY KEY, v TEXT)")
        db.execSQL("INSERT INTO probe_export VALUES (1, 'a'), (2, 'b')")

        val dest = File.createTempFile("export-probe", ".db")
        try {
            keyManager.exportDecryptedCopy(db, dest)

            assertThat(db.inTransaction()).isFalse()
            val destDb = android.database.sqlite.SQLiteDatabase.openDatabase(
                dest.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY
            )
            try {
                val values = destDb.rawQuery("SELECT v FROM probe_export ORDER BY id", null).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
                assertThat(values).containsExactly("a", "b").inOrder()
            } finally {
                destDb.close()
            }
        } finally {
            dest.delete()
        }
    }

    @Test
    fun exportDecryptedCopy_wrapsSourceReadsInNonExclusiveTransaction() {
        var dir: File? = File(System.getProperty("user.dir"))
        var source: File? = null
        while (dir != null && source == null) {
            val candidate = File(
                dir,
                "core/data/src/main/java/dev/vic41148/somn/core/data/database/DatabaseKeyManager.kt"
            )
            if (candidate.isFile) source = candidate
            dir = dir.parentFile
        }
        val text = source!!.readText()
        val exportStart = text.indexOf("fun exportDecryptedCopy(")
        val exportEnd = text.indexOf("fun importPlaintextCopy(", exportStart)
        val body = text.substring(exportStart, exportEnd)

        val destBegin = body.indexOf("destDb.beginTransaction()")
        val sourceBegin = body.indexOf("db.beginTransactionNonExclusive()")
        val copyReads = body.indexOf("copySchemaAndRows(")
        val sourceEnd = body.indexOf("db.endTransaction()")
        val destEnd = body.indexOf("destDb.endTransaction()")

        assertThat(destBegin).isAtLeast(0)
        assertThat(sourceBegin).isGreaterThan(destBegin)
        assertThat(copyReads).isGreaterThan(sourceBegin)
        assertThat(sourceEnd).isGreaterThan(copyReads)
        assertThat(destEnd).isGreaterThan(sourceEnd)
    }
}
