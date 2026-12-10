package io.github.busybin.gitrehub.provider.tasks

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Environment
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.core.notify.DownloadIds
import io.github.busybin.gitrehub.core.notify.DownloadNotifications
import java.net.URLConnection

/**
 * Completion notification for files handed to [DownloadManager]: its own progress entry is
 * `VISIBILITY_VISIBLE`, so it disappears the moment the download finishes. This adds the missing
 * "saved to Downloads/<name>" entry and gives it a tap target that opens the file itself.
 *
 * The manifest receiver must be exported, because the broadcast is sent by DownloadProvider
 * (`android.media` uid), not by the system.
 */
class DownloadCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0L) return
        // The receiver must be exported (the broadcast comes from DownloadProvider, not the system),
        // so any app can forge it. Only ids this app enqueued are handled: otherwise a third party
        // could post a "download complete" notification under our name with an arbitrary title.
        if (!DownloadIds.isOurs(id)) return
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return
        var terminal = false
        runCatching {
            val cursor = manager.query(DownloadManager.Query().setFilterById(id))
            if (cursor == null) {
                terminal = true
            } else {
                cursor.use {
                    if (!it.moveToFirst()) {
                        // No such download row any more: the id is stale, drop it.
                        terminal = true
                        return@use
                    }
                    val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val title = it.getString(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE))
                        ?.takeIf { title -> title.isNotBlank() } ?: "download"
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            val mime = it.getString(it.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE))
                            notifyDone(context, manager, id, title, mime)
                            terminal = true
                        }
                        // A failed transfer otherwise vanishes without a trace: no file, no progress entry,
                        // nothing in the notification shade. Say what happened and where nothing was saved.
                        DownloadManager.STATUS_FAILED -> {
                            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            notifyFailed(context, id, title, reason)
                            terminal = true
                        }
                    }
                }
            }
        }
        // Forget only on a terminal outcome: a forged broadcast naming a still-running download
        // must not unregister the real completion that follows it.
        if (terminal) DownloadIds.forget(id)
    }

    private fun notifyDone(context: Context, manager: DownloadManager, id: Long, title: String, mime: String?) {
        // COLUMN_TITLE is the requested name; on a "keep both" clash DownloadManager actually
        // stored "<name>-1.ext", so point the text (and type guess) at the stored display name.
        val displayName = runCatching {
            manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameCol = cursor.getColumnIndex("_display_name")
                    if (nameCol >= 0) {
                        cursor.getString(nameCol)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        }.getOrNull()
        val stored = displayName ?: title
        // Show the public Downloads path, not DownloadManager's file:// URI.
        val location = "${Environment.DIRECTORY_DOWNLOADS}/$stored"
        DownloadNotifications.post(
            context = context,
            id = DownloadNotifications.id(id),
            title = context.getString(R.string.m3_download_done_title),
            text = context.getString(R.string.m3_download_done_message, location),
            tap = tapIntent(context, manager, id, stored, mime),
        )
    }

    private fun notifyFailed(context: Context, id: Long, title: String, reason: Int) {
        val message = when (reason) {
            DownloadManager.ERROR_INSUFFICIENT_SPACE -> R.string.m3_download_failed_space
            DownloadManager.ERROR_UNHANDLED_HTTP_CODE,
            DownloadManager.ERROR_HTTP_DATA_ERROR -> R.string.m3_download_failed_http
            else -> R.string.m3_download_failed_missing
        }
        DownloadNotifications.post(
            context = context,
            id = DownloadNotifications.id(id),
            title = context.getString(R.string.m3_download_failed_title),
            text = context.getString(message, title),
            tap = downloadsIntent(context),
        )
    }

    /**
     * Open the finished file when something can handle it, fall back to the Downloads screen, and as a
     * last resort to the app itself, so the tap never silently does nothing.
     */
    private fun tapIntent(context: Context, manager: DownloadManager, id: Long, title: String, mime: String?): Intent {
        val uri = runCatching { manager.getUriForDownloadedFile(id) }.getOrNull()
        if (uri != null) {
            val type = mime?.takeIf { it.isNotBlank() }
                ?: URLConnection.guessContentTypeFromName(title)
                ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (view.resolveActivity(context.packageManager) != null) return view
        }
        return downloadsIntent(context)
    }

    /** The Downloads screen, or this app when the ROM has no activity for it. */
    private fun downloadsIntent(context: Context): Intent {
        val downloads = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (downloads.resolveActivity(context.packageManager) != null) return downloads
        return context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: downloads
    }
}
