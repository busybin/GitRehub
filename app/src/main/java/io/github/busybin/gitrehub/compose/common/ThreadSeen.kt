package io.github.busybin.gitrehub.compose.common

import io.github.busybin.gitrehub.helper.PrefHelper

/**
 * Last time the user had a thread open, so the next visit can mark the comments that arrived since.
 *
 * Local-only (GitHub has no "last read" on issues). Written on leaving the screen, read on entry:
 * marking on entry would erase the marker before the user sees it.
 */
object ThreadSeen {

    private const val PREFIX = "m3_thread_seen_"
    /** Storage cap: one entry per thread ever opened otherwise grows without bound. */
    private const val MAX_ENTRIES = 500

    fun lastSeen(key: String?): Long {
        if (key.isNullOrBlank()) return 0L
        return PrefHelper.getString(PREFIX + key)?.toLongOrNull() ?: 0L
    }

    fun markSeen(key: String?, at: Long = System.currentTimeMillis()) {
        if (key.isNullOrBlank()) return
        runCatching { PrefHelper.putAny(PREFIX + key, at.toString()) }
        prune()
    }

    /** Drops the oldest entries past [MAX_ENTRIES]; early-outs while under the cap. */
    private fun prune() {
        runCatching {
            val keys = PrefHelper.keysWithPrefix(PREFIX)
            if (keys.size <= MAX_ENTRIES) return
            val stamped = keys
                .map { it to (PrefHelper.getString(it)?.toLongOrNull() ?: 0L) }
                .sortedBy { it.second }
            stamped.take(stamped.size - MAX_ENTRIES).forEach { (key, _) ->
                runCatching { PrefHelper.putAny(key, null) }
            }
        }
    }
}
