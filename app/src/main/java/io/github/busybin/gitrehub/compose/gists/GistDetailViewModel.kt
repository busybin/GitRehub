package io.github.busybin.gitrehub.compose.gists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.UiText
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.compose.common.toUiText
import io.github.busybin.gitrehub.compose.common.writeError
import io.github.busybin.gitrehub.core.auth.Session
import io.github.busybin.gitrehub.core.model.Gist
import io.github.busybin.gitrehub.core.model.GistComment
import io.github.busybin.gitrehub.core.model.GistFile
import io.github.busybin.gitrehub.core.model.GistRevision
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.net.GitHubClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One gist. The list response already has every file, so this only re-reads when opened from a
 * link; files GitHub truncated get their full text from the raw URL on demand.
 */
class GistDetailViewModel : ViewModel() {

    private val _state = MutableStateFlow<LoadState<Gist>>(LoadState.Loading)
    val state: StateFlow<LoadState<Gist>> = _state.asStateFlow()

    /** Full text of files larger than the API inlines, keyed by filename. */
    private val _full = MutableStateFlow<Map<String, String>>(emptyMap())
    val full: StateFlow<Map<String, String>> = _full.asStateFlow()

    private val _loadingFull = MutableStateFlow<Set<String>>(emptySet())
    val loadingFull: StateFlow<Set<String>> = _loadingFull.asStateFlow()

    /** The gist was deleted on GitHub; the screen pops itself. */
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    private val _message = MutableStateFlow<UiText?>(null)
    val message: StateFlow<UiText?> = _message.asStateFlow()

    /** Whether this gist is starred by the signed-in account. */
    private val _starred = MutableStateFlow(false)
    val starred: StateFlow<Boolean> = _starred.asStateFlow()

    private val _starBusy = MutableStateFlow(false)
    val starBusy: StateFlow<Boolean> = _starBusy.asStateFlow()

    /** Comments of the gist; the detail payload only carries their count. */
    private val _comments = MutableStateFlow<List<GistComment>>(emptyList())
    val comments: StateFlow<List<GistComment>> = _comments.asStateFlow()

    private val _revisions = MutableStateFlow<List<GistRevision>>(emptyList())
    val revisions: StateFlow<List<GistRevision>> = _revisions.asStateFlow()

    /** Login of the signed-in account, so the delete action only shows on own gists. */
    private val _myLogin = MutableStateFlow<String?>(null)
    val myLogin: StateFlow<String?> = _myLogin.asStateFlow()

    fun consumeMessage() { _message.value = null }

    private var id: String = ""

    /** Bumped per [load]; a superseded gist's late answers are dropped. */
    private var generation = 0

    /** A comment post is in flight; a second submit (double-tap) is ignored. */
    private var postingComment = false
    private var loaded = false
    private var deleting = false

    fun load(id: String, force: Boolean = false) {
        if (id.isBlank()) return
        if (!force && id == this.id && loaded && _state.value is LoadState.Ready) return
        this.id = id
        loaded = true
        val gen = ++generation
        _full.value = emptyMap()
        viewModelScope.launch {
            val login = runCatching { Session.currentAccount()?.login }.getOrNull()
            val starred = runCatching { GitHubApi.gistStarred(id) }.getOrDefault(false)
            val comments = runCatching { GitHubApi.gistComments(id, 1).value }.getOrDefault(emptyList())
            val revisions = runCatching { GitHubApi.gistRevisions(id) }.getOrDefault(emptyList())
            if (gen == generation) {
                _myLogin.value = login
                _starred.value = starred
                _comments.value = comments
                _revisions.value = revisions
            }
        }
        viewModelScope.launchLoad({ if (gen == generation) _state.value = it }) { GitHubApi.gist(id) }
    }

    fun loadFull(file: GistFile) {
        val url = file.rawUrl ?: return
        val name = file.filename
        if (_full.value.containsKey(name) || name in _loadingFull.value) return
        val gen = generation
        _loadingFull.value = _loadingFull.value + name
        viewModelScope.launch {
            val result = runCatching { GitHubClient.getTextAbsolute(url) }
            result.onSuccess { text ->
                if (gen == generation) _full.value = _full.value + (name to text)
            }
            result.onFailure { _message.value = it.toUiText() }
            _loadingFull.value = _loadingFull.value - name
        }
    }

    fun delete() {
        if (deleting || id.isBlank()) return
        deleting = true
        viewModelScope.launch {
            val result = runCatching { GitHubApi.deleteGist(id) }
            result.onSuccess { _deleted.value = true }
            result.onFailure { _message.value = UiText.res(R.string.m3_gist_delete_failed) }
            deleting = false
        }
    }

    /** Star / unstar; the button flips immediately and rolls back when the call fails. */
    fun toggleStar() {
        if (_starBusy.value) return
        val target = !_starred.value
        _starBusy.value = true
        viewModelScope.launch {
            val ok = runCatching { withContext(Dispatchers.IO) {
                GitHubApi.setGistStarred(id, target)
            } }.isSuccess
            if (ok) {
                _starred.value = target
            } else {
                _message.value = UiText.res(R.string.m3_action_failed)
            }
            _starBusy.value = false
        }
    }

    /**
     * Post a comment and reload the list; a blank comment is a no-op. [onPosted] runs only
     * after the server accepted the comment, so the caller clears its draft then — clearing
     * at tap time lost the text whenever the send failed offline.
     */
    fun addComment(body: String, onPosted: () -> Unit = {}) {
        if (body.isBlank() || postingComment) return
        val gen = generation
        val gid = id
        postingComment = true
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) {
                GitHubApi.createGistComment(gid, body.trim())
            } }
            postingComment = false
            result.onSuccess {
                if (gen == generation) {
                    _comments.value = runCatching { GitHubApi.gistComments(gid, 1).value }
                        .getOrDefault(_comments.value)
                }
                onPosted()
            }.onFailure { _message.value = it.writeError() }
        }
    }
}
