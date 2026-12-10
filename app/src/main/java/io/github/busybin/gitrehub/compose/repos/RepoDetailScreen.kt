package io.github.busybin.gitrehub.compose.repos

import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Toc
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ForkRight
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.AsyncContent
import io.github.busybin.gitrehub.compose.common.ReadmeTranslationState
import io.github.busybin.gitrehub.compose.common.ReadmeTranslateAction
import io.github.busybin.gitrehub.core.translate.TranslatePrefs
import io.github.busybin.gitrehub.core.translate.TranslateTrigger
import io.github.busybin.gitrehub.compose.common.Avatar
import io.github.busybin.gitrehub.compose.common.ConfirmDialog
import io.github.busybin.gitrehub.compose.common.Downloader
import io.github.busybin.gitrehub.compose.common.HtmlText
import io.github.busybin.gitrehub.compose.common.LinkCopyDialog
import io.github.busybin.gitrehub.compose.common.MetaText
import io.github.busybin.gitrehub.compose.common.Pill
import io.github.busybin.gitrehub.compose.common.OutlineController
import io.github.busybin.gitrehub.compose.common.compactNumber
import io.github.busybin.gitrehub.compose.common.relativeTime
import io.github.busybin.gitrehub.compose.common.rememberDownloader
import io.github.busybin.gitrehub.compose.common.render
import io.github.busybin.gitrehub.compose.common.ToggleActionButton
import io.github.busybin.gitrehub.compose.common.repoBlobBaseUrl
import io.github.busybin.gitrehub.compose.common.repoRawBaseUrl
import io.github.busybin.gitrehub.core.model.WatchLevel
import io.github.busybin.gitrehub.helper.BrowserLauncher
import io.github.busybin.gitrehub.helper.PrefGetter
import io.github.busybin.gitrehub.provider.colors.ColorsProvider
import io.github.busybin.gitrehub.provider.timeline.OutlineSection
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Repository detail — the "do it all in the app" page.
 *
 * Counts are tappable (stars -> stargazers, forks -> fork list), issues and PRs are split with their
 * open counts, branches/tags/contributors carry counts, and there is a language bar, contributor
 * avatars and an activity entry. Features a repo does not have are greyed out; star, fork and watch
 * ask for confirmation first, and an active button (blue) toggles the action back off.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RepoDetailScreen(
    owner: String,
    name: String,
    onOpenIssues: (String, String) -> Unit = { _, _ -> },
    onOpenPulls: (String, String) -> Unit = { _, _ -> },
    onOpenReleases: (String, String) -> Unit = { _, _ -> },
    onOpenCode: (String, String) -> Unit = { _, _ -> },
    onOpenBranches: (String, String) -> Unit = { _, _ -> },
    onOpenTags: (String, String) -> Unit = { _, _ -> },
    onOpenContributors: (String, String) -> Unit = { _, _ -> },
    onOpenStargazers: (String, String) -> Unit = { _, _ -> },
    onOpenWatchers: (String, String) -> Unit = { _, _ -> },
    onOpenForks: (String, String) -> Unit = { _, _ -> },
    onOpenDiscussions: (String, String) -> Unit = { _, _ -> },
    onOpenActions: (String, String) -> Unit = { _, _ -> },
    onOpenActivity: (String, String) -> Unit = { _, _ -> },
    onOpenInsights: (String, String) -> Unit = { _, _ -> },
    onOpenLabels: (String, String) -> Unit = { _, _ -> },
    onOpenMilestones: (String, String) -> Unit = { _, _ -> },
    onOpenUser: (String) -> Unit = {},
    onOpenRepo: (String, String) -> Unit = { _, _ -> },
) {
    // Keyed per repository: the back stack can hold two detail pages (repo -> fork -> back),
    // and one shared VM would race its loads (RepoDetailViewModel also guards by generation).
    val vm: RepoDetailViewModel = viewModel(key = "$owner/$name")
    val state by vm.state.collectAsStateWithLifecycle()
    val starBusy by vm.starBusy.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val forkBusy by vm.forkBusy.collectAsStateWithLifecycle()
    val forkOwned by vm.forkOwned.collectAsStateWithLifecycle()
    val forked by vm.forked.collectAsStateWithLifecycle()
    val forkFullName by vm.forkFullName.collectAsStateWithLifecycle()
    val watchBusy by vm.watchBusy.collectAsStateWithLifecycle()
    val editBusy by vm.editBusy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val download = rememberDownloader()
    val message by vm.message.collectAsStateWithLifecycle()
    val messageText = message?.render()
    LaunchedEffect(messageText) {
        if (messageText != null) {
            Toast.makeText(context, messageText, Toast.LENGTH_SHORT).show()
            vm.consumeMessage()
        }
    }
    var linkToCopy by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmStar by rememberSaveable { mutableStateOf(false) }
    var showWatch by rememberSaveable { mutableStateOf(false) }
    var showForkDialog by rememberSaveable { mutableStateOf(false) }
    var showEditRepo by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(owner, name) { vm.load(owner, name) }

    AsyncContent(
        state = state,
        onRetry = { vm.load(owner, name, force = true) },
    ) { detail ->
        val repo = detail.repo
        val scrollState = rememberScrollState()
        val outline = remember(owner, name) { OutlineController() }
        // README translation: the state holder outlives re-composition so a running translation is
        // not restarted by the offline banner / refresh swapping the HTML underneath it.
        val readmeHtml = detail.readmeHtml
        val translation = remember(owner, name) {
            ReadmeTranslationState(scope, context, readmeHtml.orEmpty(), repo.isPrivate)
        }
        // A refresh swaps the README HTML in place; the state must follow it instead of
        // translating (and showing) the first HTML forever.
        LaunchedEffect(readmeHtml) { translation.onHtmlChanged(readmeHtml.orEmpty()) }
        val trigger by TranslatePrefs.trigger.collectAsStateWithLifecycle()
        // Auto mode translates as soon as a README exists; manual waits for the button. Private
        // repositories are never translated on their own: the settings text promises translation is
        // limited to repositories you are comfortable sending to a third-party service, and a
        // private README leaves the device when a remote engine is selected.
        LaunchedEffect(readmeHtml, trigger, repo.isPrivate) {
            if (trigger == TranslateTrigger.AUTO && !readmeHtml.isNullOrBlank() && !repo.isPrivate) {
                translation.start()
            }
        }
        var showOutline by remember(owner, name) { mutableStateOf(false) }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val density = LocalDensity.current
        val showBackToTop by remember {
            derivedStateOf { scrollState.value > with(density) { 900.dp.toPx() } }
        }

        if (confirmStar) {
            ConfirmDialog(
                title = stringResource(
                    if (detail.starring == true) R.string.m3_unstar_confirm_title else R.string.m3_star_confirm_title,
                    repo.fullName.ifBlank { "$owner/$name" },
                ),
                message = stringResource(
                    if (detail.starring == true) R.string.m3_unstar_confirm_message else R.string.m3_star_confirm_message
                ),
                confirmLabel = stringResource(if (detail.starring == true) R.string.m3_unstar else R.string.m3_star),
                onConfirm = {
                    confirmStar = false
                    vm.toggleStar()
                },
                onDismiss = { confirmStar = false },
            )
        }
        if (showForkDialog) {
            ForkDialog(
                repoName = repo.name.ifBlank { name },
                busy = forkBusy,
                onConfirm = { forkName, defaultBranchOnly ->
                    showForkDialog = false
                    vm.forkRepo(forkName, defaultBranchOnly)
                },
                onDismiss = { showForkDialog = false },
            )
        }
        if (showEditRepo) {
            RepoEditDialog(
                description = repo.description.orEmpty(),
                homepage = repo.homepage.orEmpty(),
                topics = repo.topics,
                busy = editBusy,
                onSave = { description, homepage, topics ->
                    showEditRepo = false
                    vm.editRepo(description, homepage, topics)
                },
                onDismiss = { showEditRepo = false },
            )
        }
        if (showWatch) {
            WatchLevelDialog(
                repoName = repo.fullName.ifBlank { "$owner/$name" },
                watching = detail.watching,
                ignored = detail.watchIgnored,
                onPick = { level ->
                    showWatch = false
                    vm.setWatch(level)
                },
                onDismiss = { showWatch = false },
            )
        }

        var containerHeight by remember { mutableIntStateOf(0) }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().onSizeChanged { containerHeight = it.height }) {
                // In-page anchors (`#xxx` in a README) must scroll inside this same container: remember its
                // top Y in the window, then convert the README block's window position into a content offset.
                var containerTopInWindow by remember { mutableFloatStateOf(0f) }
                var readmeTop by remember { mutableFloatStateOf(0f) }
                var readmeOffset by remember { mutableFloatStateOf(-1f) }
                val sections = outline.sections
                val currentSection by remember(sections) {
                    derivedStateOf {
                        when {
                            sections.isEmpty() -> 0
                            // The page may end mid-section: at the bottom the last heading is the one
                            // being read, even though its top is still below the viewport head.
                            scrollState.maxValue > 0 && scrollState.value >= scrollState.maxValue - 8 ->
                                sections.lastIndex
                            else -> {
                                // Viewport head in README coordinates, a quarter down so a heading
                                // becomes current once it reaches the reading area. Derived from the
                                // scroll offset, not from the view's window position: that one is not
                                // updated while the container scrolls.
                                val base = if (readmeOffset >= 0f) {
                                    readmeOffset
                                } else {
                                    scrollState.value + (readmeTop - containerTopInWindow)
                                }
                                val line = scrollState.value - base + containerHeight * 0.25f
                                sections.indexOfLast { (outline.yOf(it) ?: Int.MAX_VALUE) <= line }
                                    .coerceAtLeast(0)
                            }
                        }
                    }
                }
                fun jumpTo(index: Int, animate: Boolean) {
                    val section = sections.getOrNull(index) ?: return
                    val y = outline.yOf(section) ?: return
                    val base = if (readmeOffset >= 0f) {
                        readmeOffset
                    } else {
                        scrollState.value + (readmeTop - containerTopInWindow)
                    }
                    val target = base + y - with(density) { 8.dp.toPx() }
                    if (animate) {
                        scope.launch { scrollState.animateScrollTo(target.toInt().coerceAtLeast(0)) }
                    } else {
                        scope.launch { scrollState.scrollTo(target.toInt().coerceAtLeast(0)) }
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .onGloballyPositioned { containerTopInWindow = it.positionInWindow().y }
                        .padding(14.dp),
                ) {
                    // Part of the scrolling page on purpose: a root-level sibling would be covered by
                    // the page (NavHost stacks root children), which is how the old banner disappeared.
                    if (detail.localOnly) {
                        androidx.compose.material3.Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.m3_pack_offline_banner,
                                    relativeTime(java.util.Date(detail.packSyncedAt)),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.clickable {
                            onOpenUser(repo.owner?.login ?: owner)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(repo.owner?.avatarUrl, size = 32.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = repo.owner?.login ?: owner,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = repo.name.ifBlank { name },
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    // A fork should show who the upstream is, and link to it.
                    val parent = repo.parent
                    val parentOwner = parent?.owner?.login
                    val parentName = parent?.name
                    if (!parentOwner.isNullOrBlank() && !parentName.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.ForkRight,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.m3_forked_from),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$parentOwner/$parentName",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable { onOpenRepo(parentOwner, parentName) },
                            )
                        }
                    }
                    if (!repo.description.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = repo.description,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (repo.topics.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            repo.topics.forEach { topic -> Pill(topic) }
                        }
                    }

                    // ----- Stat chips (tappable: stars -> stargazers, forks -> fork list)
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!repo.language.isNullOrBlank()) {
                            StatChip(
                                icon = null,
                                value = repo.language,
                                dot = languageColor(context, repo.language),
                                onClick = null,
                            )
                        }
                        StatChip(
                            icon = Icons.Outlined.StarBorder,
                            value = compactNumber(repo.stargazersCount),
                            label = stringResource(R.string.m3_starred_pill),
                            onClick = { onOpenStargazers(owner, name) },
                        )
                        StatChip(
                            icon = Icons.Outlined.ForkRight,
                            value = compactNumber(repo.forksCount),
                            label = stringResource(R.string.m3_forks),
                            onClick = { onOpenForks(owner, name) },
                        )
                        StatChip(
                            icon = Icons.Outlined.Groups,
                            value = compactNumber(repo.watchersCount),
                            label = stringResource(R.string.m3_watchers),
                            onClick = { onOpenWatchers(owner, name) },
                        )
                    }

                    // ----- Primary actions: star / fork / watch (same look; blue = already done)
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ToggleActionButton(
                            active = detail.starring == true,
                            enabled = !starBusy,
                            icon = if (detail.starring == true) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            label = stringResource(if (detail.starring == true) R.string.m3_starred_pill else R.string.m3_star),
                            onClick = { confirmStar = true },
                        )
                        ToggleActionButton(
                            active = forked,
                            enabled = !forkBusy && !forkOwned,
                            icon = Icons.Outlined.ForkRight,
                            label = stringResource(if (forked) R.string.m3_forked else R.string.m3_fork),
                            onClick = {
                                if (forked) {
                                    val full = forkFullName
                                    if (full != null && "/" in full) {
                                        onOpenRepo(full.substringBefore("/"), full.substringAfter("/"))
                                    }
                                } else {
                                    showForkDialog = true
                                }
                            },
                        )
                        ToggleActionButton(
                            active = detail.watching,
                            enabled = !watchBusy,
                            icon = if (detail.watching) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                            label = stringResource(
                                when {
                                    !detail.watching -> R.string.m3_watch
                                    detail.watchIgnored -> R.string.m3_watching_ignored
                                    else -> R.string.m3_watching
                                }
                            ),
                            onClick = { showWatch = true },
                        )
                    }

                    // ----- Navigation chips (with open counts; unavailable features are greyed out)
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NavChip(
                            icon = Icons.Outlined.Insights,
                            label = stringResource(R.string.m3_activity),
                            onClick = { onOpenActivity(owner, name) },
                        )
                        if (repo.permissions?.canWrite == true) {
                            NavChip(
                                icon = Icons.Outlined.QueryStats,
                                label = stringResource(R.string.m3_insights),
                                onClick = { onOpenInsights(owner, name) },
                            )
                            NavChip(
                                icon = Icons.Outlined.Edit,
                                label = stringResource(R.string.m3_repo_edit),
                                onClick = { showEditRepo = true },
                            )
                        }
                        NavChip(
                            icon = Icons.Outlined.Groups,
                            label = stringResource(R.string.m3_contributors),
                            badge = countBadge(detail.counts.contributors),
                            onClick = { onOpenContributors(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = stringResource(R.string.m3_issues),
                            badge = detail.counts.issues.toString(),
                            enabled = repo.hasIssues,
                            onClick = { onOpenIssues(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = stringResource(R.string.m3_pulls),
                            badge = detail.counts.pulls.toString(),
                            enabled = repo.hasPullRequests,
                            onClick = { onOpenPulls(owner, name) },
                        )
                        NavChip(
                            icon = Icons.Outlined.CallSplit,
                            label = stringResource(R.string.m3_branch),
                            badge = detail.counts.branches.toString(),
                            onClick = { onOpenBranches(owner, name) },
                        )
                        NavChip(
                            icon = Icons.Outlined.Label,
                            label = stringResource(R.string.m3_tag),
                            onClick = { onOpenTags(owner, name) },
                        )
                        NavChip(
                            icon = Icons.Outlined.NewReleases,
                            label = stringResource(R.string.m3_releases),
                            onClick = { onOpenReleases(owner, name) },
                        )
                        NavChip(
                            icon = Icons.Outlined.QuestionAnswer,
                            label = stringResource(R.string.m3_title_discussions),
                            enabled = repo.hasDiscussions,
                            onClick = { onOpenDiscussions(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = stringResource(R.string.m3_title_actions),
                            onClick = { onOpenActions(owner, name) },
                        )
                        NavChip(
                            icon = Icons.Outlined.Label,
                            label = stringResource(R.string.m3_labels),
                            enabled = repo.permissions?.canTriage == true,
                            onClick = { onOpenLabels(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = stringResource(R.string.m3_milestones),
                            enabled = repo.permissions?.canTriage == true,
                            onClick = { onOpenMilestones(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = stringResource(R.string.m3_code),
                            onClick = { onOpenCode(owner, name) },
                        )
                        NavChip(
                            icon = null,
                            label = "Download ZIP",
                            onClick = {
                                val branch = repo.defaultBranch ?: "main"
                                // The archive URL is anonymous; private repositories need the API zipball.
                                val url = if (PrefGetter.token != null) {
                                    Downloader.zipballApiUrl(owner, name, branch)
                                } else {
                                    "https://github.com/$owner/$name/archive/refs/heads/${Uri.encode(branch)}.zip"
                                }
                                download(url, "$name-$branch.zip")
                            },
                        )
                    }

                    // ----- Language composition (a proportional bar plus percentages, like the web)
                    if (detail.languages.isNotEmpty()) {
                        Spacer(Modifier.height(18.dp))
                        Text(stringResource(R.string.m3_languages), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        LanguageBar(detail.languages.map { it.name to it.percent })
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            detail.languages.take(8).forEach { slice ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.size(9.dp).clip(CircleShape)
                                            .background(languageColor(context, slice.name))
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = slice.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.m3_percent, formatPercent(slice.percent)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    // ----- Contributors (avatar + count)
                    if (detail.contributors.isNotEmpty()) {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.m3_contributors), style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.width(8.dp))
                            CountBadge(countBadge(detail.counts.contributors) ?: detail.contributors.size.toString())
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { onOpenContributors(owner, name) }) {
                                Text(stringResource(R.string.m3_expand))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                        ) {
                            detail.contributors.take(16).forEach { user ->
                                Box(
                                    Modifier.clip(CircleShape).clickable(enabled = user.login.isNotBlank()) {
                                        onOpenUser(user.login)
                                    },
                                ) {
                                    Avatar(user.avatarUrl, size = 34.dp)
                                }
                            }
                        }
                    }

                    val lastPush = repo.pushedAt ?: repo.updatedAt
                    if (lastPush != null) {
                        Spacer(Modifier.height(16.dp))
                        MetaText(stringResource(R.string.m3_updated_ago, relativeTime(lastPush)))
                    }

                    detail.digest?.let { digest ->
                        Spacer(Modifier.height(14.dp))
                        RepoDigestCard(
                            digest = digest,
                            onOpenCommits = { onOpenActivity(owner, name) },
                            onOpenIssues = { onOpenIssues(owner, name) },
                            onOpenRelease = { onOpenReleases(owner, name) },
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(14.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("README", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        if (!detail.readmeHtml.isNullOrBlank()) {
                            ReadmeTranslateAction(
                                translation = translation,
                                enabled = trigger != TranslateTrigger.OFF,
                            )
                        }
                        if (sections.size >= 2) {
                            IconButton(onClick = { showOutline = true }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Toc,
                                    contentDescription = stringResource(R.string.m3_outline),
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))

                    // A failed translation used to be silent: the button flipped to "keep the
                    // original" while the README stayed untranslated. Say what went wrong and
                    // where to fix it (usually the model or the engine in settings).
                    val translateError = translation.error
                    // Also shown over a partial translation once the run finished: some
                    // paragraphs still show the source text, and that must not be silent.
                    if (translateError != null && !translation.running) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                            ),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    stringResource(R.string.m3_translate_failed_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    translateError.message
                                        ?: translateError.javaClass.simpleName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    stringResource(R.string.m3_translate_failed_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (detail.readmeHtml.isNullOrBlank()) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    stringResource(R.string.m3_repo_no_readme),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { readmeTop = it.positionInWindow().y },
                        ) {
                            HtmlText(
                                html = translation.translatedHtml ?: detail.readmeHtml,
                                baseUrl = repoRawBaseUrl(owner, name, repo.defaultBranch),
                                linkBaseUrl = repoBlobBaseUrl(owner, name, repo.defaultBranch),
                                outline = outline,
                                // Jump to that section of the same page (`#xxx` in a README).
                                onAnchor = { _, yInView, viewTopInWindow ->
                                    val target =
                                        scrollState.value + (viewTopInWindow + yInView - containerTopInWindow)
                                    scope.launch {
                                        scrollState.animateScrollTo(target.toInt().coerceAtLeast(0))
                                    }
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    TextButton(
                        onClick = {
                            val url = repo.htmlUrl ?: "https://github.com/$owner/$name"
                            if (!BrowserLauncher.open(context, url)) linkToCopy = url
                        }
                    ) {
                        Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.m3_view_full_repo))
                    }
                    Spacer(Modifier.height(24.dp))
                }

                // Only once the README has moved in: while the repo header is on screen the outline is
                // noise, and the rail would sit over content nobody is reading yet.
                // The README starts below a tall header: remember where that is in content coordinates
                // once, then show the outline only after the user has scrolled down to it.
                LaunchedEffect(readmeTop, containerTopInWindow) {
                    if (readmeOffset < 0f && readmeTop > 0f && containerTopInWindow > 0f) {
                        readmeOffset = scrollState.value + (readmeTop - containerTopInWindow)
                    }
                }
                val viewport = if (containerHeight > 0) {
                    containerHeight.toFloat()
                } else {
                    with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
                }
                val showRail = sections.size >= 2 &&
                    (readmeOffset < 0f || scrollState.value + viewport * 0.5f >= readmeOffset)
                if (showRail) {
                    SectionRail(
                        sections = sections,
                        current = currentSection,
                        onSeek = { jumpTo(it, animate = false) },
                        onOpen = { showOutline = true },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .height(320.dp),
                    )
                }

                if (showOutline && sections.size >= 2) {
                    ModalBottomSheet(
                        onDismissRequest = { showOutline = false },
                        sheetState = sheetState,
                    ) {
                        Text(
                            text = stringResource(R.string.m3_outline),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                        )
                        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                            itemsIndexed(sections) { index, section ->
                                val selected = index == currentSection
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showOutline = false
                                            jumpTo(index, animate = true)
                                        }
                                        .padding(
                                            start = 20.dp + 14.dp * (section.level - 1).coerceIn(0, 2),
                                            end = 20.dp,
                                            top = 10.dp,
                                            bottom = 10.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = section.title,
                                        style = if (section.level <= 1) {
                                            MaterialTheme.typography.titleSmall
                                        } else {
                                            MaterialTheme.typography.bodyMedium
                                        },
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        fontWeight = if (selected) FontWeight.Medium else null,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showBackToTop,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut(),
                ) {
                    SmallFloatingActionButton(
                        onClick = { scope.launch { scrollState.animateScrollTo(0) } },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ExpandLess,
                            contentDescription = stringResource(R.string.m3_back_to_top),
                        )
                    }
                }
            }
        }
        linkToCopy?.let { url -> LinkCopyDialog(url = url) { linkToCopy = null } }
    }
}

/** Stat chip: dot/icon + value + label; outlined in the primary colour when tappable. */
@Composable
private fun StatChip(
    icon: ImageVector?,
    value: String,
    label: String? = null,
    dot: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    // Counts are quiet meta, not filled pills: one muted icon, one tabular figure, one muted word.
    Row(
        modifier = Modifier
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (label != null) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Navigation chip: icon + name + count badge; `enabled=false` greys it out (feature not available). */
@Composable
private fun NavChip(
    icon: ImageVector?,
    label: String,
    badge: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val container =
        if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainerLow
    val content =
        if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = content)
            Spacer(Modifier.width(6.dp))
        }
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = content)
        if (badge != null) {
            Spacer(Modifier.width(6.dp))
            CountBadge(badge, dim = !enabled)
        }
    }
}

@Composable
private fun CountBadge(text: String, dim: Boolean = false) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (dim) MaterialTheme.colorScheme.surfaceContainerHighest
                else MaterialTheme.colorScheme.primaryContainer
            )
            .padding(horizontal = 7.dp, vertical = 1.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

/** Language colour bar: fills one row by percentage. */
@Composable
private fun LanguageBar(languages: List<Pair<String, Double>>) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp)),
    ) {
        languages.forEach { (name, percent) ->
            Box(
                Modifier
                    .weight(percent.toFloat().coerceAtLeast(0.5f))
                    .fillMaxHeight()
                    .background(languageColor(context, name)),
            )
        }
    }
}

/** Fork dialog: new name + "default branch only" (a GitHub fork API option). */
@Composable
private fun ForkDialog(
    repoName: String,
    busy: Boolean,
    onConfirm: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var forkName by remember { mutableStateOf(repoName) }
    var defaultBranchOnly by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.m3_fork_confirm_title, repoName)) },
        text = {
            Column {
                Text(stringResource(R.string.m3_fork_confirm_message))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = forkName,
                    onValueChange = { forkName = it },
                    label = { Text(stringResource(R.string.m3_fork_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = defaultBranchOnly, onCheckedChange = { defaultBranchOnly = it })
                    Column {
                        Text(
                            text = stringResource(R.string.m3_fork_default_branch_only),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(R.string.m3_fork_default_branch_only_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = forkName.isNotBlank() && !busy,
                onClick = { onConfirm(forkName, defaultBranchOnly) },
            ) { Text(stringResource(R.string.m3_fork_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.m3_cancel)) } },
    )
}

/** Edit description / homepage / topics of a repository the account can push to. */
@Composable
private fun RepoEditDialog(
    description: String,
    homepage: String,
    topics: List<String>,
    busy: Boolean,
    onSave: (String, String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var desc by remember { mutableStateOf(description) }
    var home by remember { mutableStateOf(homepage) }
    var topicText by remember { mutableStateOf(topics.joinToString(", ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.m3_repo_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text(stringResource(R.string.m3_repo_description)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = home,
                    onValueChange = { home = it },
                    label = { Text(stringResource(R.string.m3_repo_homepage)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = topicText,
                    onValueChange = { topicText = it },
                    label = { Text(stringResource(R.string.m3_repo_topics)) },
                    placeholder = { Text(stringResource(R.string.m3_repo_topics_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        desc,
                        home,
                        topicText.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    )
                },
                enabled = !busy,
            ) { Text(stringResource(R.string.m3_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.m3_cancel)) }
        },
    )
}

/**
 * Notification level for a repository. GitHub has no "participating" level on repositories (that is
 * per issue/PR), so the API's two booleans give exactly these three choices.
 */
@Composable
private fun WatchLevelDialog(
    repoName: String,
    watching: Boolean,
    ignored: Boolean,
    onPick: (WatchLevel?) -> Unit,
    onDismiss: () -> Unit,
) {
    data class Option(val level: WatchLevel?, val label: Int, val description: Int, val selected: Boolean)
    val options = listOf(
        Option(
            level = WatchLevel.ALL,
            label = R.string.m3_watch_all,
            description = R.string.m3_watch_all_desc,
            selected = watching && !ignored,
        ),
        Option(
            level = WatchLevel.IGNORED,
            label = R.string.m3_watch_ignored,
            description = R.string.m3_watch_ignored_desc,
            selected = watching && ignored,
        ),
        Option(
            level = null,
            label = R.string.m3_watch_none,
            description = R.string.m3_watch_none_desc,
            selected = !watching,
        ),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.m3_watch_level_title, repoName)) },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(option.level) }
                            .padding(vertical = 6.dp),
                    ) {
                        RadioButton(selected = option.selected, onClick = { onPick(option.level) })
                        Column {
                            Text(
                                text = stringResource(option.label),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(option.description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.m3_cancel)) }
        },
    )
}

private fun languageColor(context: android.content.Context, language: String): Color =
    Color(ColorsProvider.getColorAsColor(language, context))

private fun formatPercent(value: Double): String =
    if (value >= 10) String.format(java.util.Locale.US, "%.0f", value)
    else String.format(java.util.Locale.US, "%.1f", value)

private fun countBadge(value: Int): String? = when {
    value <= 0 -> null
    value >= 100 -> "99+"
    else -> value.toString()
}

/**
 * Table-of-contents rail on the right edge: always names the section being read, ticks jump straight
 * to a heading while dragging, and a tap opens the full list.
 */
@Composable
private fun SectionRail(
    sections: List<OutlineSection>,
    current: Int,
    onSeek: (Int) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val inset = 16.dp
    var railHeight by remember { mutableFloatStateOf(0f) }
    var dragIndex by remember { mutableIntStateOf(-1) }
    var labelHeight by remember { mutableFloatStateOf(0f) }

    fun indexAt(y: Float): Int {
        val top = with(density) { inset.toPx() }
        val span = railHeight - 2 * top
        if (span <= 0f) return 0
        val fraction = ((y - top) / span).coerceIn(0f, 1f)
        return (fraction * (sections.size - 1)).roundToInt().coerceIn(0, sections.size - 1)
    }

    // Wide enough for the title label, but only the strip on the right takes touches.
    Box(modifier.fillMaxHeight().width(210.dp)) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(28.dp)
                .onSizeChanged { railHeight = it.height.toFloat() }
                .pointerInput(sections.size) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var dragging = false
                        var lastIndex = -1
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!dragging) {
                                if (abs(change.position.y - down.position.y) > viewConfiguration.touchSlop) {
                                    dragging = true
                                    lastIndex = indexAt(change.position.y)
                                    dragIndex = lastIndex
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onSeek(lastIndex)
                                }
                            } else {
                                val index = indexAt(change.position.y)
                                if (index != lastIndex) {
                                    lastIndex = index
                                    dragIndex = index
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onSeek(index)
                                }
                            }
                            if (dragging) change.consume()
                            if (!change.pressed) {
                                if (!dragging) onOpen()
                                break
                            }
                        }
                        dragIndex = -1
                    }
                },
            contentAlignment = Alignment.TopEnd,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val top = inset.toPx()
                val span = size.height - 2 * top
                val step = if (sections.size > 1) span / (sections.size - 1) else 0f
                val activeIndex = if (dragIndex in sections.indices) dragIndex else current
                // Faint guide line so the ticks read as one scale.
                drawRoundRect(
                    color = colors.outlineVariant.copy(alpha = 0.35f),
                    topLeft = Offset(size.width - 1.dp.toPx(), top),
                    size = Size(1.dp.toPx(), span),
                    cornerRadius = CornerRadius(0.5.dp.toPx()),
                )
                for (index in sections.indices) {
                    val active = index == activeIndex
                    val width = if (active) 3.dp.toPx() else 2.dp.toPx()
                    val height = if (active) 9.dp.toPx() else 3.dp.toPx()
                    drawRoundRect(
                        color = if (active) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.38f),
                        topLeft = Offset(size.width - width, top + step * index - height / 2),
                        size = Size(width, height),
                        cornerRadius = CornerRadius(width / 2),
                    )
                }
            }
        }

        val topPx = with(density) { inset.toPx() }
        val step = if (sections.size > 1) {
            (railHeight - 2 * topPx).coerceAtLeast(0f) / (sections.size - 1)
        } else {
            0f
        }
        val labelIndex = if (dragIndex in sections.indices) dragIndex else current
        val targetY = topPx + step * labelIndex
        // Glide between sections while reading; follow the finger exactly while dragging.
        val animatedY by animateFloatAsState(targetY, animationSpec = tween(durationMillis = 180))
        val labelY = if (dragIndex in sections.indices) targetY else animatedY
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, (labelY - labelHeight / 2).roundToInt()) }
                .padding(end = 40.dp)
                .onSizeChanged { labelHeight = it.height.toFloat() }
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpen() },
            shape = RoundedCornerShape(10.dp),
            color = if (dragIndex in sections.indices) {
                colors.surfaceContainerHighest
            } else {
                colors.surfaceContainerHigh.copy(alpha = 0.95f)
            },
            shadowElevation = if (dragIndex in sections.indices) 6.dp else 2.dp,
        ) {
            Text(
                text = sections[labelIndex].title,
                style = MaterialTheme.typography.labelMedium,
                color = if (dragIndex in sections.indices) colors.onSurface else colors.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = 140.dp)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            )
        }
    }
}
