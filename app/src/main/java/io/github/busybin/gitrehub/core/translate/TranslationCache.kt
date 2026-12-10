package io.github.busybin.gitrehub.core.translate

import android.content.ContentValues
import io.github.busybin.gitrehub.helper.Logger
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest

/**
 * Paragraph-level translation cache.
 *
 * Keyed by `sha256(text + target language + engine signature)`, so the same paragraph is not paid
 * for twice across repositories, branches or re-navigations — and is re-translated when the engine
 * changes (a local model swap can legitimately produce different text).
 *
 * SQLite rather than MMKV because READMEs have many small entries and we need LRU eviction by
 * total size; the whole cache is account-independent (nothing in a translation names who asked).
 */
class TranslationCache(context: Context) {

    private val helper = CacheHelper(context.applicationContext)

    /** Cache key of one block. */
    fun key(text: String, target: String, signature: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(text.toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(target.toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(signature.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun get(key: String): String? = try {
        helper.readableDatabase.rawQuery(
            "SELECT translated FROM translations WHERE key = ?", arrayOf(key),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (t: Throwable) {
        // A corrupt/locked DB must not be indistinguishable from an empty cache: the pipeline
        // would silently re-translate (and re-pay) on every open.
        Logger.e("translation cache read failed", t)
        null
    }

    /** Batch read; missing keys are simply absent from the result. */
    fun getMany(keys: Collection<String>): Map<String, String> {
        if (keys.isEmpty()) return emptyMap()
        return try {
            val result = HashMap<String, String>(keys.size)
            keys.chunked(400).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                helper.readableDatabase.rawQuery(
                    "SELECT key, translated FROM translations WHERE key IN ($placeholders)",
                    chunk.toTypedArray(),
                ).use { cursor ->
                    while (cursor.moveToNext()) result[cursor.getString(0)] = cursor.getString(1)
                }
            }
            result
        } catch (t: Throwable) {
            Logger.e("translation cache batch read failed", t)
            emptyMap()
        }
    }

    fun put(key: String, translated: String, engineSignature: String) {
        try {
            val values = ContentValues().apply {
                put("key", key)
                put("translated", translated)
                put("engine", engineSignature)
                put("used_at", System.currentTimeMillis())
                put("bytes", translated.toByteArray(Charsets.UTF_8).size)
            }
            helper.writableDatabase.insertWithOnConflict(
                "translations", null, values, SQLiteDatabase.CONFLICT_REPLACE,
            )
        } catch (t: Throwable) {
            Logger.e("translation cache write failed", t)
        }
    }

    fun putAll(entries: List<Triple<String, String, String>>) {
        if (entries.isEmpty()) return
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                entries.forEach { (key, translated, signature) ->
                    val values = ContentValues().apply {
                        put("key", key)
                        put("translated", translated)
                        put("engine", signature)
                        put("used_at", System.currentTimeMillis())
                        put("bytes", translated.toByteArray(Charsets.UTF_8).size)
                    }
                    db.insertWithOnConflict(
                        "translations", null, values, SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (t: Throwable) {
            Logger.e("translation cache batch write failed", t)
        }
    }

    /** Total bytes held (UTF-8 length of the stored text), for the settings screen and the size cap. */
    fun bytes(): Long = runCatching {
        helper.readableDatabase.rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM translations", null)
            .use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
    }.getOrDefault(0L)

    fun count(): Int = runCatching {
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM translations", null)
            .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
    }.getOrDefault(0)

    /**
     * Drops the oldest rows until [MAX_BYTES] is respected. "Oldest" is insertion time
     * (`used_at` is set on write only — reads deliberately do not touch the row, so opening a
     * cached README costs no write transaction); ties break by key so a bulk insert sharing
     * one millisecond timestamp still makes progress every round.
     */
    fun trim(maxBytes: Long = MAX_BYTES) {
        try {
            val db = helper.writableDatabase
            var guard = 0
            while (bytes() > maxBytes && guard < 20) {
                val total = count()
                if (total == 0) break
                // Delete the oldest fifth of rows at a time: one big DELETE per navigation
                // would show up as jank.
                val chunk = maxOf(1, total / 5)
                db.execSQL(
                    """
                    DELETE FROM translations WHERE key IN (
                        SELECT key FROM translations ORDER BY used_at ASC, key ASC LIMIT ?
                    )
                    """.trimIndent(),
                    arrayOf<Any>(chunk),
                )
                guard++
            }
        } catch (t: Throwable) {
            Logger.e("translation cache trim failed", t)
        }
    }

    fun clear() {
        runCatching { helper.writableDatabase.execSQL("DELETE FROM translations") }
    }

    /** Milliseconds the entry was last read, for tests and diagnostics. */
    fun lastUsed(key: String): Long? = runCatching {
        helper.readableDatabase.rawQuery(
            "SELECT used_at FROM translations WHERE key = ?", arrayOf(key),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }.getOrNull()

    private class CacheHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE translations (
                    key TEXT PRIMARY KEY NOT NULL,
                    translated TEXT NOT NULL,
                    engine TEXT NOT NULL,
                    used_at INTEGER NOT NULL,
                    bytes INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_translations_used_at ON translations(used_at)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // The cache is disposable: a schema change drops and refills it.
            db.execSQL("DROP TABLE IF EXISTS translations")
            onCreate(db)
        }
    }

    companion object {
        private const val DB_NAME = "translations.db"
        private const val DB_VERSION = 1

        /** 20 MB of translated text is thousands of READMEs; beyond that, evict. */
        const val MAX_BYTES = 20L * 1024 * 1024
    }
}
