package io.github.busybin.gitrehub.core.notify

import io.github.busybin.gitrehub.App
import io.github.busybin.gitrehub.helper.PrefHelper
import java.io.File

/**
 * Download ids this app enqueued itself.
 *
 * `DownloadCompleteReceiver` has to stay exported — the completion broadcast comes from
 * DownloadProvider (`android.media` uid), so a non-exported receiver never sees it. That makes the
 * broadcast forgeable by any installed app: without this check it could post a "download complete"
 * notification under our name with an arbitrary title, and the tap target opens that file.
 *
 * Ids are recorded at enqueue time and dropped once their completion has been handled, so the set
 * stays small instead of growing with every download ever made. They live in a small ordered file
 * under `noBackupFilesDir` — not in MMKV preferences, where a settings backup could carry them
 * to a place a forged broadcast could reuse them — and the order is enqueue order, so trimming
 * past [LIMIT] drops the oldest in-flight id, never an arbitrary one.
 */
object DownloadIds {

    private const val FILE_NAME = "download-ids.txt"

    /** Legacy MMKV key; read once for migration, then ignored (the file takes precedence). */
    private const val LEGACY_KEY = "m3_download_ids"

    /** Ids older than this are dropped from the set: the system reuses nothing forever, and a stale
     *  entry only costs memory. */
    // Generous: past this the oldest in-flight id is dropped and its completion posts nothing.
    private const val LIMIT = 512

    private fun storageFile(): File = File(App.getInstance().noBackupFilesDir, FILE_NAME)

    @Synchronized
    private fun readIds(): MutableList<Long> {
        val file = storageFile()
        if (file.exists()) {
            return runCatching {
                file.readLines().mapNotNull { it.trim().toLongOrNull() }.toMutableList()
            }.getOrDefault(mutableListOf())
        }
        val legacy = runCatching { PrefHelper.getStringSet(LEGACY_KEY) }
            .getOrDefault(emptySet())
            .mapNotNull { it.toLongOrNull() }
            .toMutableList()
        if (legacy.isNotEmpty()) writeIds(legacy)
        return legacy
    }

    @Synchronized
    private fun writeIds(ids: List<Long>) {
        runCatching {
            val file = storageFile()
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(ids.joinToString("\n"))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    @Synchronized
    fun remember(id: Long) {
        val ids = readIds()
        ids.remove(id)
        ids.add(id)
        while (ids.size > LIMIT) ids.removeAt(0)
        writeIds(ids)
    }

    @Synchronized
    fun isOurs(id: Long): Boolean = id in readIds()

    @Synchronized
    fun forget(id: Long) {
        val ids = readIds()
        if (ids.remove(id)) writeIds(ids)
    }
}
