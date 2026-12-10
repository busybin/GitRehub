package io.github.busybin.gitrehub.compose.repos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.App
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.RecentRepos
import io.github.busybin.gitrehub.compose.common.toUiText
import io.github.busybin.gitrehub.compose.common.RepoSeen
import io.github.busybin.gitrehub.core.offline.RepoPackOptions
import io.github.busybin.gitrehub.core.offline.RepoPackPrefs
import io.github.busybin.gitrehub.core.offline.RepoPackSyncer
import io.github.busybin.gitrehub.core.offline.RepoPacks
import io.github.busybin.gitrehub.helper.OfflineStatus
import io.github.busybin.gitrehub.compose.common.UiText
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.compose.data.LanguageSlice
import io.github.busybin.gitrehub.compose.data.RepoStats
import io.github.busybin.gitrehub.core.auth.Session
import io.github.busybin.gitrehub.core.model.Repo
import io.github.busybin.gitrehub.core.model.User
import io.github.busybin.gitrehub.core.model.WatchLevel
import io.github.busybin.gitrehub.core.net.GitHubApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RepoDetail(
    val repo: Repo,
    val readmeHtml: String?,
    /** Null when the starred check itself failed: unknown, not "not starred". */
    val starring: Boolean?,
    val watching: Boolean = false,
    /** Watching with every notification blocked ("ignore"). */
    val watchIgnored: Boolean = false,
    val languages: List<LanguageSlice> = emptyList(),
    val contributors: List<User> = emptyList(),
    val counts: RepoStats.RepoCounts = RepoStats.RepoCounts(),
    /** What changed since the user last opened this repository; null on the first visit. */
    val digest: RepoDigest? = null,
    /** True when the screen was filled from the offline pack instead of the network. */
    val localOnly: Boolean = false,
    /** When the offline pack shown here was synced (0 when this is not a local render). */
    val packSyncedAt: Long = 0L,
)

/** "Since your last visit": commits, issue/PR activity and a release, all from local bookkeeping. */
data class RepoDigest(
    val since: Long,
    val commits: Int,
    /** The commit query is capped at 100; the card shows "100+" instead of pretending to know. */
    val commitsCapped: Boolean = false,
    val threads: Int = 0,
    val releaseTag: String? = null,
)

class RepoDetailViewModel : ViewModel() {

    private val _state = MutableStateFlow<LoadState<RepoDetail>>(LoadState.Loading)
    val state: StateFlow<LoadState<RepoDetail>> = _state.asStateFlow()

    private val _starBusy = MutableStateFlow(false)
    val starBusy: StateFlow<Boolean> = _starBusy.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private var owner: String = ""
    private var name: String = ""

    /**
     * Bumped by every [load]. Async completions captured against an older generation (the user
     * opened another repository meanwhile) are dropped instead of overwriting the new page;
     * [fetch] also takes owner/name as parameters so a superseded fetch cannot read the new
     * repository's fields halfway through.
     */
    private var generation = 0

    /** One-shot message (star / fork success or failure); the Compose layer clears it after consuming. */
    private val _message = MutableStateFlow<UiText?>(null)
    val message: StateFlow<UiText?> = _message.asStateFlow()

    fun consumeMessage() { _message.value = null }

    /** Pull-to-refresh: refetch in place so the page stays visible instead of flashing the spinner. */
    fun refresh() {
        if (_refreshing.value || owner.isBlank() || name.isBlank()) return
        _refreshing.value = true
        val gen = generation
        val o = owner
        val n = name
        viewModelScope.launch {
            val result = runCatching { fetch(o, n, gen) }
            if (gen == generation) {
                result.onSuccess { _state.value = LoadState.Ready(it) }
                // Keep the old rows, but say the refresh failed: otherwise pull-to-refresh just
                // stopped spinning with no sign of what happened.
                result.onFailure { _message.value = it.toUiText() }
            }
            _refreshing.value = false
        }
    }

    fun load(owner: String, name: String, force: Boolean = false) {
        if (!force && this.owner == owner && this.name == name && _state.value is LoadState.Ready) return
        this.owner = owner
        this.name = name
        val gen = ++generation
        // Reset per-repo action state, otherwise the previous repo's "forked"/"watching" leaks in.
        _forked.value = false
        _forkBusy.value = false
        _forkOwned.value = false
        _forkFullName.value = null
        _watchBusy.value = false
        viewModelScope.launchLoad({ if (gen == generation) _state.value = it }) { fetch(owner, name, gen) }
    }

