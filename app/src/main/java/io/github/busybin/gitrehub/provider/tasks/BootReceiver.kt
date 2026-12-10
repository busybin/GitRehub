package io.github.busybin.gitrehub.provider.tasks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.busybin.gitrehub.compose.notifications.NotificationPrefs
import io.github.busybin.gitrehub.provider.tasks.notification.NotificationSchedulerJobTask

/**
 * Restarts notification polling after a reboot: the interval job alone cannot bring back
 * the foreground service (START_STICKY is not honoured across reboots), so without this the
 * foreground mode stayed dead until the user reopened the app. Both calls are idempotent
 * and cheap; the receiver is exported for the system broadcast only.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        runCatching { NotificationPrefs.ensureService(context) }
        runCatching { NotificationSchedulerJobTask.scheduleJob(context) }
    }
}
