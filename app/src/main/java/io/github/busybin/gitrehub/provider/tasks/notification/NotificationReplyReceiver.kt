package io.github.busybin.gitrehub.provider.tasks.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import io.github.busybin.gitrehub.core.auth.TokenStore
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.helper.BundleConstant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Inline reply from the notification shade, sent as the account the thread belongs to. */
class NotificationReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(NotificationActions.KEY_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (text.isEmpty()) return
        val owner = intent.getStringExtra("owner").orEmpty()
        val repo = intent.getStringExtra("repo").orEmpty()
        val number = intent.getIntExtra("number", 0)
        val threadId = intent.getLongExtra("thread", 0L)
        val login = intent.getStringExtra(BundleConstant.ACCOUNT)
        if (owner.isBlank() || repo.isBlank() || number <= 0) return
        // The PendingIntent is mutable (RemoteInput requires it), so a notification listener can
        // rewrite these extras. Without the MAC it could post a comment on any thread as this user.
        if (!NotificationActions.ReplyAuth.verify(intent, owner, repo, number, login)) return
        // Post as the account the thread belongs to (its row was built with that login):
        // requiring the signed-in account silently dropped replies to every other account's
        // threads under multi-account polling. A removed account has no token and still drops,
        // so a stale row can never post under whoever is signed in now.
        if (login.isNullOrBlank()) return
        val token = TokenStore.tokenFor(login)?.takeIf { it.isNotBlank() } ?: return

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                GitHubApi.createComment(owner, repo, number, text, token = token)
                if (threadId > 0) {
                    runCatching { GitHubApi.markThreadRead(threadId.toString(), token) }
                }
                NotificationManagerCompat.from(context)
                    .cancel(NotificationActions.managerId(threadId))
            } catch (_: Throwable) {
                // Keep the notification: the user can still open the thread and try again there.
            } finally {
                pending.finish()
            }
        }
    }
}
