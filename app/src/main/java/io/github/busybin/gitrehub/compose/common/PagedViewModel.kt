package io.github.busybin.gitrehub.compose.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One page of results from GitHub's page/per_page pagination. */
data class PageResult<T>(val items: List<T>, val hasMore: Boolean)

/**
 * Minimal paging ViewModel: [refresh] reloads from page 1, [loadMore] appends the next page.
 *
 * A refresh keeps the previously loaded rows on screen (the pull-to-refresh indicator reports the
 * progress) so scrolling does not jump back to a full-screen spinner.
 */
abstract class PagedViewModel<T> : ViewModel() {

    private val _state = MutableStateFlow<LoadState<List<T>>>(LoadState.Loading)
    val state: StateFlow<LoadState<List<T>>> = _state.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    private val _hasMore = MutableStateFlow(true)
    val hasMore: StateFlow<Boolean> = _hasMore.asStateFlow()

    /**
     * Last "next page" failure. A silently swallowed one looked like "there is nothing more", so
     * the footer shows a retry instead, and repeated failed requests are not issued on every scroll.
     */
    private val _loadMoreError = MutableStateFlow<UiText?>(null)
    val loadMoreError: StateFlow<UiText?> = _loadMoreError.asStateFlow()

    /**
     * Failure of the most recent refresh. Kept separate from [state]: rows already painted from the
     * disk snapshot stay readable, but "the refresh failed" must be visible somewhere, otherwise
     * stale cached rows look like a successful load that simply returned nothing new.
     */
    private val _refreshError = MutableStateFlow<UiText?>(null)
    val refreshError: StateFlow<UiText?> = _refreshError.asStateFlow()

    /** Clears the refresh failure (called after showing it once, e.g. a toast). */
    fun clearRefreshError() {
        _refreshError.value = null
    }

    private val accumulated = mutableListOf<T>()
    private var page = 0
    private var inFlight = false

    /** A refresh asked for while one was running (a filter tap, for instance) runs right after it. */
    private var refreshQueued = false

    protected abstract suspend fun fetch(page: Int): PageResult<T>

    /**
     * Stable identity of one row for cross-page de-duplication, or null when the model has none.
     *
     * Lists ordered by activity shift under pagination: an item created between page 1 and
     * page 2 pushes the boundary row onto both pages. Without de-duplication that row enters
     * the list twice, and screens keying LazyColumn rows by the same identity crash on the
     * duplicate key. Subclasses with a stable id/sha/login override this.
     */
    protected open fun itemKey(item: T): Any? = null

    /**
     * Optional: the same page, served **only** from the HTTP disk cache (no network).
     *
     * When a screen implements this, [refresh] paints it first, so opening the app shows the last
     * visit immediately (with the refresh indicator running) instead of an empty skeleton while the
     * request goes out. Returning null/empty means "nothing on disk" and changes nothing.
     * See `RestProvider.get*ServiceCached` for the usual implementation.
     */
    protected open suspend fun fetchCached(page: Int): PageResult<T>? = null

    /** Hook for subclasses that need to prepare (e.g. resolve the logged-in login) before fetching. */
    protected open suspend fun prepare() {}

    /** Hook for subclasses that can explain a specific failure (e.g. a 404 that means "not allowed"). */
    protected open fun errorText(t: Throwable): UiText = t.toUiText()

