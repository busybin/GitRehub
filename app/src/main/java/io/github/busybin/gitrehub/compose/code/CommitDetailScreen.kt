package io.github.busybin.gitrehub.compose.code

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.AsyncContent
import io.github.busybin.gitrehub.compose.common.Avatar
import io.github.busybin.gitrehub.compose.common.MetaText
import io.github.busybin.gitrehub.compose.common.Pill
import io.github.busybin.gitrehub.compose.common.relativeTime
import io.github.busybin.gitrehub.core.model.Commit
import io.github.busybin.gitrehub.core.model.CommitFile
import io.github.busybin.gitrehub.helper.AppHelper
import io.github.busybin.gitrehub.helper.BrowserLauncher
import kotlinx.coroutines.launch

/** Diffs longer than this start collapsed: a huge commit used to lay out every line at once. */
private const val AUTO_COLLAPSE_LINES = 80

/**
 * Commit detail plus diff.
 *
 * All data arrives at once: `files[].patch` in the `commits/{sha}` response is the unified diff, so
 * it just gets coloured line by line; no need to parse the `Accept: ...diff` plain text.
 *
 * Large commits get a file index at the top (tap a path to jump to it) and each diff starts
 * collapsed past [AUTO_COLLAPSE_LINES] lines.
 */
@Composable
fun CommitDetailScreen(owner: String, repo: String, sha: String) {
    val vm: CommitDetailViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Explicit user choice per file path; absent means "use the default for its size".
    val expandedOverrides = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(owner, repo, sha) { vm.load(owner, repo, sha) }

    AsyncContent(state = state, onRetry = { vm.load(owner, repo, sha, force = true) }) { commit ->
        val files = commit.files
        val hasIndex = files.size > 1
        // Fallback keeps the "open" exit even for an older/partial response without html_url.
        val commitUrl = commit.htmlUrl ?: "https://github.com/$owner/$repo/commit/$sha"
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { CommitHeader(commit) }
            if (hasIndex) {
                item {
                    FileIndex(files) { index ->
                        scope.launch { listState.animateScrollToItem(index + 2) }
                    }
                }
            }
            if (files.isEmpty()) {
                item {
                    Column {
                        Text(
                            text = stringResource(R.string.m3_commit_no_diff),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        OpenInGitHubButton(commitUrl)
                    }
                }
            } else {
                itemsIndexed(files, key = { _, file -> file.filename ?: file.sha ?: "file" }) { _, file ->
                    val path = file.filename.orEmpty()
                    val lines = remember(file.patch) { file.patch?.lineSequence()?.count() ?: 0 }
                    val expanded = expandedOverrides[path] ?: (lines <= AUTO_COLLAPSE_LINES)
                    FileDiff(
                        file = file,
                        lineCount = lines,
                        expanded = expanded,
                        commitUrl = commitUrl,
                        onToggle = { expandedOverrides[path] = !expanded },
                    )
                }
                item {
                    Text(
                        text = stringResource(R.string.m3_commit_diff_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Compact list of the changed paths; tapping one scrolls to that diff card. */
@Composable
private fun FileIndex(files: List<CommitFile>, onJump: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                text = stringResource(R.string.m3_commit_jump_files, files.size),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            files.forEachIndexed { index, file ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onJump(index) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = file.filename.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "+${file.additions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "−${file.deletions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommitHeader(commit: Commit) {
    val message = commit.message
    val author = commit.authorName
    val date = commit.date
    val stats = commit.stats
    val colors = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = message.lineSequence().firstOrNull().orEmpty(),
                style = MaterialTheme.typography.titleMedium,
            )
            if (message.lineSequence().count() > 1) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = message.lineSequence().drop(1).joinToString("\n").trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(commit.author?.avatarUrl, size = 26.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = author ?: stringResource(R.string.m3_status_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    MetaText(relativeTime(date))
                }
                val context = LocalContext.current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { AppHelper.copyToClipboard(context, commit.sha) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = commit.shortSha,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        // A monospace identifier, not an accent: only the copy affordance is actionable.
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.m3_copy_sha),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (stats != null) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(
                        "+${stats.additions}",
                        container = colors.primaryContainer,
                        content = colors.onPrimaryContainer,
                    )
                    Pill(
                        "−${stats.deletions}",
                        container = colors.errorContainer,
                        content = colors.onErrorContainer,
                    )
                    Pill(stringResource(R.string.m3_commit_files_changed, commit.files.size))
                }
            }
        }
    }
}

/** One file's change: header (path + added/removed counts) plus the patch coloured line by line. */
@Composable
private fun FileDiff(
    file: CommitFile,
    lineCount: Int,
    expanded: Boolean,
    commitUrl: String,
    onToggle: () -> Unit,
) {
    val patch = file.patch
    val colors = MaterialTheme.colorScheme
    val canCollapse = !patch.isNullOrBlank() && lineCount > AUTO_COLLAPSE_LINES
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = file.filename.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                )
                if (file.status != null && file.status != "modified") {
                    Spacer(Modifier.width(6.dp))
                    Pill(stringResource(fileStatusLabel(file.status!!)))
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "+${file.additions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
                Text(
                    text = "−${file.deletions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.error,
                )
            }
            when {
                patch.isNullOrBlank() -> {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.m3_commit_patch_too_big),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    // No patch means there is nothing to expand here; the browser is the exit.
                    OpenInGitHubButton(commitUrl)
                }

                canCollapse && !expanded -> {
                    TextButton(onClick = onToggle) {
                        Text(stringResource(R.string.m3_commit_show_diff, lineCount))
                    }
                }

                else -> {
                    Spacer(Modifier.height(8.dp))
                    DiffLines(patch)
                    if (canCollapse) {
                        TextButton(onClick = onToggle) {
                            Text(stringResource(R.string.m3_commit_hide_diff))
                        }
                    }
                }
            }
        }
    }
}

/** Rows composed for one expanded file; the rest collapses to a note (see m3_diff_more_lines). */
private const val MAX_DIFF_LINES = 300

@Composable
private fun DiffLines(patch: String) {
    val colors = MaterialTheme.colorScheme
    val allLines = remember(patch) { patch.lines() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(vertical = 6.dp),
    ) {
        allLines.take(MAX_DIFF_LINES).forEach { line ->
            val (background, textColor) = when {
                line.startsWith("@@") -> null to MaterialTheme.colorScheme.onSurfaceVariant
                line.startsWith("+") -> colors.primaryContainer to colors.onPrimaryContainer
                line.startsWith("-") -> colors.errorContainer to colors.onErrorContainer
                line.startsWith("\\") -> null to MaterialTheme.colorScheme.onSurfaceVariant
                else -> null to MaterialTheme.colorScheme.onSurface
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (background != null) Modifier.background(background) else Modifier)
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    text = line.ifEmpty { " " },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = textColor,
                )
            }
        }
        if (allLines.size > MAX_DIFF_LINES) {
            Text(
                text = stringResource(R.string.m3_diff_more_lines, allLines.size - MAX_DIFF_LINES),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/** The only way out of a missing/oversized diff: the commit on GitHub. */
@Composable
private fun OpenInGitHubButton(url: String) {
    val context = LocalContext.current
    TextButton(onClick = { BrowserLauncher.open(context, url) }) {
        Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.m3_open_on_github))
    }
}

private fun fileStatusLabel(status: String): Int = when (status) {
    "added" -> R.string.m3_commit_status_added
    "removed" -> R.string.m3_commit_status_removed
    "renamed" -> R.string.m3_commit_status_renamed
    "copied" -> R.string.m3_commit_status_copied
    "changed" -> R.string.m3_commit_status_changed
    else -> R.string.m3_commit_status_modified
}