    private suspend fun fetch(owner: String, name: String, gen: Int): RepoDetail {
        val context = App.getInstance()
        // Browsing starts here, not in the list: this is the one place a repository is really opened.
        RecentRepos.record("$owner/$name")
        val account = runCatching { Session.currentAccount()?.login }.getOrNull()
        val pack = account?.let { RepoPacks.get(it, owner, name) }
        if (pack != null && !OfflineStatus.isOnline) {
            val localRepo = RepoPacks.repoObject(context, pack)
            if (localRepo != null) {
                return RepoDetail(
                    repo = localRepo,
                    readmeHtml = RepoPacks.readmeHtml(context, pack),
                    starring = null,
                    localOnly = true,
                    packSyncedAt = pack.syncedAt,
                )
            }
        }
        // Online: refresh the pack in the background when the branch moved.
        if (pack != null && OfflineStatus.isOnline) {
            viewModelScope.launch {
                if (pack.autoSync && RepoPackPrefs.isEnabled() &&
                    !RepoPackSyncer.isKnown("$owner/$name") &&
                    runCatching { RepoPackSyncer.isStale(pack) }.getOrDefault(false)
                ) {
                    RepoPackSyncer.enqueue(
                        context, owner, name,
                        RepoPackOptions(
                            includeSmall = pack.includeSmall,
                            includeLarge = pack.includeLarge,
                            includeIssues = pack.includeIssues,
                            autoSync = pack.autoSync,
                        ),
                        auto = true,
                    )
                }
            }
        }
        val repo = GitHubApi.repo(owner, name)
        return coroutineScope {
            // Fire all requests in parallel; the detail screen is slow enough already.
            val readmeDeferred = async {
                runCatching { GitHubApi.readmeHtml(owner, name) }.getOrNull()
            }
            val starringDeferred = async {
                runCatching { GitHubApi.isStarred(owner, name) }.getOrNull()
            }
            // No subscription resource (404) means "not watching"; any failure reads the same way.
            val subscriptionDeferred = async {
                runCatching { GitHubApi.repoSubscription(owner, name) }.getOrNull()
            }
            val languagesDeferred = async {
                runCatching { RepoStats.languages(owner, name) }.getOrDefault(emptyList())
            }
            val contributorsDeferred = async {
                runCatching { GitHubApi.contributors(owner, name, 1).value }.getOrDefault(emptyList())
            }
            val digestDeferred = async { runCatching { loadDigest(repo.nameWithOwner) }.getOrNull() }
            val countsDeferred = async {
                runCatching { RepoStats.counts(owner, name, repo.openIssuesCount) }
                    .getOrDefault(RepoStats.RepoCounts())
            }
            // One's own repos cannot be forked again, so the button is greyed out instead of toggled.
            val currentLogin = runCatching { Session.currentAccount()?.login }.getOrNull()
            if (gen == generation) {
                _forkOwned.value = currentLogin != null && repo.owner?.login == currentLogin
            }
            val subscription = subscriptionDeferred.await()
            RepoDetail(
                repo = repo,
                readmeHtml = readmeDeferred.await(),
                starring = starringDeferred.await(),
                // `ignored` alone still means "subscribed but muted", which the button must show.
                watching = subscription != null && (subscription.subscribed || subscription.ignored),
                watchIgnored = subscription?.ignored == true,
                languages = languagesDeferred.await(),
                contributors = contributorsDeferred.await(),
                counts = countsDeferred.await(),
                digest = digestDeferred.await(),
            )
        }
    }

    /** Description / homepage / topics (`PATCH /repos` + `PUT /topics`). */
    fun editRepo(description: String, homepage: String, topics: List<String>) {
        if (_editBusy.value) return
        val o = owner
        val n = name
        val gen = generation
        _editBusy.value = true
        viewModelScope.launch {
            val result = runCatching {
                GitHubApi.editRepo(o, n, description, homepage, topics)
            }
            _editBusy.value = false
            if (gen == generation) {
                result.onSuccess {
                    _message.value = UiText.res(R.string.m3_repo_edit_saved)
                    load(o, n, force = true)
                }.onFailure { _message.value = UiText.res(R.string.m3_action_failed) }
            }
        }
    }

    private val _editBusy = MutableStateFlow(false)
    val editBusy: StateFlow<Boolean> = _editBusy.asStateFlow()

    fun toggleStar() {
        val current = (_state.value as? LoadState.Ready)?.value ?: return
        if (_starBusy.value) return
        val o = owner
        val n = name
        val gen = generation
        _starBusy.value = true
        viewModelScope.launch {
            val target = current.starring != true
            val ok = runCatching { GitHubApi.setStarred(o, n, target) }.isSuccess
            if (ok) {
                if (gen == generation) {
                    // Write back onto the freshest state, not the tap-time copy: a refresh that
                    // landed meanwhile must not be overwritten by the older snapshot.
                    (_state.value as? LoadState.Ready)?.value?.let { latest ->
                        _state.value = LoadState.Ready(latest.copy(starring = target))
                    }
                }
            } else {
                _message.value = UiText.res(R.string.m3_action_failed)
            }
            _starBusy.value = false
        }
    }

