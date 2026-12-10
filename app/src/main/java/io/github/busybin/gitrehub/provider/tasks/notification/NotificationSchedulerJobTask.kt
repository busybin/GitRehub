package io.github.busybin.gitrehub.provider.tasks.notification

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.NotificationManager
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.notifications.NotificationPrefs
import io.github.busybin.gitrehub.core.auth.Session
import io.github.busybin.gitrehub.core.auth.TokenStore
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.notify.NotifiedThreads
import io.github.busybin.gitrehub.core.notify.NotifyChannel
import io.github.busybin.gitrehub.core.notify.NotificationPoller
import io.github.busybin.gitrehub.core.notify.NotificationPoster
import io.github.busybin.gitrehub.helper.InputHelper
import io.github.busybin.gitrehub.helper.ParseDateFormat
import io.github.busybin.gitrehub.helper.PrefGetter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Power-saving notification poller (see [NotificationForegroundService] for the real-time one).
 *
 * Each run schedules the next one (a one-shot `setMinimumLatency` task, see [scheduleNext]).
 * `setPeriodic` cannot work here: the system floors periodic jobs at 15 minutes, so the
 * 1/5/10-minute settings would never take effect. Deep Doze still defers the job — that is the
 * platform's power policy.
 *
 * A run covers **every stored account** ([NotificationPoller]), not just the one in use, so
 * switching accounts no longer stops the other account's notifications.
 */