    fun refresh() {
        if (inFlight) {
            refreshQueued = true
            return
        }
        inFlight = true
        viewModelScope.launch {
            val hadContent = _state.value is LoadState.Ready
            if (hadContent) _refreshing.value = true else _state.value = LoadState.Loading
            try {
                // prepare() may fetch (e.g. the default branch), so it cannot run on main.
                withContext(Dispatchers.IO) { prepare() }
                // Cold start: show what the disk already has, then revalidate.
                if (!hadContent) paintCached()
                val result = withContext(Dispatchers.IO) { fetch(1) }
                accumulated.clear()
                // A shifting upstream list can hand the same row twice inside one fetch (the
                // issues scan walks several upstream pages); the loadMore path already dedupes
                // by itemKey, and refresh must do the same or the duplicate key crashes the list.
                val seen = HashSet<Any>()
                accumulated.addAll(result.items.filter { item ->
                    val key = itemKey(item)
                    key == null || seen.add(key)
                })
                page = 1
                _hasMore.value = result.hasMore
                _state.value = LoadState.Ready(accumulated.toList())
                _refreshError.value = null
                // Fresh first page makes last round's loadMore failure meaningless; leaving it
                // set blocks scroll-triggered loading until the footer retry is tapped.
                _loadMoreError.value = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Anything already on screen (the disk snapshot included) stays: a failed refresh
                // should not throw away readable content.
                if (_state.value !is LoadState.Ready) {
                    _state.value = LoadState.Failure(errorText(t), t)
                } else {
                    // Rows came from the disk snapshot, so without this the screen showed stale
                    // content as if the refresh had succeeded with nothing new.
                    _refreshError.value = errorText(t)
                }
            } finally {
                _refreshing.value = false
                inFlight = false
                drainQueuedRefresh()
            }
        }
    }

    /** Runs a refresh that was requested while another fetch held [inFlight]. */
    private fun drainQueuedRefresh() {
        if (!refreshQueued) return
        refreshQueued = false
        refresh()
    }

    /** Paints [fetchCached] when it has something; the caller keeps the network pass going. */
    private suspend fun paintCached() {
        val cached = runCatching { withContext(Dispatchers.IO) { fetchCached(1) } }.getOrNull() ?: return
        if (cached.items.isEmpty()) return
        accumulated.clear()
        accumulated.addAll(cached.items)
        page = 1
        _hasMore.value = cached.hasMore
        _state.value = LoadState.Ready(accumulated.toList())
        // The network pass is still coming, so keep a spinner on screen.
        _refreshing.value = true
    }

    fun loadMore() {
        if (inFlight || !_hasMore.value || _loadingMore.value) return
        // A previous page failed: wait for the explicit retry instead of hammering the same URL
        // on every scroll tick.
        if (_loadMoreError.value != null) return
        if (_state.value !is LoadState.Ready) return
        inFlight = true
        _loadingMore.value = true
        viewModelScope.launch {
            try {
                val next = page + 1
                val result = withContext(Dispatchers.IO) { fetch(next) }
                if (result.items.isEmpty()) {
                    // Advance anyway so a retry asks for the following page; keep the flag honest.
                    page = next
                    _hasMore.value = result.hasMore
                } else {
                    val seen = accumulated.mapNotNull { itemKey(it) }.toMutableSet()
                    accumulated.addAll(result.items.filter { item ->
                        val key = itemKey(item)
                        key == null || seen.add(key)
                    })
                    page = next
                    _hasMore.value = result.hasMore
                    _state.value = LoadState.Ready(accumulated.toList())
                }
                _loadMoreError.value = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Leaving the screen is not a failure; never render it as one.
                throw e
            } catch (t: Throwable) {
                // keep what we already have; the footer offers a retry
                _loadMoreError.value = errorText(t)
            } finally {
                _loadingMore.value = false
                inFlight = false
                drainQueuedRefresh()
            }
        }
    }

    /** Clears a failed "next page" so [loadMore] runs again (footer retry). */
    fun retryLoadMore() {
        _loadMoreError.value = null
        loadMore()
    }

    /** Replaces a single item in place (e.g. after toggling state). */
    protected fun replaceItem(predicate: (T) -> Boolean, transform: (T) -> T) {
        val index = accumulated.indexOfFirst(predicate)
        if (index >= 0) {
            accumulated[index] = transform(accumulated[index])
            _state.value = LoadState.Ready(accumulated.toList())
        }
    }

    /** Replaces a single item in place by index (used by swipe actions). */
    protected fun replaceAt(index: Int, transform: (T) -> T) {
        if (index in accumulated.indices) {
            accumulated[index] = transform(accumulated[index])
            _state.value = LoadState.Ready(accumulated.toList())
        }
    }

    /** Replaces the whole list without touching the network (used after bulk actions). */
    protected fun publish(items: List<T>) {
        accumulated.clear()
        accumulated.addAll(items)
        _state.value = LoadState.Ready(accumulated.toList())
    }

    /** Snapshot of everything currently loaded (used by bulk actions such as mark-all-read). */
    protected fun currentItems(): List<T> = accumulated.toList()
}
