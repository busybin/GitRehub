package io.github.busybin.gitrehub.compose.issues

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.UiText
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.compose.common.toUiText
import io.github.busybin.gitrehub.core.auth.Session
import io.github.busybin.gitrehub.core.model.CheckRun
import io.github.busybin.gitrehub.core.model.CommitFile
import io.github.busybin.gitrehub.core.model.PullRequest
import io.github.busybin.gitrehub.core.model.RepoPermissions
import io.github.busybin.gitrehub.core.model.Review
import io.github.busybin.gitrehub.core.model.ReviewComment
import io.github.busybin.gitrehub.core.model.ReviewThread
import io.github.busybin.gitrehub.core.net.ApiException
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.net.WriteBodies
import io.github.busybin.gitrehub.core.net.hasMore
import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An inline comment written on the screen but not submitted yet (GitHub's "pending review"). */
data class DraftComment(
    val path: String,
    val line: Int,
    val side: String,
    val body: String,
)

data class PullRequestFilesData(
    val pullRequest: PullRequest,
    val files: List<CommitFile>,
    val reviews: List<Review>,
    val comments: List<ReviewComment>,
    val checks: List<CheckRun>,
    /** True when the repository has more files than the capped page loop fetched. */
    val truncated: Boolean,
    val myLogin: String?,
    /** What the signed-in account may do here; null when the repo lookup failed. */
    val permissions: RepoPermissions? = null,
    /** Review conversations; resolving one is GraphQL-only (REST has no thread ids). */
    val threads: List<ReviewThread> = emptyList(),
)

/** One-shot result shown above the list (green on success, red on failure). */
data class FilesMessage(val text: UiText, val error: Boolean)

/**
 * The pull request's "Files changed" screen: the aggregate diff, the reviews so far, the checks of
 * the head commit, plus writing a review (inline comments, then approve / request changes /
 * comment in one submission).
 */
class PullRequestFilesViewModel : ViewModel() {

    private val _state = MutableStateFlow<LoadState<PullRequestFilesData>>(LoadState.Loading)
    val state: StateFlow<LoadState<PullRequestFilesData>> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<FilesMessage?>(null)
    val message: StateFlow<FilesMessage?> = _message.asStateFlow()

    private val _draft = MutableStateFlow<List<DraftComment>>(emptyList())
    val draft: StateFlow<List<DraftComment>> = _draft.asStateFlow()

    /** Paths marked as viewed; local-only and kept per pull request across visits. */
    private val _viewed = MutableStateFlow<Set<String>>(emptySet())
    val viewed: StateFlow<Set<String>> = _viewed.asStateFlow()

    private var key: String = ""

    /** Bumped per [load]; a superseded PR's late answer is dropped. */
    private var generation = 0

    private fun viewedKey(): String = "m3_pr_viewed_$key"

    fun load(owner: String, repo: String, number: Int, force: Boolean = false) {
        val newKey = "$owner/$repo#$number"
        if (!force && key == newKey && _state.value is LoadState.Ready) return
        val changed = newKey != key
        key = newKey
        val gen = ++generation
        // Draft review comments are addressed to this PR's files; carrying them into another
        // PR (same VM reused) would submit line comments against the wrong files.
        if (changed) _draft.value = emptyList()
        _viewed.value = runCatching { PrefHelper.getStringSet(viewedKey()) }
            .getOrDefault(emptySet())
        viewModelScope.launchLoad({ if (gen == generation) _state.value = it }) { fetch(owner, repo, number) }
    }

    private suspend fun fetch(owner: String, repo: String, number: Int): PullRequestFilesData {
        val pull = GitHubApi.pullRequest(owner, repo, number)

        val files = ArrayList<CommitFile>()
        // The pages are fetched in sequence while the author may push; a shifted list hands the
        // same file twice, and the screen keys rows by filename, so dedupe on the same fields.
        val seenFiles = HashSet<String>()
        var page = 1
        var truncated = false
        while (page <= MAX_FILE_PAGES) {
            val result = GitHubApi.pullRequestFiles(owner, repo, number, page)
            files += result.value.filter { seenFiles.add(it.filename ?: it.sha ?: "file") }
            if (!result.hasMore(pageSize = 100)) break
            if (page == MAX_FILE_PAGES) truncated = true
            page++
        }

        val reviews = runCatching { GitHubApi.pullRequestReviews(owner, repo, number) }
            .getOrDefault(emptyList())
        val comments = runCatching { GitHubApi.pullRequestReviewComments(owner, repo, number) }
            .getOrDefault(emptyList())
        val checks = pull.head?.sha?.let { sha ->
            runCatching { GitHubApi.checkRuns(owner, repo, sha) }.getOrNull()
        }.orEmpty()
        val myLogin = runCatching { Session.currentAccount()?.login }.getOrNull()
        // Reviewing needs write access; a read-only visitor must not see live review controls.
        val permissions = runCatching { GitHubApi.repo(owner, repo).permissions }.getOrNull()
        val threads = runCatching { GitHubApi.reviewThreads(owner, repo, number) }
            .getOrDefault(emptyList())

        return PullRequestFilesData(
            pullRequest = pull,
            files = files,
            reviews = reviews,
            comments = comments,
            checks = checks,
            truncated = truncated,
            myLogin = myLogin,
            permissions = permissions,
            threads = threads,
        )
    }

    // ------------------------------------------------------------------ viewed files

    fun toggleViewed(path: String) {
        if (path.isBlank()) return
        val next = _viewed.value.toMutableSet()
        if (!next.add(path)) next.remove(path)
        persistViewed(next)
    }

    fun markAllViewed(paths: Collection<String>) {
        persistViewed(_viewed.value + paths.filter { it.isNotBlank() })
    }

    fun clearViewed() = persistViewed(emptySet())

    private fun persistViewed(next: Set<String>) {
        if (key.isNotBlank()) {
            runCatching { PrefHelper.putStringSet(viewedKey(), next) }
        }
        _viewed.value = next
    }

    // ------------------------------------------------------------------ pending review

    fun addDraft(path: String, line: Int, side: String, body: String) {
        if (body.isBlank()) return
        _draft.value = _draft.value + DraftComment(path, line, side, body)
    }

    fun removeDraft(index: Int) {
        _draft.value = _draft.value.filterIndexed { i, _ -> i != index }
    }

    fun clearDraft() {
        _draft.value = emptyList()
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** Resolve / unresolve one review conversation (GraphQL `resolveReviewThread`). */
    fun setThreadResolved(owner: String, repo: String, number: Int, thread: ReviewThread) {
        if (_busy.value) return
        write(owner, repo, number) {
            GitHubApi.setReviewThreadResolved(thread.id, !thread.isResolved)
            UiText.res(
                if (thread.isResolved) R.string.m3_pr_thread_reopened
                else R.string.m3_pr_thread_resolved
            )
        }
    }

    /**
     * Submits the pending review. [event] is GitHub's verbatim value (`APPROVE`,
     * `REQUEST_CHANGES`, `COMMENT`); a wrong one gets a 422, so the UI only offers these.
     */
    fun submitReview(owner: String, repo: String, number: Int, event: String, body: String) {
        val files = (_state.value as? LoadState.Ready)?.value ?: return
        if (files.permissions?.canWrite != true) {
            _message.value = FilesMessage(UiText.res(R.string.m3_pr_review_no_permission), true)
            return
        }
        val comments = _draft.value.map { draft ->
            WriteBodies.reviewComment(draft.path, draft.line, draft.side, draft.body)
        }
        if (comments.isEmpty() && body.isBlank() && event != "APPROVE") {
            _message.value = FilesMessage(UiText.res(R.string.m3_pr_review_needs_text), true)
            return
        }
        write(owner, repo, number) {
            GitHubApi.submitReview(
                owner = owner,
                repo = repo,
                number = number,
                commitId = files.pullRequest.head?.sha,
                body = body.ifBlank { null },
                event = event,
                comments = comments,
            )
            _draft.value = emptyList()
            UiText.res(R.string.m3_pr_review_done)
        }
    }

    private fun write(
        owner: String,
        repo: String,
        number: Int,
        block: suspend () -> UiText,
    ) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val message = try {
                FilesMessage(withContext(Dispatchers.IO) { block() }, false)
            } catch (t: Throwable) {
                FilesMessage(reviewError(t), true)
            }
            _busy.value = false
            _message.value = message
            // Only a successful write changes the diff on the server. Reloading after a failure put
            // the whole page back into Loading, so the error banner flashed over a skeleton and the
            // user lost scroll position and expanded files for nothing.
            if (!message.error) load(owner, repo, number, force = true)
        }
    }

    /** GitHub answers a rejected review with a specific message; keep it, it explains itself. */
    private fun reviewError(t: Throwable): UiText {
        if (t is ApiException && t.error.message.isNotBlank()) return UiText.raw(t.error.message)
        return t.toUiText()
    }

    private companion object {
        const val MAX_FILE_PAGES = 3
    }
}
