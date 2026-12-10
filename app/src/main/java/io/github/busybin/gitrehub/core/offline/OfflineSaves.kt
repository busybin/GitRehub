package io.github.busybin.gitrehub.core.offline

import android.content.Context
import io.github.busybin.gitrehub.App
import io.github.busybin.gitrehub.core.model.Comment
import io.github.busybin.gitrehub.core.model.Issue
import io.github.busybin.gitrehub.core.model.PullRequest
import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Threads the user saved for offline reading.
 *
 * Plain JSON files under `filesDir/offline/` plus a small index in MMKV: an issue with a hundred
 * comments is a few hundred kilobytes, which does not belong in the preferences store.
 *
 * Saved copies are private data (a private issue is still private after logout), so everything is
 * partitioned per account and wiped when the account changes.
 */
@Serializable
data class SavedThreadMeta(
    val account: String = "",
    val owner: String = "",
    val repo: String = "",
    val number: Int = 0,
    val title: String = "",
    val isPull: Boolean = false,
    val updatedAt: Long = 0L,
    val savedAt: Long = 0L,
    val comments: Int = 0,
) {
    val key: String get() = "$owner/$repo#$number"
    val repoFullName: String get() = "$owner/$repo"
}

@Serializable
data class SavedThread(
    val issue: Issue,
    val pullRequest: PullRequest? = null,
    val comments: List<Comment> = emptyList(),
    val savedAt: Long = 0L,
)

object OfflineSaves {

    private const val INDEX_KEY = "m3_offline_saved"

    /** Hard cap: 200 threads is already far more than anyone reads on a flight. */
    const val MAX_ITEMS = 200

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Serializes index read-modify-write cycles (concurrent saves used to lose entries). */
    private val lock = Any()

    private fun dir(context: Context): File =
        File(context.filesDir, "offline").apply { mkdirs() }

    /**
     * File name is a hash: a plain `octocat_private-repo_42.json` would leak the account and the
     * private repository name to anything that can list the app's files directory.
     */
    private fun file(context: Context, meta: SavedThreadMeta): File =
        File(dir(context), "${digest(meta)}.json")

    private fun digest(meta: SavedThreadMeta): String {
        val raw = "${meta.account}|${meta.owner}/${meta.repo}#${meta.number}"
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Every saved thread of [account], newest first. */
    fun index(account: String): List<SavedThreadMeta> = readIndex()
        .filter { it.account == account }
        .sortedByDescending { it.savedAt }

    fun save(
        context: Context,
        account: String,
        issue: Issue,
        pullRequest: PullRequest?,
        comments: List<Comment>,
    ): SavedThreadMeta {
        val now = System.currentTimeMillis()
        val full = issue.repository?.nameWithOwner ?: issue.repoFullName.orEmpty()
        val meta = SavedThreadMeta(
            account = account,
            owner = full.substringBefore("/").ifBlank { "unknown" },
            repo = full.substringAfter("/", "").ifBlank { "unknown" },
            number = issue.number,
            title = issue.title.orEmpty(),
            isPull = issue.isPullRequest,
            updatedAt = issue.updatedAt?.toEpochMilli() ?: 0L,
            savedAt = now,
            comments = comments.size,
        )
        synchronized(lock) {
            // Atomic publish: temp file + rename, so a kill mid-write can never leave a
            // truncated file that the index already points at.
            val target = file(context, meta)
            val tmp = File(dir(context), "${digest(meta)}.tmp")
            tmp.writeText(
                json.encodeToString(
                    SavedThread.serializer(),
                    SavedThread(issue, pullRequest, comments, now),
                ),
            )
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            val next = (readIndex().filterNot { it.account == meta.account && it.key == meta.key } + meta)
                .sortedByDescending { it.savedAt }
            writeIndex(next, context)
        }
        return meta
    }

    fun load(context: Context, meta: SavedThreadMeta): SavedThread? = runCatching {
        val text = file(context, meta).readText()
        json.decodeFromString(SavedThread.serializer(), text)
    }.getOrNull()

    fun has(account: String, owner: String, repo: String, number: Int): Boolean =
        readIndex().any { it.account == account && it.owner == owner && it.repo == repo && it.number == number }

    fun remove(context: Context, meta: SavedThreadMeta) {
        synchronized(lock) {
            runCatching { file(context, meta).delete() }
            writeIndex(readIndex().filterNot { it.account == meta.account && it.key == meta.key }, context)
        }
    }

    /** Drop every copy of [account]; called when the account changes or signs out. */
    fun clearAccount(account: String) {
        val context = App.getInstance()
        synchronized(lock) {
            readIndex().filter { it.account == account }.forEach { meta ->
                runCatching { file(context, meta).delete() }
            }
            val remaining = readIndex().filterNot { it.account == account }
            writeIndex(remaining, context)
            // Delete files the index no longer knows about (a crash between writing the file
            // and the index would otherwise leave a readable orphan forever).
            sweep(context, remaining)
        }
    }

    /** Startup tidy: drop orphan files left by a kill between file write and index write. */
    fun recover() {
        val context = App.getInstance()
        synchronized(lock) { sweep(context, readIndex()) }
    }

    /** Removes every `.json` whose hash is not referenced by [keep]. */
    private fun sweep(context: Context, keep: List<SavedThreadMeta>) {
        val expected = keep.map { "${digest(it)}.json" }.toSet()
        runCatching {
            dir(context).listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".json") && file.name !in expected) {
                    file.delete()
                }
            }
        }
    }

    /** Drop everything: signing out of the last account leaves no readable copy behind. */
    fun clearAll() {
        val context = App.getInstance()
        synchronized(lock) {
            runCatching { dir(context).listFiles()?.forEach { it.delete() } }
            writeIndex(emptyList(), context)
        }
    }

    private fun writeIndex(items: List<SavedThreadMeta>, context: Context) {
        // Per-account cap: a global one let a busy account silently evict another account's
        // saves (and their files) — the pack quota is per-account for the same reason.
        val trimmed = items.groupBy { it.account }
            .values
            .flatMap { owned -> owned.sortedByDescending { it.savedAt }.take(MAX_ITEMS) }
        items.filter { it !in trimmed }.forEach { runCatching { file(context, it).delete() } }
        runCatching {
            PrefHelper.putAny(INDEX_KEY, json.encodeToString(trimmed))
        }
    }

    private fun readIndex(): List<SavedThreadMeta> = runCatching {
        val raw = PrefHelper.getString(INDEX_KEY) ?: return emptyList()
        json.decodeFromString<List<SavedThreadMeta>>(raw)
    }.getOrDefault(emptyList())
}
