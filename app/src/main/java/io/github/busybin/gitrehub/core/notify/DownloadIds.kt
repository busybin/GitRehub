package io.github.busybin.gitrehub.core.notify

import io.github.busybin.gitrehub.helper.PrefHelper

/**
 * Download ids this app enqueued itself.
 *
 * `DownloadCompleteReceiver` has to stay exported — the completion broadcast comes from
 * DownloadProvider (`android.media` uid), so a non-exported receiver never sees it. That makes the
 * broadcast forgeable by any installed app: without this check it could post a "download complete"
 * notification under our name with an arbitrary title, and the tap target opens that file.
 *
 * Ids are recorded at enqueue time and dropped once their completion has been handled, so the set
 * stays small instead of growing with every download ever made.
 */
object DownloadIds {

    private const val KEY = "m3_download_ids"

    /** Ids older than this are dropped from the set: the system reuses nothing forever, and a stale
     *  entry only costs memory. */
    private const val LIMIT = 64

    @Synchronized
    fun remember(id: Long) {
        val next = (PrefHelper.getStringSet(KEY) + id.toString()).toList().takeLast(LIMIT).toSet()
        PrefHelper.putStringSet(KEY, next)
    }

    @Synchronized
    fun isOurs(id: Long): Boolean = id.toString() in PrefHelper.getStringSet(KEY)

    @Synchronized
    fun forget(id: Long) {
        val next = PrefHelper.getStringSet(KEY) - id.toString()
        PrefHelper.putStringSet(KEY, next)
    }
}
