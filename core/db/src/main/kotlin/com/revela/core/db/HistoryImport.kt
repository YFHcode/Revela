package com.revela.core.db

import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Restores a history file written by tools/rescue. Everything is unpacked and
 * checked on the side first; the app's own database is only touched by
 * [Ready.install].
 */
class HistoryImport(context: Context) {

    private val appContext = context.applicationContext
    private val dir = File(appContext.noBackupFilesDir, "import")

    class Invalid(message: String, cause: Throwable? = null) : IOException(message, cause)

    inner class Ready internal constructor(
        val eventCount: Long,
        val observationStart: Long,
        private val passphrase: ByteArray,
    ) {
        /** Replaces the app's database. It must be closed; the process should restart afterwards. */
        fun install() {
            val target = appContext.getDatabasePath(DatabaseFactory.DB_NAME)
            appContext.deleteDatabase(DatabaseFactory.DB_NAME)
            target.parentFile?.mkdirs()
            // Password first: if this is interrupted before the move, the app starts empty and
            // the import can simply be repeated.
            DbKeyManager(appContext).adopt(passphrase)
            if (!File(dir, DatabaseFactory.DB_NAME).renameTo(target)) throw IOException("Could not move the history into place")
            dir.deleteRecursively()
        }
    }

    /** @throws Invalid with a reason that can be shown to the user. */
    fun prepare(input: InputStream): Ready {
        dir.deleteRecursively()
        dir.mkdirs()
        try {
            val texts = unpack(input)
            if (texts["complete"] == null) throw Invalid("The file is incomplete. Copy the history again.")
            val passphrase = texts["passphrase"]?.takeIf { it.length == 64 }
                ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
                ?: throw Invalid("The file has no password in it.")
            return Ready(check(passphrase), texts["observation_start"]?.toLongOrNull() ?: 0L, passphrase)
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e as? Invalid ?: Invalid("This is not a readable Revela history file.", e)
        }
    }

    private fun unpack(input: InputStream): Map<String, String> {
        val texts = mutableMapOf<String, String>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when (entry.name) {
                    DatabaseFactory.DB_NAME, "${DatabaseFactory.DB_NAME}-wal" ->
                        File(dir, entry.name).outputStream().use { zip.copyTo(it) }
                    "passphrase", "observation_start", "complete" -> texts[entry.name] = zip.readBytes().decodeToString()
                }
            }
        }
        return texts
    }

    /** Opens the copy, verifies every page, and folds the write-ahead log in. Returns the event count. */
    private fun check(passphrase: ByteArray): Long {
        System.loadLibrary("sqlcipher")
        val file = File(dir, DatabaseFactory.DB_NAME)
        if (!file.isFile) throw Invalid("The file has no history in it.")
        SQLiteDatabase.openDatabase(
            file.path, passphrase, null, SQLiteDatabase.OPEN_READWRITE,
            { }, // the default handler deletes a damaged file; it is reported below instead
            null,
        ).use { db ->
            fun rows(sql: String) = db.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            if (db.version !in 1..RevelaDatabase.VERSION) throw Invalid("The history comes from a newer version of Revela.")
            rows("PRAGMA wal_checkpoint(TRUNCATE)")
            if (rows("PRAGMA cipher_integrity_check").isNotEmpty() || rows("PRAGMA integrity_check") != listOf("ok")) {
                throw Invalid("The history file is damaged. Copy the history again.")
            }
            return rows("SELECT COUNT(*) FROM events").single().toLong()
        }
    }
}