    private val _forkBusy = MutableStateFlow(false)
    val forkBusy: StateFlow<Boolean> = _forkBusy.asStateFlow()

    /** The repository belongs to the current account, so forking is not possible (grey button). */
    private val _forkOwned = MutableStateFlow(false)
    val forkOwned: StateFlow<Boolean> = _forkOwned.asStateFlow()

    /** A fork was created in this session; the button turns blue and opens it on the next tap. */
    private val _forked = MutableStateFlow(false)
    val forked: StateFlow<Boolean> = _forked.asStateFlow()

    private val _forkFullName = MutableStateFlow<String?>(null)
    val forkFullName: StateFlow<String?> = _forkFullName.asStateFlow()

    private val _watchBusy = MutableStateFlow(false)
    val watchBusy: StateFlow<Boolean> = _watchBusy.asStateFlow()

    /** Fork, with an optional new name and "default branch only" (GitHub's `default_branch_only`). */
    fun forkRepo(forkName: String, defaultBranchOnly: Boolean) {
        if (_forkBusy.value) return
        val o = owner
        val n = name
        val gen = generation
        _forkBusy.value = true
        viewModelScope.launch {
            val newName = forkName.trim().takeIf { it.isNotEmpty() && it != n }
            val result = runCatching {
                GitHubApi.forkRepo(o, n, newName, defaultBranchOnly)
            }.getOrNull()
            if (gen != generation) {
                _forkBusy.value = false
                return@launch
            }
            if (result != null) {
                _forked.value = true
                val login = runCatching { Session.currentAccount()?.login }.getOrNull()
                _forkFullName.value = result.fullName.takeIf { it.contains('/') }
                    ?: listOfNotNull(login, result.name.ifBlank { forkName }).joinToString("/")
                _message.value = UiText.res(R.string.m3_fork_started)
            } else {
                _message.value = UiText.res(R.string.m3_action_failed)
            }
            _forkBusy.value = false
        }
    }

    /**
     * Set the subscription: [WatchLevel.ALL] for everything, [WatchLevel.IGNORED] for "block all
     * notifications", `null` to unwatch. The button follows the returned state.
     */
    fun setWatch(level: WatchLevel?) {
        val current = (_state.value as? LoadState.Ready)?.value ?: return
        if (_watchBusy.value) return
        val o = owner
        val n = name
        val gen = generation
        _watchBusy.value = true
        viewModelScope.launch {
            val ok = runCatching { GitHubApi.setWatchLevel(o, n, level) }.isSuccess
            if (ok) {
                if (gen == generation) {
                    (_state.value as? LoadState.Ready)?.value?.let { latest ->
                        _state.value = LoadState.Ready(
                            latest.copy(
                                watching = level != null,
                                watchIgnored = level == WatchLevel.IGNORED,
                            )
                        )
                    }
                }
            } else {
                _message.value = UiText.res(R.string.m3_action_failed)
            }
            _watchBusy.value = false
        }
    }

    /**
     * Reads the previous visit's timestamp, then records this one. Three cheap requests: commits,
     * one page of "issues updated since" (total from the Link header) and the latest release.
     */
    private suspend fun loadDigest(fullName: String): RepoDigest? {
        val since = RepoSeen.lastSeen(fullName)
        if (since <= 0L) {
            RepoSeen.markSeen(fullName)
            return null
        }
        val iso = java.time.Instant.ofEpochMilli(since).toString()
        val commits = runCatching { GitHubApi.commitsSince(owner, name, iso) }.getOrNull()
        val threads = runCatching { GitHubApi.issuesSince(owner, name, iso) }.getOrNull()
        val release = runCatching { GitHubApi.releases(owner, name, 1).value.firstOrNull() }
            .getOrNull()
            ?.takeIf { (it.published?.toEpochMilli() ?: 0L) > since }
        // Only a fully answered digest counts as seen; marking on partial failure silently
        // swallowed the "since your last visit" card for changes the user never saw.
        if (commits != null && threads != null) RepoSeen.markSeen(fullName)
        val commitCount = commits?.value?.size ?: 0
        val threadCount = threads?.let { it.links.last ?: it.value.size } ?: 0
        if (commitCount == 0 && threadCount == 0 && release == null) return null
        return RepoDigest(
            since = since,
            commits = commitCount,
            commitsCapped = commitCount >= 100,
            threads = threadCount,
            releaseTag = release?.title,
        )
    }
}
