package io.github.busybin.gitrehub.core.notify

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.core.model.Comment
import io.github.busybin.gitrehub.core.model.Notification
import io.github.busybin.gitrehub.compose.MainComposeActivity
import io.github.busybin.gitrehub.compose.Routes
import io.github.busybin.gitrehub.provider.markdown.MarkDownProvider
import io.github.busybin.gitrehub.provider.scheme.SchemeParser
import io.github.busybin.gitrehub.provider.tasks.notification.NotificationActions

/**
 * The single place that builds notification-shade entries.
 *
 * Both pollers ([io.github.busybin.gitrehub.provider.tasks.notification.NotificationForegroundService]
 * and `NotificationSchedulerJobTask`) used to carry their own copy of the builder; they drifted
 * (different channels, different grouping, different text) and fixing a bug in one left the other
 * broken. Everything now goes through [post].
 */
object NotificationPoster {

    /**
     * A thread plus, when the poller could fetch it, its latest comment, and the account it belongs
     * to: every action on the shade entry has to run as that account, not as the one in use.
     */
    data class Pending(
        val thread: Notification,
        val comment: Comment? = null,
        val login: String? = null,
    )

    /**
     * Post one notification per thread, grouped per [NotifyChannel], with a per-channel summary
     * when that channel has more than one entry. [unreadTotal] drives the launcher badge.
     */
    fun post(
        context: Context,
        items: List<Pending>,
        unreadTotal: Int,
        contentIntent: (Pending) -> PendingIntent,
        accentColor: Int? = null,
        largeIcon: Boolean = false,
        showAccount: Boolean = false,
    ) {
        if (items.isEmpty()) return
        NotifyChannel.ensure(context)
        val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        items.groupBy { NotifyChannel.of(it.thread.reason) }.forEach { (channel, group) ->
            group.forEach { pending ->
                manager.notify(
                    NotificationActions.managerId(pending.thread.numericId),
                    item(
                        context = context,
                        channel = channel,
                        pending = pending,
                        contentIntent = contentIntent,
                        accentColor = accentColor,
                        largeIcon = largeIcon,
                        badge = if (group.size == 1) unreadTotal else null,
                        showAccount = showAccount,
                    ),
                )
            }
            if (group.size > 1) {
                manager.notify(
                    NotifyChannel.summaryId(channel),
                    summary(context, channel, group.size, unreadTotal),
                )
            }
        }
    }

    /**
     * Removes every row this poster created, summaries included. Other notifications of the app
     * (downloads, the foreground service) are untouched — `cancelAll()` used to wipe those too.
     */
    fun clearThreadRows(context: Context) {
        val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        NotifiedThreads.ids().forEach { manager.cancel(NotificationActions.managerId(it)) }
        NotifyChannel.entries.forEach { manager.cancel(NotifyChannel.summaryId(it)) }
    }

    private fun item(
        context: Context,
        channel: NotifyChannel,
        pending: Pending,
        contentIntent: (Pending) -> PendingIntent,
        accentColor: Int?,
        largeIcon: Boolean,
        badge: Int?,
        showAccount: Boolean,
    ): android.app.Notification {
        val thread = pending.thread
        val comment = pending.comment
        val title = comment?.user?.login?.takeIf { it.isNotBlank() }
            ?: thread.subject?.title
            ?: context.getString(R.string.m3_notification)
        val body = comment?.let { MarkDownProvider.stripMdText(it.body) }
            ?: thread.repoFullName.orEmpty()
        val builder = NotificationCompat.Builder(context, channel.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(contentIntent(pending))
            .setWhen((comment?.createdAt ?: thread.updatedAt)?.toEpochMilli() ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setGroup(channel.channelId)
        // Several accounts share one shade: without the login a row is ambiguous.
        if (showAccount) builder.setSubText(pending.login)
        badge?.let {
            builder.setNumber(it).setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
        }
        if (comment != null) {
            builder.setStyle(
                NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(body),
            )
        }
        accentColor?.let(builder::setColor)
        if (largeIcon) {
            builder.setLargeIcon(
                android.graphics.BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher),
            )
        }
        NotificationActions.attach(
            context, builder, thread, pending.login,
            NotificationActions.readIntent(context, thread.numericId, pending.login),
        )
        return builder.build()
    }

    private fun summary(
        context: Context,
        channel: NotifyChannel,
        count: Int,
        unreadTotal: Int,
    ): android.app.Notification = NotificationCompat.Builder(context, channel.channelId)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.m3_section_notifications))
        .setContentText(context.getString(R.string.m3_notif_new_count, count))
        .setGroup(channel.channelId)
        .setGroupSummary(true)
        .setAutoCancel(true)
        // The summary row opens the notifications center, not the group's first thread
        // (which also marked that thread read and stranded the rest behind the summary).
        .setContentIntent(centerIntent(context))
        // Launcher badge: Android shows at most a dot on most launchers, the number is launcher
        // dependent. Still the only standard way to hint at the count.
        .setNumber(unreadTotal)
        .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
        .build()

    /** PendingIntent opening the notifications tab (the summary row's target). */
    private fun centerIntent(context: Context): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setClass(context, MainComposeActivity::class.java)
            putExtra(SchemeParser.EXTRA_NAVIGATE, Routes.NOTIFICATIONS)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            CENTER_REQUEST,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private const val CENTER_REQUEST = 7091
}
