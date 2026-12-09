package io.github.busybin.gitrehub.core.offline

import io.github.busybin.gitrehub.core.auth.TokenStore
import io.github.busybin.gitrehub.core.net.ApiException
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** A comment that could not be sent because the network failed; kept until it goes through. */
@Serializable
data class DraftComment(
    val id: String = "",
    val owner: String = "",
    val repo: String = "",
    val number: Int = 0,
    val body: String = "",
    val createdAt: Long = 0,
    /** GitHub answered 403: keep the text, but do not retry it on every launch. */
    val blocked: Boolean = false,
    /**
     * Login of the account that wrote the draft, so a retry sends with that account's token
     * even if the session switched while the draft was in flight. Empty on drafts written
     * before this field existed (those fall back to the current account, as before).
     */
    val login: String = "",
)

/**
 * Offline queue for comments: a network failure keeps the text locally instead of losing it, and
 * the drafts screen (or the next app launch) retries it.
 *
 * A draft is dropped only when the answer proves it can never be created (the issue is gone or
 * the body is invalid). Everything else, including 5xx from a proxy, keeps the text so a long
 * comment is never lost; the user can check GitHub before deleting a draft.
 */
object DraftQueue {

    private const val KEY = "m3_comment_drafts"
    private val json = Json { ignoreUnknownKeys = true }

    private val _drafts = MutableStateFlow(read())
    val drafts: StateFlow<List<DraftComment>> = _drafts.asStateFlow()

    fun add(owner: String, repo: String, number: Int, body: String, blocked: Boolean = false): DraftComment {
        val draft = DraftComment(
            id = UUID.randomUUID().toString(),
            owner = owner,
            repo = repo,
            number = number,
            body = body,
            createdAt = System.currentTimeMillis(),
            blocked = blocked,
            login = TokenStore.current()?.login.orEmpty(),
        )
        write(_drafts.value + draft)
        return draft
    }

    fun remove(id: String) = write(_drafts.value.filterNot { it.id == id })

    /**
     * Drops every draft, in memory and on disk. Called on any account change: drafts carry the
     * user's text and another account must never see them, and a draft left in memory would be
     * written back after [io.github.busybin.gitrehub.helper.LocalAccountTraces.clear].
     */
    fun clear() {
        _drafts.value = emptyList()
        PrefHelper.clearKey<String>(KEY)
    }

    /** Sends one draft; returns true when it is gone from the queue (sent, or rejected by GitHub). */
    suspend fun send(draft: DraftComment): Boolean = withContext(Dispatchers.IO) {
        // The account may have changed (and cleared the queue) while this draft waited in a
        // coroutine: never post another account's text with the new token.
        if (_drafts.value.none { it.id == draft.id }) return@withContext false
        // Pin the sending account: the membership check above cannot stop a switch that lands
        // between it and the request, so the token is resolved for the draft's own account
        // instead of whoever is signed in when the request happens to be built.
        val accountLogin = draft.login.ifBlank { TokenStore.current()?.login.orEmpty() }
        val result = runCatching {
            GitHubApi.createComment(
                draft.owner,
                draft.repo,
                draft.number,
                draft.body,
                token = TokenStore.tokenFor(accountLogin),
            )
        }
        val status = (result.exceptionOrNull() as? ApiException)?.error?.status ?: 0
        // Only a definitive rejection (the issue is gone or the body is invalid) makes the draft
        // useless. Network errors, auth failures, rate limits and 5xx keep it: a gateway timeout
        // may not have reached GitHub at all, and dropping the text would lose the user's work.
        val finalRejection = status == 404 || status == 410 || status == 422
        // Status -1: GitHub answered but the payload would not decode. A createComment POST that
        // got an answer was almost certainly accepted; retrying it would post the comment twice.
        val treatAsDelivered = status == -1
        if (result.isSuccess || finalRejection || treatAsDelivered) {
            remove(draft.id)
            true
        } else {
            // 403 is usually a locked or archived thread: keep the text, stop retrying it
            // automatically, and let the user send it again from the drafts screen.
            if (status == 403 && !draft.blocked) markBlocked(draft.id)
            false
        }
    }

    /** Retries every draft that is not blocked; returns how many were delivered. */
    suspend fun flushAll(): Int {
        var sent = 0
        _drafts.value.toList().forEach { draft ->
            if (!draft.blocked && send(draft)) sent++
        }
        return sent
    }

    private fun markBlocked(id: String) {
        val next = _drafts.value.map { if (it.id == id && !it.blocked) it.copy(blocked = true) else it }
        if (next != _drafts.value) write(next)
    }

    private fun write(value: List<DraftComment>) {
        PrefHelper.putAny(
            KEY,
            json.encodeToString(ListSerializer(DraftComment.serializer()), value),
        )
        _drafts.value = value
    }

    private fun read(): List<DraftComment> {
        val raw = PrefHelper.getString(KEY) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(DraftComment.serializer()), raw)
        }.getOrDefault(emptyList())
    }
}
