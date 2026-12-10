package io.github.busybin.gitrehub.compose

import android.net.Uri

/** Every navigation destination of the modern UI, in one place. */
object Routes {
    const val LOGIN = "login"
    const val ADD_ACCOUNT = "add-account"
    const val DEVICE_LOGIN = "device-login"
    const val DEVICE_LOGIN_ADD = "device-login-add"
    const val ACCOUNTS = "accounts"
    const val FEED = "feed"
    const val REPOS = "repos"
    const val MY_WORK = "my-work"
    const val TRENDING = "trending"
    const val NOTIFICATIONS = "notifications"
    const val PROFILE = "profile"
    const val USER = "user/{login}"
    const val SEARCH = "search"
    const val GISTS = "gists?login={login}"
    const val GIST = "gist/{id}"
    const val GIST_EDIT = "gist-edit?id={id}"
    const val SHARE = "share"
    const val DRAFTS = "drafts"
    const val SAVED = "saved"
    const val SAVED_THREAD = "saved-thread/{owner}/{repo}/{number}"
    const val SETTINGS = "settings"
    const val REPO = "repo/{owner}/{name}"
    const val ISSUES = "issues/{owner}/{repo}?kind={kind}"
    const val ISSUE = "issue/{owner}/{repo}/{number}"
    const val PR_FILES = "pr-files/{owner}/{repo}/{number}"
    const val NEW_ISSUE = "new-issue/{owner}/{repo}"
    const val NEW_PULL = "new-pull/{owner}/{repo}?base={base}&head={head}"
    const val COMMIT = "commit/{owner}/{repo}?sha={sha}"
    const val COMMITS = "commits/{owner}/{repo}?ref={ref}"
    const val RELEASES = "releases/{owner}/{repo}"
    const val RELEASE_EDIT = "release-edit/{owner}/{repo}?id={id}"
    const val COMPARE = "compare/{owner}/{repo}?base={base}&head={head}"
    const val DISCUSSIONS = "discussions/{owner}/{repo}"
    const val DISCUSSION = "discussion/{owner}/{repo}/{number}"
    const val NEW_DISCUSSION = "new-discussion/{owner}/{repo}"
    const val LABELS = "labels/{owner}/{repo}"
    const val MILESTONES = "milestones/{owner}/{repo}"
    const val ACTIONS = "actions/{owner}/{repo}"
    const val RUN_LOGS = "run-logs/{owner}/{repo}/{runId}"
    const val BRANCHES = "branches/{owner}/{repo}?kind={kind}"
    const val STARGAZERS = "stargazers/{owner}/{repo}"
    const val WATCHERS = "watchers/{owner}/{repo}"
    const val FORKS = "forks/{owner}/{repo}"
    const val CONTRIBUTORS = "contributors/{owner}/{repo}"
    const val REPO_ACTIVITY = "repo-activity/{owner}/{repo}"
    const val INSIGHTS = "insights/{owner}/{repo}"
    const val CODE = "code/{owner}/{repo}?ref={ref}&path={path}"
    const val FILE = "file/{owner}/{repo}?path={path}&ref={ref}"
    const val FILE_HISTORY = "file-history/{owner}/{repo}?path={path}&ref={ref}"
    const val EDIT_FILE = "edit-file/{owner}/{repo}?path={path}&ref={ref}"
    const val CODE_SEARCH = "code-search/{owner}/{repo}?ref={ref}"

    /** Read-only top-level destinations an external link or shortcut may legitimately open. */
    private val EXTERNAL_SIMPLE = setOf(
        FEED, REPOS, MY_WORK, TRENDING, NOTIFICATIONS, PROFILE, SEARCH, SHARE, DRAFTS, SAVED, "gists",
    )

    /** Parameterised content destinations (first segment) an external link may open. */
    private val EXTERNAL_PARAMETERISED = setOf(
        "user", "repo", "issues", "issue", "pr-files", "commit", "commits", "releases",
        "compare", "discussions", "discussion", "actions", "run-logs", "branches",
        "stargazers", "watchers", "forks", "contributors", "repo-activity", "insights",
        "code", "file", "file-history", "code-search", "labels", "milestones", "gist",
        "saved-thread",
    )

