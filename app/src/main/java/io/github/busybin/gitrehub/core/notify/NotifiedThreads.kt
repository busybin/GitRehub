package io.github.busybin.gitrehub.core.notify

import io.github.busybin.gitrehub.helper.PrefHelper

/**
 * Threads the background poller has already raised a notification for, so the next run does not
 * show the same one again. The list is capped so it cannot grow without bound.
 *
 * Stored as a single newline-separated string rather than a string set: MMKV does not preserve the
 * order of a set, so "drop the oldest entries" silently dropped whichever ids happened to iterate
 * last — including ones just added, which then re-notified on the next run.
 */
object NotifiedThreads {

    private const val KEY = "notified_threads"
    private const val LIMIT = 2000

    private fun read(): MutableList<String> {
        val raw = PrefHelper.getString(KEY)
        if (!raw.isNullOrEmpty()) {
            return raw.split('\n').filter { it.isNotBlank() }.toMutableList()
        }
        // One-time adoption of the format this used to be written in: a *string set* under the same
        // key name. PrefHelper tags keys by type (`ss@` vs `s@`), so the old value is untouched by
        // getString() above and can still be adopted here. Order was not preserved by the old
        // format; insertion order starts now.
        val legacy = PrefHelper.getStringSet(KEY)
        if (legacy.isNotEmpty()) {
            val migrated = legacy.toMutableList()
            write(migrated)
            PrefHelper.clearKey<Set<String>>(KEY)
            return migrated
        }
        return mutableListOf()
    }

    private fun write(ids: List<String>) {
        PrefHelper.putAny(KEY, ids.joinToString("\n"))
    }

    fun ids(): Set<Long> = read().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    /** Adds [ids] to the shown set, dropping the oldest entries beyond [LIMIT]. */
    @Synchronized
    fun remember(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val merged = read()
        ids.forEach { id ->
            val text = id.toString()
            // Re-adding an existing id moves it to the newest end, which is the honest position.
            merged.remove(text)
            merged.add(text)
        }
        val kept = if (merged.size > LIMIT) merged.takeLast(LIMIT) else merged
        write(kept)
    }

    /** Drops [ids] after their shade rows were removed (thread read elsewhere, or the entry aged out). */
    @Synchronized
    fun forget(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val drop = ids.mapTo(HashSet()) { it.toString() }
        write(read().filterNot { it in drop })
    }

    @Synchronized
    fun clear() {
        write(emptyList())
        PrefHelper.putStringSet(KEY, emptySet())
    }
}
