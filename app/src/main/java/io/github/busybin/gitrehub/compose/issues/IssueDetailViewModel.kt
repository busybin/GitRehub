package io.github.busybin.gitrehub.compose.issues

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.UiText
import io.github.busybin.gitrehub.compose.common.WriteMessage
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.compose.common.writeError
import io.github.busybin.gitrehub.core.auth.Session
import io.github.busybin.gitrehub.core.model.Comment
import io.github.busybin.gitrehub.core.model.Issue
import io.github.busybin.gitrehub.core.model.AutoMergeRequest
import io.github.busybin.gitrehub.core.offline.DraftQueue
import io.github.busybin.gitrehub.core.offline.OfflineSaves
import io.github.busybin.gitrehub.core.model.CheckRun
import io.github.busybin.gitrehub.core.model.Label
import io.github.busybin.gitrehub.core.model.Milestone
import io.github.busybin.gitrehub.core.model.PullRequest
import io.github.busybin.gitrehub.core.model.TimelineEvent
import io.github.busybin.gitrehub.core.model.RepoPermissions
import io.github.busybin.gitrehub.core.model.User
import io.github.busybin.gitrehub.core.net.ApiException
import io.github.busybin.gitrehub.core.net.ApiResponse
import io.github.busybin.gitrehub.core.net.hasMore
import io.github.busybin.gitrehub.App
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.offline.RepoPacks
import io.github.busybin.gitrehub.helper.OfflineStatus
import io.github.busybin.gitrehub.core.model.Commit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Values must match GitHub's `merge_method` verbatim (a wrong value gets 422). */
enum class MergeMethod(val api: String, @StringRes val labelRes: Int) {
    MERGE("merge", R.string.m3_write_merge_commit),
    SQUASH("squash", R.string.m3_write_squash),
    REBASE("rebase", R.string.m3_write_rebase),
}

/** Eight reactions; `api` is GitHub's `content` value (a wrong value gets 422), emoji is display only. */
enum class ReactionKind(val api: String, val emoji: String, @StringRes val labelRes: Int) {
    PLUS_ONE("+1", "👍", R.string.m3_reaction_plus_one),
    MINUS_ONE("-1", "👎", R.string.m3_reaction_minus_one),
    LAUGH("laugh", "😄", R.string.m3_reaction_laugh),
    HOORAY("hooray", "🎉", R.string.m3_reaction_hooray),
    CONFUSED("confused", "😕", R.string.m3_reaction_confused),
    HEART("heart", "❤️", R.string.m3_reaction_heart),
    ROCKET("rocket", "🚀", R.string.m3_reaction_rocket),
    EYES("eyes", "👀", R.string.m3_reaction_eyes);

    companion object {
        fun of(content: String?): ReactionKind? = entries.firstOrNull { it.api == content }
    }
}

/** Where a reaction is attached: the issue itself (incl. PR) or one comment. */
sealed interface ReactionTarget {
    data class IssueLevel(val number: Int) : ReactionTarget
    data class CommentLevel(val commentId: Long) : ReactionTarget
}

data class IssueDetailData(
    val issue: Issue,
    val pullRequest: PullRequest?,
    val comments: List<Comment>,
    val commits: List<Commit> = emptyList(),
    /** State changes (closed, labeled, referenced, ...) without the comment entries. */
    val events: List<TimelineEvent> = emptyList(),
    /** CI checks of the PR head commit; empty for issues and for repos without checks. */
    val checks: List<CheckRun> = emptyList(),
    /** Pending auto-merge, when one was requested; null means "none". */
    val autoMerge: AutoMergeRequest? = null,
    /** What the signed-in account may do here; null when the repo lookup failed. */
    val permissions: RepoPermissions? = null,
    /** Rendered from the offline pack: no comments, no events. */
    val localOnly: Boolean = false,
)