class NotificationSchedulerJobTask : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards [jobFinished]: some OEMs throw when it runs twice for the same job. */
    private val finished = AtomicBoolean(false)

    /** The in-flight poll, so [onStopJob] can cancel it instead of letting it finish late. */
    private var activeJob: kotlinx.coroutines.Job? = null

    override fun onStartJob(job: JobParameters): Boolean {
        finished.set(false)
        if (SINGLE_JOB_ID != job.jobId && PrefGetter.notificationIntervalMinutes == -1) {
            cancelAll(this)
            finishJob(job)
            return true
        }
        if (!Session.isLoggedIn) {
            // Not logged in (or account removed): nothing to pull, so don't let the job fail here.
            finishJob(job)
            return true
        }
        activeJob = scope.launch {
            try {
                // null = nothing to poll or every account failed; in both cases keep the job chain
                // and let the system back off when it was a failure.
                val round = NotificationPoller.fetch(since = ParseDateFormat.lastWeekDate)
                if (round == null) {
                    retryLater(job)
                    return@launch
                }
                onSave(round, job)
            } catch (_: Throwable) {
                // A failed post must still release the job, or the platform eventually kills it.
                retryLater(job)
            }
        }
        return true
    }

    /** Job killed by the system (constraints etc.): return true so it is retried later. */
    override fun onStopJob(jobParameters: JobParameters): Boolean {
        // Seal and stop the work: without this, a coroutine finishing in the gap before
        // onDestroy called jobFinished on the dead parameters and scheduled the next run,
        // which some OEMs throw on (and the runaway poll duplicated the rescheduled run).
        finished.set(true)
        activeJob?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun onSave(round: NotificationPoller.Round, job: JobParameters) {
        val inboxes = round.inboxes
        val unread = inboxes.flatMap { it.threads }.filter { it.unread }
        // Read on the web or through a notification action: the shade row is gone before this run.
        pruneStale(inboxes = inboxes, failedLogins = round.failed)
        if (unread.isEmpty()) {
            finishJob(job)
            return
        }
        onNotifyUser(inboxes, job)
    }

    /**
     * Removes only the rows the poller itself posted and that are no longer unread.
     *
     * The old code called `NotificationManager.cancelAll()` on every run, which also wiped download
     * notifications, and then skipped every thread it had ever seen — so the shade emptied out every
     * few minutes and only new threads came back.
     */
    private fun pruneStale(
        inboxes: List<NotificationPoller.Inbox>,
        failedLogins: Set<String>,
    ) {
        val posted = NotifiedThreads.ids()
        if (posted.isEmpty()) return
        // Prune per account: a failed request leaves that account's inbox unknown (cancelling
        // its rows would turn a network error into "notifications disappeared"), but it must
        // not block pruning the accounts that did answer this round.
        val answered = inboxes.filter { it.login !in failedLogins }
        val unreadIds = answered
            .flatMap { it.threads }.filter { it.unread }
            .mapTo(HashSet()) { it.numericId }
        // Threads the poller saw at all (read or unread) in this window. A thread missing from
        // the response was not necessarily read — it may simply be older than `since` (7 days),
        // and cancelling it made unresolved review requests silently leave the shade. Only a
        // thread that is *in the window and read* may be taken down.
        val seenIds = answered.flatMapTo(HashSet()) { inbox -> inbox.threads.map { it.numericId } }
        val stale = NotificationPoller.stale(posted, unreadIds).filter { it in seenIds }.toSet()
        val manager = getSystemService(NotificationManager::class.java) ?: return
        stale.forEach { manager.cancel(NotificationActions.managerId(it)) }
        if (stale.isNotEmpty()) NotifiedThreads.forget(stale)
        // Summaries only exist while their group has rows; an empty inbox clears all of them.
        // A failed account's unread count is unknown, so its summaries stay until it answers.
        if (unreadIds.isEmpty() && failedLogins.isEmpty()) {
            NotifyChannel.entries.forEach { manager.cancel(NotifyChannel.summaryId(it)) }
        }
    }

    private suspend fun onNotifyUser(inboxes: List<NotificationPoller.Inbox>, job: JobParameters) {
        val unreadTotal = NotificationPoller.unreadCount(inboxes)
        if (unreadTotal == 0) {
            finishJob(job)
            return
        }
        // Quiet hours: leave the backlog untouched so it pops after the window instead of vanishing.
        if (NotificationPrefs.isQuietNow()) {
            finishJob(job)
            return
        }
        val accentColor = ContextCompat.getColor(this, R.color.material_blue_700)
        // Skip anything already shown in an earlier run (the two pollers hand over to each other).
        val targets = NotificationPoller.unread(
            inboxes,
            limit = 10,
            skip = NotifiedThreads.ids(),
        )
        if (targets.isEmpty()) {
            finishJob(job)
            return
        }
        val pending = targets.map { (login, thread) ->
            val comment = thread.subject?.latestCommentUrl?.let { url ->
                runCatching {
                    GitHubApi.commentAt(url, token = TokenStore.tokenFor(login))
                }.getOrNull()
            }
            NotificationPoster.Pending(thread, comment, login)
        }
        NotificationPoster.post(
            context = applicationContext,
            items = pending,
            unreadTotal = unreadTotal,
            contentIntent = { entry ->
                getPendingIntent(
                    entry.thread.numericId,
                    entry.thread.subject?.url ?: entry.thread.url.orEmpty(),
                    entry.login,
                )
            },
            accentColor = accentColor,
            largeIcon = true,
            showAccount = inboxes.size > 1,
        )
        runCatching {
            // Remember only the threads this run actually notified. Recording every thread in the
            // inbox put the ones past `limit` into the skip set, so the backlog beyond the first ten
            // was never notified and never forgotten either — it sat there permanently.
            NotifiedThreads.remember(targets.map { it.second.numericId })
        }
        finishJob(job)
    }

    /** Finished a run: done, and immediately schedule the next one. */
    private fun finishJob(job: JobParameters) {
        if (!finished.compareAndSet(false, true)) return
        jobFinished(job, false)
        scheduleNext(this)
    }

    /** Fetch failed: hand back to the system with needsReschedule=true so it backs off. */
    private fun retryLater(job: JobParameters) {
        if (!finished.compareAndSet(false, true)) return
        // No scheduleNext here: that replaced the system's pending retry (same JOB_ID),
        // voiding the backoff policy and pinning failures to the plain interval.
        jobFinished(job, true)
    }

    private fun getPendingIntent(id: Long, url: String, login: String?): PendingIntent {
        val intent = ReadNotificationService.start(applicationContext, id, url, login = login)
        return PendingIntent.getService(
            applicationContext, InputHelper.getSafeIntId(id), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val JOB_ID = 1
        private const val SINGLE_JOB_ID = 2

        /** Called after the settings toggle/interval changes: cancel all, or (re)schedule once. */
        @JvmStatic
        fun scheduleJob(context: Context) {
            val minutes = PrefGetter.notificationIntervalMinutes
            // Never run alongside the 15-second foreground service: two pollers would notify twice and
            // the job's cancelAll() would also clear the service's ongoing notification.
            if (minutes == -1 || PrefGetter.isNotificationForegroundEnabled) {
                cancelAll(context)
            } else {
                scheduleNext(context, minutes)
            }
        }

        /** Schedule the next run; [minutes] defaults to the current preference. */
        @JvmStatic
        fun scheduleNext(context: Context, minutes: Int = PrefGetter.notificationIntervalMinutes) {
            if (minutes == -1) return
            // Foreground-service mode polls on its own; a job finishing after the toggle would
            // otherwise re-schedule this chain and run two pollers side by side indefinitely.
            if (io.github.busybin.gitrehub.compose.notifications.NotificationPrefs.foreground.value) return
            val interval = TimeUnit.MINUTES.toMillis(minutes.coerceAtLeast(1).toLong())
            val jobScheduler = context.getSystemService(JOB_SCHEDULER_SERVICE) as JobScheduler
            val builder = JobInfo.Builder(
                JOB_ID,
                ComponentName(
                    context.packageName,
                    NotificationSchedulerJobTask::class.java.name,
                ),
            )
                .setBackoffCriteria(
                    JobInfo.DEFAULT_INITIAL_BACKOFF_MILLIS,
                    JobInfo.BACKOFF_POLICY_LINEAR,
                )
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                // One-shot: eligible at the deadline (the exact time is up to the system's power policy).
                .setMinimumLatency(interval)
            jobScheduler.schedule(builder.build())
        }

        @JvmStatic
        fun cancelAll(context: Context) {
            val jobScheduler = context.getSystemService(JOB_SCHEDULER_SERVICE) as JobScheduler
            jobScheduler.cancel(JOB_ID)
            jobScheduler.cancel(SINGLE_JOB_ID)
        }
    }
}
