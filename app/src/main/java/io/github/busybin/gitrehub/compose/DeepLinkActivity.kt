package io.github.busybin.gitrehub.compose

import android.app.Activity
import android.content.Intent
import android.app.AlertDialog
import io.github.busybin.gitrehub.R
import android.net.Uri
import android.os.Bundle
import io.github.busybin.gitrehub.compose.common.PendingText
import io.github.busybin.gitrehub.helper.BrowserLauncher
import io.github.busybin.gitrehub.helper.InputHelper.isEmpty
import io.github.busybin.gitrehub.provider.scheme.SchemeParser

/**
 * Entry point for links and shares from outside the app — declared in the manifest for
 * `github.com`, `gist.github.com`, `raw.githubusercontent.com`, and for `ACTION_SEND` of plain
 * text. No UI: it works out which screen the link means and hands the Compose app a route.
 *
 * This replaces the classic `LinksParserActivity`, which did the same thing by building an Intent
 * per legacy activity.
 */
class DeepLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (val action = intent?.action) {
            Intent.ACTION_SEND -> {
                val shared = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                // Shared text is usually "some words https://github.com/owner/repo more words".
                val url = firstUrlIn(shared)
                if (url != null) {
                    open(Uri.parse(url))
                } else if (shared.isNotBlank()) {
                    // No link: offer to turn the text into an issue or a gist instead of dropping it.
                    PendingText.shared = shared
                    startActivity(
                        Intent(this, MainComposeActivity::class.java)
                            .putExtra(SchemeParser.EXTRA_NAVIGATE, Routes.SHARE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    )
                    finish()
                } else {
                    finishQuietly()
                }
            }
            Intent.ACTION_VIEW -> {
                val data = intent?.data
                if (data != null) open(data) else finishQuietly()
            }
            else -> {
                finishQuietly()
            }
        }
    }

    private fun open(uri: Uri) {
        val route = SchemeParser.routeFor(uri)
        if (route == null) {
            // Nothing native to show it in — the browser, not a dead end. BrowserLauncher pins the
            // intent to the default browser, which also keeps this from resolving back to ourselves
            // (we declare github.com filters too) and looping.
            if (!BrowserLauncher.open(this, uri)) {
                // Nothing can open it: say so and offer the URL for copying instead of
                // finishing into silence. The dialog owns the exit, so return (no finish()).
                AlertDialog.Builder(this)
                    .setTitle(R.string.m3_browser_open_failed_title)
                    .setMessage(getString(R.string.m3_browser_open_failed_message, uri.toString()))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return
            }
        } else {
            startActivity(
                Intent(this, MainComposeActivity::class.java)
                    .putExtra(SchemeParser.EXTRA_NAVIGATE, route)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
    }

    private fun finishQuietly() = finish()

    private fun firstUrlIn(text: String): String? {
        // Share text often wraps the URL ("(see https://…)", "check: https://…"): locate the
        // scheme anywhere instead of requiring a whitespace token to start with it.
        val http = text.indexOf("http://")
        val https = text.indexOf("https://")
        val start = when {
            http < 0 -> https
            https < 0 -> http
            else -> minOf(http, https)
        }
        if (start < 0) return null
        var end = text.length
        for (i in start until text.length) {
            if (text[i].isWhitespace()) {
                end = i
                break
            }
        }
        return text.substring(start, end)
            .trimEnd('.', ',', ')', ']', '"', '\'')
            .takeIf { !isEmpty(it) }
    }
}
