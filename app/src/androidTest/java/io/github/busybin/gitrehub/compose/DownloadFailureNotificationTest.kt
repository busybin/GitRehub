package io.github.busybin.gitrehub.compose

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.busybin.gitrehub.compose.common.Downloader
import io.github.busybin.gitrehub.core.notify.DownloadNotifications
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A failed download must leave a notification too. Before this, the receiver only looked at
 * `STATUS_SUCCESSFUL`, so a 404 (private repository without a token, deleted asset) produced no file,
 * no progress entry and no message at all.
 *
 * Needs a real device: the failure notification comes from DownloadProvider's broadcast.
 */
@RunWith(AndroidJUnit4::class)
class DownloadFailureNotificationTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val fileName = "gitrehub-notify-fail-probe.txt"

    /** A real 404: the asset id does not exist. */
    private val url = "https://raw.githubusercontent.com/busybin/does-not-exist-repo/HEAD/README.md"

    @Before
    fun setUp() {
        Downloader.deleteExisting(context, fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun tearDown() {
        Downloader.deleteExisting(context, fileName)
    }

    @Test
    fun failedDownloadPostsNotification() {
        val id = Downloader.enqueue(context, url, fileName)
        assertNotNull(id)
        val downloadId = id!!
        assertTrue(
            "download did not fail",
            waitFor(60_000) { statusOf(downloadId) == DownloadManager.STATUS_FAILED },
        )
        val notifications = context.getSystemService(NotificationManager::class.java)
        val posted = waitFor(10_000) {
            notifications.activeNotifications.any { it.id == DownloadNotifications.id(downloadId) }
        }
        assertTrue("failure notification missing", posted)
    }

    private fun statusOf(id: Long): Int? =
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(300)
        }
        return condition()
    }
}
