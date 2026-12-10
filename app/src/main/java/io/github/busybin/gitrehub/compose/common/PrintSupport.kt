package io.github.busybin.gitrehub.compose.common

import android.content.Context
import android.print.PrintManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.busybin.gitrehub.provider.markdown.MarkDownProvider
import java.io.ByteArrayInputStream

/**
 * "Print" / "Save as PDF" for a markdown body: commonmark turns it into HTML, a headless WebView
 * renders it, and the system print service handles preview, paper size and PDF export.
 *
 * The WebView is never attached to a window (the print adapter renders its own copy); it is kept
 * alive until the job is handed over, because printing runs after this function returns.
 */
object PrintSupport {

    private var keepAlive: WebView? = null

    /** How long a WebView is kept after its print job is handed to the system service. */
    private const val RELEASE_DELAY_MS = 60_000L

    fun printMarkdown(context: Context, title: String, markdown: String) {
        val body = runCatching { MarkDownProvider.markdownToHtml(markdown) }
            .getOrElse { "<pre>" + markdown.replace("<", "&lt;") + "</pre>" }
        val html = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
              body { font-family: -apple-system, Roboto, sans-serif; font-size: 12pt; line-height: 1.5; color: #111; }
              pre, code { font-family: monospace; font-size: 9pt; background: #f5f5f5; }
              pre { padding: 8px; white-space: pre-wrap; word-break: break-word; }
              img { max-width: 100%; height: auto; }
              table { border-collapse: collapse; } td, th { border: 1px solid #ccc; padding: 4px; }
              h1, h2, h3 { page-break-after: avoid; }
            </style></head><body>$body</body></html>
        """.trimIndent()

        // Application context: a WebView built on the caller's Activity pins that Activity for
        // as long as it lives (and rotations leaked one per print).
        val appCtx = context.applicationContext
        val web = WebView(appCtx).apply {
            webViewClient = object : WebViewClient() {
                /**
                 * Printing untrusted markdown must not fetch attacker subresources: tapping
                 * Print would fire tracking requests (IP/UA/time leak) and the print/PDF
                 * output could differ from the on-screen render (a second, later fetch).
                 * Every subresource is answered empty; the document itself comes from
                 * loadDataWithBaseURL and is never intercepted.
                 */
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    if (request.isForMainFrame) return null
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    val manager = appCtx.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                    if (manager != null) {
                        val adapter = view.createPrintDocumentAdapter(title.ifBlank { "GitRehub" })
                        val submitted = runCatching {
                            manager.print(title.ifBlank { "GitRehub" }, adapter, null)
                        }.isSuccess
                        if (submitted) {
                            // The adapter renders from this WebView while the system spools the
                            // job; releasing it a minute later is far past spool time and frees
                            // the renderer without racing the print service.
                            view.postDelayed({
                                if (keepAlive === view) keepAlive = null
                                runCatching { view.destroy() }
                            }, RELEASE_DELAY_MS)
                        }
                    }
                }
            }
            loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
        // Not destroyed now: the previous job may still be spooling from that WebView, and the
        // immediate destroy used to blank it. It schedules its own release on the same timer.
        keepAlive?.let { old -> old.postDelayed({ runCatching { old.destroy() } }, RELEASE_DELAY_MS) }
        keepAlive = web
    }
}