    /**
     * Whether [route] may be honoured when it arrives from outside the app (an intent extra
     * anyone installed can set). Content screens only: settings, account management and every
     * write/edit destination stay unreachable from an external intent, so a hostile app cannot
     * park the user on a phishing-shaped copy of one of those screens.
     */
    fun isExternalRoute(route: String): Boolean {
        if (route.isEmpty() || route.length > 1024) return false
        if (route.startsWith("/") || route.contains("://") || route.contains('\\')) return false
        if (route.any { it <= ' ' }) return false
        val path = route.substringBefore('?')
        if (path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return false
        // Percent-encoded separators must not smuggle segment boundaries or dot segments past
        // the checks above: navigation decodes them back into '/' or '..' after matching, and
        // the decoded owner/repo would then be spliced into API paths unescaped.
        val loweredPath = path.lowercase()
        if (loweredPath.contains("%2f") || loweredPath.contains("%5c")) return false
        if (path.split('/').any { it.lowercase().contains("%2e") }) return false
        val loweredQuery = route.substringAfter('?', "").lowercase()
        if (loweredQuery.contains("%2f") || loweredQuery.contains("%5c")) return false
        val first = path.substringBefore('/')
        return first in EXTERNAL_SIMPLE || first in EXTERNAL_PARAMETERISED
    }

    fun repo(owner: String, name: String) = "repo/${Uri.encode(owner)}/${Uri.encode(name)}"

    fun user(login: String) = "user/${Uri.encode(login)}"

    /** `null` opens the signed-in account's own gists (secret ones included). */
    fun gists(login: String? = null) = "gists?login=${Uri.encode(login.orEmpty())}"

    fun gist(id: String) = "gist/${Uri.encode(id)}"

    fun gistEdit(id: String? = null) = "gist-edit?id=${Uri.encode(id.orEmpty())}"

    fun releases(owner: String, repo: String) = "releases/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun releaseEdit(owner: String, repo: String, id: Long? = null) =
        "release-edit/${Uri.encode(owner)}/${Uri.encode(repo)}?id=${id ?: 0}"

    fun compare(owner: String, repo: String, base: String, head: String) =
        "compare/${Uri.encode(owner)}/${Uri.encode(repo)}?base=${Uri.encode(base)}&head=${Uri.encode(head)}"

    fun discussions(owner: String, repo: String) = "discussions/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun discussion(owner: String, repo: String, number: Int) =
        "discussion/${Uri.encode(owner)}/${Uri.encode(repo)}/$number"

    fun newDiscussion(owner: String, repo: String) = "new-discussion/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun actions(owner: String, repo: String) = "actions/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun labels(owner: String, repo: String) = "labels/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun milestones(owner: String, repo: String) = "milestones/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun runLogs(owner: String, repo: String, runId: Long) = "run-logs/${Uri.encode(owner)}/${Uri.encode(repo)}/$runId"

    fun issues(owner: String, repo: String, kind: String = "issue") =
        "issues/${Uri.encode(owner)}/${Uri.encode(repo)}?kind=$kind"

    fun issue(owner: String, repo: String, number: Int) = "issue/${Uri.encode(owner)}/${Uri.encode(repo)}/$number"

    fun savedThread(owner: String, repo: String, number: Int) =
        "saved-thread/${Uri.encode(owner)}/${Uri.encode(repo)}/$number"

    fun prFiles(owner: String, repo: String, number: Int) = "pr-files/${Uri.encode(owner)}/${Uri.encode(repo)}/$number"

    fun newIssue(owner: String, repo: String) = "new-issue/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun newPull(owner: String, repo: String, base: String = "", head: String = "") =
        "new-pull/${Uri.encode(owner)}/${Uri.encode(repo)}?base=${Uri.encode(base)}&head=${Uri.encode(head)}"

    fun commit(owner: String, repo: String, sha: String) =
        "commit/${Uri.encode(owner)}/${Uri.encode(repo)}?sha=${Uri.encode(sha)}"

    fun commits(owner: String, repo: String, ref: String) =
        "commits/${Uri.encode(owner)}/${Uri.encode(repo)}?ref=${Uri.encode(ref)}"

    fun branches(owner: String, repo: String, kind: String = "branch") =
        "branches/${Uri.encode(owner)}/${Uri.encode(repo)}?kind=$kind"

    fun stargazers(owner: String, repo: String) = "stargazers/${Uri.encode(owner)}/${Uri.encode(repo)}"
    fun watchers(owner: String, repo: String) = "watchers/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun forks(owner: String, repo: String) = "forks/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun contributors(owner: String, repo: String) = "contributors/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun repoActivity(owner: String, repo: String) = "repo-activity/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun insights(owner: String, repo: String) = "insights/${Uri.encode(owner)}/${Uri.encode(repo)}"

    fun code(owner: String, repo: String, ref: String? = null, path: String = "") =
        "code/${Uri.encode(owner)}/${Uri.encode(repo)}?ref=${Uri.encode(ref.orEmpty())}&path=${Uri.encode(path)}"

    fun file(owner: String, repo: String, path: String, ref: String? = null) =
        "file/${Uri.encode(owner)}/${Uri.encode(repo)}?path=${Uri.encode(path)}&ref=${Uri.encode(ref.orEmpty())}"

    fun fileHistory(owner: String, repo: String, path: String, ref: String? = null) =
        "file-history/${Uri.encode(owner)}/${Uri.encode(repo)}?path=${Uri.encode(path)}&ref=${Uri.encode(ref.orEmpty())}"

    fun editFile(owner: String, repo: String, path: String, ref: String? = null) =
        "edit-file/${Uri.encode(owner)}/${Uri.encode(repo)}?path=${Uri.encode(path)}&ref=${Uri.encode(ref.orEmpty())}"

    fun codeSearch(owner: String, repo: String, ref: String? = null) =
        "code-search/${Uri.encode(owner)}/${Uri.encode(repo)}?ref=${Uri.encode(ref.orEmpty())}"
}
