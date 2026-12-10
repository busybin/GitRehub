package io.github.busybin.gitrehub.compose.code

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.core.model.SearchCode
import io.github.busybin.gitrehub.core.net.GitHubApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Repository code-search results. Held in a ViewModel (not screen `remember`) so rotation
 * keeps them; the query text itself stays saveable screen state.
 */
class CodeSearchViewModel : ViewModel() {

    private val _state = MutableStateFlow<LoadState<List<SearchCode>>>(LoadState.Loading)
    val state: StateFlow<LoadState<List<SearchCode>>> = _state.asStateFlow()

    private val _searched = MutableStateFlow(false)
    val searched: StateFlow<Boolean> = _searched.asStateFlow()

    private var busy = false

    fun search(owner: String, repo: String, text: String) {
        val query = text.trim()
        if (query.isEmpty() || busy) return
        busy = true
        _searched.value = true
        viewModelScope.launchLoad({ _state.value = it }) {
            try {
                GitHubApi.searchCode("repo:$owner/$repo $query", page = 1).value.items
            } finally {
                busy = false
            }
        }
    }
}
