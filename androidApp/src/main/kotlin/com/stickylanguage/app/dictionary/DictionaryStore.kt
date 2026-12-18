package com.stickylanguage.app.dictionary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.stickylanguage.shared.dictionary.DictionaryEntry
import com.stickylanguage.shared.dictionary.DictionaryForm
import com.stickylanguage.shared.dictionary.DictionaryRow
import com.stickylanguage.shared.dictionary.DictionarySource
import com.stickylanguage.shared.dictionary.YomitanTermParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Installed dictionaries, one read-only SQLite file per [DictionaryPack]. */
@Singleton
class DictionaryStore @Inject constructor(@ApplicationContext private val context: Context) {

    private class OpenDictionary(val packId: String, val database: SQLiteDatabase)

    private val lock = Mutex()
    private var open: OpenDictionary? = null

    private val root: File get() = File(context.filesDir, "dictionaries").also { it.mkdirs() }

    private fun fileFor(packId: String) = File(root, "$packId.db")

    fun isInstalled(pack: DictionaryPack): Boolean = fileFor(pack.id).isFile

    /** Runs [block] on the installed dictionary, or returns null if there is none. */
    suspend fun <T> query(pack: DictionaryPack, block: (DictionarySource) -> T): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!isInstalled(pack)) return@withLock null
            val current = open?.takeIf { it.packId == pack.id } ?: run {
                closeLocked()
                val path = fileFor(pack.id).path
                OpenDictionary(pack.id, SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY))
                    .also { open = it }
            }
            block(SqliteSource(current.database))
        }
    }

    /** Builds the database from downloaded archives. It only counts as installed once it is complete. */
    suspend fun install(pack: DictionaryPack, archives: List<Pair<DictionaryArchive, File>>) = withContext(Dispatchers.IO) {
        val partial = File(root, "${pack.id}.partial")
        SQLiteDatabase.deleteDatabase(partial)
        try {
            val database = SQLiteDatabase.openOrCreateDatabase(partial, null)
            try {
                createTables(database)
                database.beginTransaction()
                try {
                    val writer = RowWriter(database)
                    archives.forEach { (archive, file) -> importArchive(archive, file, writer) }
                    writer.finish()
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            } finally {
                database.close()
            }
            lock.withLock {
                if (open?.packId == pack.id) closeLocked()
                val target = fileFor(pack.id)
                target.delete()
                check(partial.renameTo(target)) { "Couldn't save the dictionary" }
            }
        } finally {
            SQLiteDatabase.deleteDatabase(partial)
        }
    }

    suspend fun delete(pack: DictionaryPack) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (open?.packId == pack.id) closeLocked()
            SQLiteDatabase.deleteDatabase(fileFor(pack.id))
        }
    }

    private fun closeLocked() {
        open?.database?.close()
        open = null
    }

    private fun createTables(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE entry(id INTEGER PRIMARY KEY, term TEXT NOT NULL, reading TEXT NOT NULL, " +
                "pos TEXT NOT NULL, glosses TEXT NOT NULL)",
        )
        database.execSQL("CREATE TABLE label(id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
        // Some languages have over a million forms: no rowid table, so the key isn't stored twice.
        database.execSQL(
            "CREATE TABLE form(form TEXT NOT NULL, lemma TEXT NOT NULL, label INTEGER NOT NULL, " +
                "position INTEGER NOT NULL, PRIMARY KEY(form, lemma)) WITHOUT ROWID",
        )
    }

    private suspend fun importArchive(archive: DictionaryArchive, file: File, writer: RowWriter) {
        ZipFile(file).use { zip ->
            val banks = zip.entries().asSequence().filter { it.name.startsWith("term_bank_") }.toList()
            check(banks.isNotEmpty()) { "${file.name} is not a dictionary" }
            for (bank in banks) {
                zip.getInputStream(bank).use { input ->
                    for (row in YomitanTermParser.readBank(input)) {
                        coroutineContext.ensureActive()
                        when (row) {
                            is DictionaryRow.Entry -> if (archive.entries) writer.write(row)
                            is DictionaryRow.Forms -> if (archive.forms) writer.write(row)
                        }
                    }
                }
            }
        }
    }

    private class RowWriter(private val database: SQLiteDatabase) {
        private val insertEntry =
            database.compileStatement("INSERT INTO entry(term, reading, pos, glosses) VALUES(?, ?, ?, ?)")
        // A form can be listed several times for one lemma; the first label is enough.
        private val insertForm =
            database.compileStatement("INSERT OR IGNORE INTO form(form, lemma, label, position) VALUES(?, ?, ?, ?)")
        private val labels = LinkedHashMap<String, Long>()
        private var position = 0L

        fun write(row: DictionaryRow.Entry) {
            insertEntry.bindString(1, row.term)
            insertEntry.bindString(2, row.entry.reading)
            insertEntry.bindString(3, row.entry.pos)
            insertEntry.bindString(4, row.entry.glosses.joinToString(GLOSS_SEPARATOR))
            insertEntry.executeInsert()
        }

        fun write(row: DictionaryRow.Forms) {
            for (form in row.lemmas) {
                insertForm.bindString(1, row.form)
                insertForm.bindString(2, form.lemma)
                insertForm.bindLong(3, labels.getOrPut(form.label) { labels.size + 1L })
                insertForm.bindLong(4, position++)
                insertForm.executeInsert()
            }
        }

        fun finish() {
            database.compileStatement("INSERT INTO label(id, name) VALUES(?, ?)").use { insert ->
                labels.forEach { (name, id) ->
                    insert.bindLong(1, id)
                    insert.bindString(2, name)
                    insert.executeInsert()
                }
            }
            insertEntry.close()
            insertForm.close()
            database.execSQL("CREATE INDEX entry_term ON entry(term)")
        }
    }

    private class SqliteSource(private val database: SQLiteDatabase) : DictionarySource {
        override fun entries(term: String): List<DictionaryEntry> =
            database.rawQuery("SELECT reading, pos, glosses FROM entry WHERE term = ? ORDER BY id", arrayOf(term)).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(DictionaryEntry(c.getString(0), c.getString(1), c.getString(2).split(GLOSS_SEPARATOR)))
                    }
                }
            }

        override fun forms(form: String): List<DictionaryForm> =
            database.rawQuery(
                "SELECT form.lemma, label.name FROM form JOIN label ON label.id = form.label " +
                    "WHERE form.form = ? ORDER BY form.position",
                arrayOf(form),
            ).use { c ->
                buildList { while (c.moveToNext()) add(DictionaryForm(c.getString(0), c.getString(1))) }
            }
    }

    private companion object {
        /** The parser keeps only the first line of a gloss, so a line break can't occur inside one. */
        const val GLOSS_SEPARATOR = "\n"
    }
}
