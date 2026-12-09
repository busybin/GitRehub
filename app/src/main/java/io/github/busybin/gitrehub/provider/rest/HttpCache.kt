package io.github.busybin.gitrehub.provider.rest

import android.content.Context
import io.github.busybin.gitrehub.App
import okhttp3.Cache
import java.io.File

/**
 * The disk cache every OkHttp client of this app shares.
 *
 * One instance for the whole process, so the settings screen can report its size / evict it even
 * though the client itself is built (and re-built on logout) elsewhere.
 *
 * `context.cacheDir` is on the app's private storage: cached API responses (which can contain
 * private repository data) are not readable by other apps, and the system may reclaim the space
 * when storage runs low.
 */
object HttpCache {

    private const val DIR_NAME = "gitrehub-http"
    private const val MAX_BYTES = 64L * 1024 * 1024

    @Volatile
    private var cache: Cache? = null

    @Volatile
    private var dir: File? = null

    /** Creates the cache on first use. [context] is only needed the first time. */
    fun get(context: Context): Cache =
        cache ?: synchronized(this) {
            cache ?: Cache(File(context.applicationContext.cacheDir, DIR_NAME), MAX_BYTES)
                .also {
                    dir = it.directory
                    cache = it
                }
        }

    /** Bytes currently on disk (0 when the cache was never built). */
    fun sizeBytes(): Long = runCatching { cache?.size() ?: 0L }.getOrDefault(0L)

    /**
     * Evicts everything, including when no client was built yet in this process: the directory
     * left by a previous process still holds the previous account's cached responses, so wiping
     * it here is what stops the first lazy client of the next account from opening a stale
     * account's disk cache (an account switch can happen before any client exists).
     */
    fun clear() {
        val live = cache
        if (live != null) {
            val evicted = runCatching { live.evictAll() }
            if (evicted.isFailure) {
                // A live cache whose eviction failed cannot be trusted: drop the instance so
                // the next get() rebuilds it on a wiped directory.
                runCatching { live.close() }
                cache = null
                runCatching { dir?.deleteRecursively() }
            }
            return
        }
        val stale = dir ?: runCatching {
            File(App.getInstance().cacheDir, DIR_NAME)
        }.getOrNull() ?: return
        runCatching { if (stale.exists()) stale.deleteRecursively() }
    }
}
