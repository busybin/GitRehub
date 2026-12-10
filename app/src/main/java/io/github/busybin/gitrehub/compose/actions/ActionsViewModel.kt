package io.github.busybin.gitrehub.compose.actions

import androidx.lifecycle.viewModelScope
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.LoadState
import io.github.busybin.gitrehub.compose.common.UiText
import io.github.busybin.gitrehub.compose.common.WriteMessage
import io.github.busybin.gitrehub.compose.common.writeError
import io.github.busybin.gitrehub.compose.common.PageResult
import io.github.busybin.gitrehub.compose.common.PagedViewModel
import io.github.busybin.gitrehub.compose.common.launchLoad
import io.github.busybin.gitrehub.compose.data.Actions
import io.github.busybin.gitrehub.core.model.Workflow
import io.github.busybin.gitrehub.core.model.WorkflowJob
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.model.WorkflowRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Actions runs of one repository, one workflow at a time (or all of them).
 *
 * The workflows list feeds the filter chips; a run's jobs are fetched only when its card is opened,
 * so a repository with hundreds of runs still opens instantly.
 */
class ActionsViewModel : PagedViewModel<WorkflowRun>() {
    override fun itemKey(item: WorkflowRun): Any? = item.id.takeIf { it != 0L }

    private var owner: String = ""
    private var repo: String = ""

    private var workflowId: Long? = null

    private val _workflows = MutableStateFlow<LoadState<List<Workflow>>>(LoadState.Loading)
    val workflows: StateFlow<LoadState<List<Workflow>>> = _workflows.asStateFlow()

    /** Write access + default branch, needed by the "Run workflow" dialog. */
    private val _canWrite = MutableStateFlow(false)
    val canWrite: StateFlow<Boolean> = _canWrite.asStateFlow()

    private val _defaultBranch = MutableStateFlow("main")
    val defaultBranch: StateFlow<String> = _defaultBranch.asStateFlow()

    private val _jobs = MutableStateFlow<Map<Long, LoadState<List<WorkflowJob>>>>(emptyMap())
    val jobs: StateFlow<Map<Long, LoadState<List<WorkflowJob>>>> = _jobs.asStateFlow()

    private val requestedJobs = mutableSetOf<Long>()

    /** Bumped by [setup]: jobs/workflows of the previous repository must not land on the new one. */
    private var generation = 0

    fun setup(owner: String, repo: String) {
        if (this.owner == owner && this.repo == repo) return
        this.owner = owner
        this.repo = repo
        val gen = ++generation
        _jobs.value = emptyMap()
        requestedJobs.clear()
        _canWrite.value = false
        _defaultBranch.value = "main"
        loadWorkflows()
        refresh()
        viewModelScope.launch {
            val info = runCatching {
                withContext(Dispatchers.IO) { GitHubApi.repo(owner, repo) }
            }.getOrNull() ?: return@launch
            if (gen == generation) {
                _canWrite.value = info.permissions?.canWrite == true
                _defaultBranch.value = info.defaultBranch ?: "main"
            }
        }
    }

    /** null = every workflow of the repository. */
    fun currentWorkflowId(): Long? = workflowId

    fun selectWorkflow(id: Long?) {
        if (workflowId == id) return
        workflowId = id
        refresh()
    }

    override suspend fun fetch(page: Int): PageResult<WorkflowRun> {
        if (owner.isBlank() || repo.isBlank()) return PageResult(emptyList(), false)
        return Actions.runs(owner, repo, page, workflowId)
    }

    override suspend fun fetchCached(page: Int): PageResult<WorkflowRun>? =
        runCatching { Actions.cachedRuns(owner, repo, page, workflowId) }.getOrNull()

    private val _acting = MutableStateFlow<Long?>(null)
    val acting: StateFlow<Long?> = _acting.asStateFlow()

    /** One-shot result of rerun / cancel / dispatch, shown in the shared write banner. */
    private val _message = MutableStateFlow<WriteMessage?>(null)
    val message: StateFlow<WriteMessage?> = _message.asStateFlow()

    fun consumeMessage() { _message.value = null }

    fun rerun(runId: Long) = act(runId) { Actions.rerun(owner, repo, runId) }

    fun rerunFailed(runId: Long) = act(runId) { Actions.rerunFailed(owner, repo, runId) }

    fun cancel(runId: Long) = act(runId) { Actions.cancel(owner, repo, runId) }

    /** Manual `workflow_dispatch`; the dialog collects the ref and free-form inputs. */
    fun dispatch(workflowId: Long, ref: String, inputs: Map<String, String>) {
        if (_acting.value != null) return
        _acting.value = workflowId
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    Actions.dispatch(owner, repo, workflowId, ref.ifBlank { "main" }, inputs)
                }
            }
            _acting.value = null
            if (result.isSuccess) {
                _message.value = WriteMessage(
                    UiText.res(R.string.m3_actions_dispatched), error = false,
                )
                refresh()
            } else {
                _message.value = result.exceptionOrNull()
                    ?.let { WriteMessage(it.writeError(), error = true) }
            }
        }
    }

    private fun act(runId: Long, block: suspend () -> Unit) {
        if (_acting.value != null) return
        _acting.value = runId
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { block() } }
            _acting.value = null
            if (result.isSuccess) {
                _message.value = WriteMessage(
                    UiText.res(R.string.m3_actions_action_done), error = false,
                )
                refresh()
            } else {
                _message.value = result.exceptionOrNull()
                    ?.let { WriteMessage(it.writeError(), error = true) }
            }
        }
    }

    private fun loadWorkflows() {
        val gen = generation
        val o = owner
        val r = repo
        viewModelScope.launchLoad({ if (gen == generation) _workflows.value = it }) { Actions.workflows(o, r) }
    }

    /** Jobs (and their steps) of one run; N calls at most, kept for the lifetime of the screen. */
    fun loadJobs(runId: Long, force: Boolean = false) {
        if (!force && !requestedJobs.add(runId)) return
        val gen = generation
        val o = owner
        val r = repo
        viewModelScope.launchLoad({ state ->
            if (gen == generation) _jobs.update { it + (runId to state) }
        }) {
            Actions.jobs(o, r, runId)
        }
    }
}
