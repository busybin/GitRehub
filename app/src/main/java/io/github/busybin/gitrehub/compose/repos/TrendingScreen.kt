package io.github.busybin.gitrehub.compose.repos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.AsyncContent
import io.github.busybin.gitrehub.compose.common.LocalTokens

/**
 * Trending repos. Approximated with the search API (see [TrendingViewModel]), which is why the list
 * has a time-window switcher; tapping a repo opens the normal detail screen ([onOpenRepo]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrendingScreen(onOpenRepo: (String) -> Unit) {
    val vm: TrendingViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val period by vm.period.collectAsStateWithLifecycle()
    val language by vm.language.collectAsStateWithLifecycle()
    val deltas by vm.lastDeltas.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val tokens = LocalTokens.current

    LaunchedEffect(Unit) { vm.refresh() }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.space3, vertical = tokens.space2),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TrendingPeriod.entries.forEach { entry ->
                FilterChip(
                    selected = period == entry,
                    onClick = { vm.setPeriod(entry) },
                    label = { Text(stringResource(entry.labelRes)) },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = language == null,
                onClick = { vm.setLanguage(null) },
                label = { Text(stringResource(R.string.m3_trending_any_language)) },
            )
            TrendingViewModel.LANGUAGES.forEach { slug ->
                FilterChip(
                    selected = language == slug,
                    onClick = { vm.setLanguage(slug) },
                    label = { Text(TrendingViewModel.labelFor(slug)) },
                )
            }
        }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refresh() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            AsyncContent(state = state, onRetry = { vm.refresh() }) { repos ->
                if (repos.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.m3_trending_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    return@AsyncContent
                }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(tokens.listPadding),
                    verticalArrangement = Arrangement.spacedBy(tokens.itemSpacing),
                ) {
                    // Trending rows come from parsed HTML, not the API, so `Repo.id` is always the
                    // default 0 — keying on it collapsed every row to key "0" and Compose threw
                    // "Key "0" was already used". `fullName` is always present and unique here:
                    // the parser rejects rows that are not an exact `owner/name`.
                    items(repos, key = { it.nameWithOwner }) { repo ->
                        RepoCard(repo, onOpenRepo, delta = deltas[repo.nameWithOwner])
                    }
                }
            }
        }
    }
}