/** Candidates for the manage drawer: all repo labels, assignable users and milestones. */
data class ManageOptions(
    val labels: List<Label> = emptyList(),
    val assignees: List<User> = emptyList(),
    val milestones: List<Milestone> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/**
 * Issue **and** pull-request detail. GitHub's issues endpoints return pull requests too, so one
 * screen covers both; for PRs we additionally fetch the rich PR object (merge state, diff stats).
 *
 * All writes go through [write]: mark busy, run, report one message, then silently reload.
 */
class IssueDetailViewModel : ViewModel() {

    private val _state = MutableStateFlow<LoadState<IssueDetailData>>(LoadState.Loading)
    val state: StateFlow<LoadState<IssueDetailData>> = _state.asStateFlow()

    /** True while a write is in flight; the UI greys buttons and shows a thin progress bar. */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<WriteMessage?>(null)
    val message: StateFlow<WriteMessage?> = _message.asStateFlow()

    /** Current login; decides whether edit/delete is offered and whether a reaction is mine. */
    private val _myLogin = MutableStateFlow<String?>(null)
    val myLogin: StateFlow<String?> = _myLogin.asStateFlow()

    /**
     * Reactions tapped in this session (keys like `issue:heart` / `comment:123:heart`).
     * GitHub's summary does not say whether I reacted, so this is local and resets on re-entry.
     */
    private val _myReactions = MutableStateFlow<Set<String>>(emptySet())
    val myReactions: StateFlow<Set<String>> = _myReactions.asStateFlow()

    /** Whether this thread already has a local copy for offline reading. */
    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved.asStateFlow()

    private val _options = MutableStateFlow(ManageOptions())
    val options: StateFlow<ManageOptions> = _options.asStateFlow()

    private var key: String = ""
    private var optionsKey: String = ""

    /** Bumped per load; in the wide notifications pane the selected thread can switch while a slow fetch is in flight, and its late answer must not land on the new thread. */
    private var generation = 0

    fun load(owner: String, repo: String, number: Int, force: Boolean = false) {
        val newKey = "$owner/$repo#$number"
        if (!force && key == newKey && _state.value is LoadState.Ready) return
        key = newKey
        val gen = ++generation
        viewModelScope.launchLoad({
            if (gen == generation) _state.value = it
        }) { fetch(owner, repo, number) }
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** Fetch manage candidates lazily, only when the drawer opens, to avoid three extra requests. */
    fun loadOptions(owner: String, repo: String, force: Boolean = false) {
        val newKey = "$owner/$repo"
        if (!force && optionsKey == newKey && (_options.value.loading || !_options.value.failed)) return
        optionsKey = newKey
        viewModelScope.launch {
            _options.value = ManageOptions(loading = true)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val labels = GitHubApi.repoLabels(owner, repo)
                    val assignees = GitHubApi.assignableUsers(owner, repo)
                    val milestones = runCatching { GitHubApi.repoMilestones(owner, repo) }
                        .getOrDefault(emptyList())
                    ManageOptions(labels, assignees, milestones)
                }
            }
            // Another repository may have been selected while these candidates loaded.
            if (optionsKey == newKey) {
                _options.value = result.getOrElse { ManageOptions(failed = true) }
            }
        }
    }

    /** Silent reload after a successful write: skips LoadState.Loading so the screen does not flash. */
    private fun refresh(owner: String, repo: String, number: Int) {
        val refreshKey = "$owner/$repo#$number"
        val gen = generation
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { fetch(owner, repo, number) } }
                .onSuccess {
                    // The user may have switched threads while the write's reload ran.
                    if (gen == generation && key == refreshKey) _state.value = LoadState.Ready(it)
                }
        }
    }

    /**
     * Post a comment (issues and PRs share the same endpoint). Answers that prove the comment was
     * never created (no network, auth, rate limit, server error) keep the text in the offline
     * queue; a validation error is reported and not queued so it does not retry forever.
     */
    fun postComment(owner: String, repo: String, number: Int, body: String) {
        val text = body.trim()
        if (text.isEmpty() || _busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { GitHubApi.createComment(owner, repo, number, text) }
            }
            _busy.value = false
            result.onSuccess {
                _message.value = WriteMessage(UiText.res(R.string.m3_write_comment_done), error = false)
                refresh(owner, repo, number)
            }.onFailure {
                val status = (it as? ApiException)?.error?.status ?: 0
                if (status == -1) {
                    // GitHub answered but the payload would not decode: the comment was in all
                    // likelihood created. Report success and reload instead of queueing a
                    // duplicate (DraftQueue applies the same rule to retries).
                    _message.value = WriteMessage(UiText.res(R.string.m3_write_comment_done), error = false)
                    refresh(owner, repo, number)
                    return@launch
                }
                // Keep the text for every answer that did not create the comment. A 403 is
                // usually a locked thread: keep it too, but mark it so it is not retried silently.
                if (status == 0 || status == 401 || status == 403 || status == 429 || status >= 500) {
                    DraftQueue.add(owner, repo, number, text, blocked = status == 403)
                    _message.value = WriteMessage(
                        if (status == 403) {
                            UiText.res(R.string.m3_draft_not_sent)
                        } else {
                            UiText.res(R.string.m3_draft_saved)
                        },
                        error = true,
                    )
                } else {
                    _message.value = WriteMessage(it.writeError(), error = true)
                }
            }
        }
    }

    /** Edit my own comment (`PATCH /issues/comments/{id}`). */
    fun editComment(
        owner: String,
        repo: String,
        number: Int,
        commentId: Long,
        body: String,
        onSuccess: (() -> Unit)? = null,
    ) {
        val text = body.trim()
        if (text.isEmpty()) return
        write(owner, repo, number, UiText.res(R.string.m3_write_comment_edited), onSuccess) {
            GitHubApi.editComment(owner, repo, commentId, text)
        }
    }

    /** Delete my own comment (`DELETE /issues/comments/{id}`). */
    fun deleteComment(owner: String, repo: String, number: Int, commentId: Long) {
        write(owner, repo, number, UiText.res(R.string.m3_write_comment_deleted)) {
            GitHubApi.deleteComment(owner, repo, commentId)
        }
    }

    /** Edit title and body (PRs also go through `/issues/{n}`). */
    fun editIssue(
        owner: String,
        repo: String,
        number: Int,
        title: String,
        body: String,
        onSuccess: (() -> Unit)? = null,
    ) {
        val newTitle = title.trim()
        if (newTitle.isEmpty()) return
        write(owner, repo, number, UiText.res(R.string.m3_write_edited_done), onSuccess) {
            GitHubApi.editIssue(owner, repo, number, newTitle, body)
        }
    }

    /**
     * Manage drawer save: send only the requests that differ, one at a time. Each call is isolated so
     * a failed label update cannot silently drop the assignee/milestone changes after it; a partial
     * result keeps the sheet open, reports what landed and always forces a silent reload.
     */
    fun applyManagement(
        owner: String,
        repo: String,
        number: Int,
        current: Issue,
        labels: List<String>,
        assignees: List<String>,
        milestoneNumber: Int?,
        milestoneChanged: Boolean,
        locked: Boolean,
        onSuccess: (() -> Unit)? = null,
    ) {
        if (_busy.value) return
        val currentLabels = current.labels.mapNotNull { it.name }
        val currentAssignees = current.assignees.mapNotNull { it.login }
            .ifEmpty { listOfNotNull(current.assignee?.login) }
        val add = assignees - currentAssignees.toSet()
        val remove = currentAssignees - assignees.toSet()
        val steps = mutableListOf<Pair<String, suspend () -> Unit>>()
        if (currentLabels.toSet() != labels.toSet()) {
            steps += "labels" to { GitHubApi.setIssueLabels(owner, repo, number, labels) }
        }
        if (add.isNotEmpty()) {
            steps += "assignees" to { GitHubApi.addAssignees(owner, repo, number, add.toList()) }
        }
        if (remove.isNotEmpty()) {
            steps += "assignees" to { GitHubApi.removeAssignees(owner, repo, number, remove.toList()) }
        }
        if (milestoneChanged) {
            steps += "milestone" to { GitHubApi.setIssueMilestone(owner, repo, number, milestoneNumber) }
        }
        if (locked != current.locked) {
            steps += "lock" to { GitHubApi.lockIssue(owner, repo, number, locked) }
        }
        if (steps.isEmpty()) {
            _message.value = WriteMessage(UiText.res(R.string.m3_write_updated_done), error = false)
            onSuccess?.invoke()
            return
        }
        _busy.value = true
        viewModelScope.launch {
            var applied = 0
            var failed = false
            for ((_, step) in steps) {
                val result = runCatching { withContext(Dispatchers.IO) { step() } }
                if (result.isSuccess) applied++ else failed = true
            }
            _busy.value = false
            // Never show Loading here: the sheet may have made some changes, so refresh in place.
            refresh(owner, repo, number)
            if (!failed) {
                _message.value = WriteMessage(UiText.res(R.string.m3_write_updated_done), error = false)
                onSuccess?.invoke()
            } else {
                _message.value = WriteMessage(
                    UiText.res(R.string.m3_write_manage_partial, applied, steps.size),
                    error = true,
                )
            }
        }
    }

    /**
     * Close / reopen. GitHub treats PRs as issues, so both use `PATCH /issues/{n}` with a state-only
     * body.
     */
    fun toggleState(owner: String, repo: String, number: Int, closed: Boolean) {
        val done = if (closed) R.string.m3_write_reopened_done else R.string.m3_write_closed_done
        write(owner, repo, number, UiText.res(done)) {
            GitHubApi.setIssueState(owner, repo, number, closed = !closed)
        }
    }

    /** Merge a PR (irreversible, so the UI confirms first and picks a method). */
    fun mergePullRequest(
        owner: String,
        repo: String,
        number: Int,
        method: MergeMethod,
        commitMessage: String?,
    ) {
        write(owner, repo, number, UiText.res(R.string.m3_write_merged_done)) {
            GitHubApi.mergePullRequest(owner, repo, number, method.api, commitMessage?.trim())
        }
    }

    /** Ask people to review (`POST .../requested_reviewers`). */
    fun requestReviewers(owner: String, repo: String, number: Int, reviewers: List<String>) {
        if (reviewers.isEmpty()) return
        write(owner, repo, number, UiText.res(R.string.m3_pr_reviewers_sent)) {
            GitHubApi.requestReviewers(owner, repo, number, reviewers)
        }
    }

    /** Merge the base branch into the PR branch; GitHub answers 202 and the page reloads. */
    fun updateBranch(owner: String, repo: String, number: Int, expectedHeadSha: String?) {
        write(owner, repo, number, UiText.res(R.string.m3_pr_update_branch_done)) {
            GitHubApi.updatePullBranch(owner, repo, number, expectedHeadSha)
        }
    }

    /** Draft <-> ready for review (GraphQL mutation keyed by node id). */
    fun setDraft(owner: String, repo: String, number: Int, draft: Boolean) {
        write(
            owner, repo, number,
            UiText.res(if (draft) R.string.m3_pr_draft_done else R.string.m3_pr_ready_done),
        ) {
            GitHubApi.setPullDraft(owner, repo, number, draft)
        }
    }

    /**
     * Store the issue/PR and its comments on disk so it can be read without a network. The copy is
     * keyed to the current account and is wiped when that account signs out.
     */
    fun saveOffline(context: android.content.Context, owner: String, repo: String, number: Int) {
        val data = (_state.value as? LoadState.Ready)?.value ?: return
        viewModelScope.launch {
            val account = Session.currentAccount()?.login ?: return@launch
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    OfflineSaves.save(
                        context.applicationContext, account, data.issue, data.pullRequest, data.comments,
                    )
                }
            }.isSuccess
            _saved.value = ok
            _message.value = WriteMessage(
                UiText.res(if (ok) R.string.m3_save_offline_done else R.string.m3_action_failed),
                error = !ok,
            )
        }
    }

    /** Turn "merge when ready" on or off; GitHub merges once the required checks pass. */
    fun setAutoMerge(
        owner: String,
        repo: String,
        number: Int,
        nodeId: String?,
        enabled: Boolean,
        method: MergeMethod,
    ) {
        if (nodeId.isNullOrBlank()) return
        write(
            owner, repo, number,
            UiText.res(if (enabled) R.string.m3_auto_merge_enabled else R.string.m3_auto_merge_disabled),
        ) {
            GitHubApi.setAutoMerge(nodeId, enabled, method.name)
        }
    }

    /** Delete the PR's source branch after a merge. */
    fun deleteBranch(owner: String, repo: String, number: Int, branch: String) {
        if (branch.isBlank()) return
        write(owner, repo, number, UiText.res(R.string.m3_pr_branch_deleted)) {
            GitHubApi.deleteBranch(owner, repo, branch)
        }
    }

    /**
     * Toggle a reaction: read the true state first, then add or delete my own entry.
     * The summary's `total_count` does not say whether I reacted, so list by content and look for me.
     */
    fun toggleReaction(owner: String, repo: String, target: ReactionTarget, kind: ReactionKind) {
        val number = (target as? ReactionTarget.IssueLevel)?.number
            ?: (state.value as? LoadState.Ready)?.value?.issue?.number
            ?: return
        write(owner, repo, number, UiText.res(R.string.m3_reaction_done)) {
            val login = _myLogin.value
            // The GET is the source of truth. Do NOT swallow its failure: an offline/auth error must
            // reach writeError instead of being read as "not reacted" and turning into a POST.
            val listing = when (target) {
                is ReactionTarget.IssueLevel ->
                    GitHubApi.issueReactions(owner, repo, target.number, kind.api)

                is ReactionTarget.CommentLevel ->
                    GitHubApi.issueCommentReactions(owner, repo, target.commentId, kind.api)
            }
            val mine = listing.value.firstOrNull { it.user?.login.equals(login, ignoreCase = true) }

            if (mine != null) {
                GitHubApi.deleteReaction(mine.id)
            } else {
                when (target) {
                    is ReactionTarget.IssueLevel ->
                        GitHubApi.addIssueReaction(owner, repo, target.number, kind.api)

                    is ReactionTarget.CommentLevel ->
                        GitHubApi.addIssueCommentReaction(owner, repo, target.commentId, kind.api)
                }
            }
            // Record local state only after the call really succeeded.
            val key = reactionKey(target, kind)
            _myReactions.value = if (mine != null) _myReactions.value - key else _myReactions.value + key
        }
    }

    private fun reactionKey(target: ReactionTarget, kind: ReactionKind): String = when (target) {
        is ReactionTarget.IssueLevel -> "issue:${kind.api}"
        is ReactionTarget.CommentLevel -> "comment:${target.commentId}:${kind.api}"
    }

    private fun write(
        owner: String,
        repo: String,
        number: Int,
        success: UiText,
        onSuccess: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { block() } }
            _busy.value = false
            result.onSuccess {
                onSuccess?.invoke()
                _message.value = WriteMessage(success, error = false)
                // Reload so new comments appear and the state pill updates.
                refresh(owner, repo, number)
            }.onFailure {
                _message.value = WriteMessage(it.writeError(), error = true)
            }
        }
    }

    private suspend fun fetch(owner: String, repo: String, number: Int): IssueDetailData {
        if (!OfflineStatus.isOnline) {
            localThread(owner, repo, number)?.let { return it }
        }
        val issue = GitHubApi.issue(owner, repo, number)
        // Actions (close/edit/manage/merge) are only offered when the API says this account may do
        // them: a read-only visitor on someone else's repository must not see live buttons.
        val permissions = runCatching { GitHubApi.repo(owner, repo).permissions }.getOrNull()
        // Page through comments/commits/events (10-page cap, same discipline as getAllItems):
        // first-page-only silently truncated long threads — a 300-comment issue showed 30.
        // A later page failing keeps what arrived; a first-page failure still degrades to empty.
        suspend fun <T> allPages(first: suspend (Int) -> ApiResponse<List<T>>): List<T> {
            val out = mutableListOf<T>()
            var page = 1
            while (page <= 10) {
                val r = try {
                    first(page)
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException || out.isEmpty()) throw t
                    break
                }
                out += r.value
                if (!r.hasMore() || r.value.isEmpty()) break
                page++
            }
            return out
        }
        val comments = runCatching {
            allPages { page -> GitHubApi.issueComments(owner, repo, number, page) }
        }.getOrDefault(emptyList())
        // GitHub's issue endpoint marks PRs; the merge state and diff numbers need the PR object.
        val pr = if (issue.isPullRequest) {
            runCatching { GitHubApi.pullRequest(owner, repo, number) }.getOrNull()
        } else {
            null
        }
        // PR commits: the same model the commit screens use, so tapping one opens the diff.
        val commits = if (pr != null) {
            runCatching { allPages { page -> GitHubApi.pullRequestCommits(owner, repo, number, page) } }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        // Timeline state changes. Comment entries are dropped: they are already in `comments`.
        // A failure here (permissions, preview changes) must not blank the screen.
        val events = runCatching {
            allPages { page -> GitHubApi.issueTimeline(owner, repo, number, page) }
                .filter { it.event !in setOf("commented", "reviewed", "committed") }
        }.getOrDefault(emptyList())
        val checks = pr?.head?.sha?.let { sha ->
            runCatching { GitHubApi.checkRuns(owner, repo, sha) }.getOrNull()
        }.orEmpty()
        val autoMerge = pr?.nodeId?.let { runCatching { GitHubApi.autoMergeRequest(it) }.getOrNull() }
        _saved.value = Session.currentAccount()?.login?.let { account ->
            OfflineSaves.has(account, owner, repo, number)
        } ?: false
        // Who may edit each comment; fetched once, the account cannot change mid-screen.
        if (_myLogin.value == null) {
            _myLogin.value = runCatching { Session.currentAccount()?.login }.getOrNull()
        }
        return IssueDetailData(issue, pr, comments, commits, events, checks, autoMerge, permissions)
    }

    /** One issue straight out of the repository pack (body only — comments are not packed). */
    private suspend fun localThread(owner: String, repo: String, number: Int): IssueDetailData? {
        val account = runCatching { Session.currentAccount()?.login }.getOrNull() ?: return null
        val meta = RepoPacks.get(account, owner, repo) ?: return null
        if (!meta.includeIssues) return null
        val issue = RepoPacks.issues(App.getInstance(), meta).firstOrNull { it.number == number }
            ?: return null
        return IssueDetailData(
            issue = issue,
            pullRequest = null,
            comments = emptyList(),
            commits = emptyList(),
            events = emptyList(),
            checks = emptyList(),
            autoMerge = null,
            permissions = null,
            localOnly = true,
        )
    }
}
