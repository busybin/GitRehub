package io.github.busybin.gitrehub.compose.common

import android.graphics.Typeface
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.busybin.gitrehub.R
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import io.github.busybin.gitrehub.compose.theme.LocalCodePalette
import io.github.busybin.gitrehub.provider.markdown.MarkDownProvider
import io.github.busybin.gitrehub.provider.markdown.ReferenceLinks
import io.github.busybin.gitrehub.provider.timeline.HtmlHelper
import io.github.busybin.gitrehub.provider.timeline.MarkdownCodeColors
import io.github.busybin.gitrehub.provider.timeline.MarkdownPalette
import io.github.busybin.gitrehub.provider.timeline.OutlineSection

/**
 * Markdown / HTML renderer for Compose.
 *
 * Text is rendered by the existing legacy pipeline ([MarkDownProvider] / [HtmlHelper], commonmark
 * + HtmlSpanner + emoji + mention extensions), so the UI keeps the same rendering, link
 * handling and in-app navigation as the GitHub website.
 *
 * All colours come from [MaterialTheme] (see [markdownPalette]); the pipeline otherwise used the
 * legacy theme settings, which made READMEs look wrong whatever the modern theme was.
 */
@Composable
fun MarkdownText(
    markdown: String?,
    modifier: Modifier = Modifier,
    textSizeSp: Float = 14f,
    baseUrl: String? = null,
    linkBaseUrl: String? = null,
    /** `owner/name`, so `#123` references link to that repository's issues. */
    repo: String? = null,
    /** An in-page anchor (`#xxx` in a README) was tapped: anchor name, its vertical pixel offset in the rendered TextView, and the TextView's Y in the window. */
    onAnchor: ((anchor: String, yInView: Int, viewTopInWindow: Float) -> Unit)? = null,
    /** Receives the document's headings, for a table of contents. */
    outline: OutlineController? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val palette = markdownPalette()
    val truncatedNote = stringResource(R.string.m3_render_truncated)
    var preview by remember { mutableStateOf<String?>(null) }
    val anchorBridge = remember { AnchorBridge() }
    anchorBridge.handler = onAnchor

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fallbackPx = with(density) { maxWidth.roundToPx() }
        // Prefer the TextView's real measured px width: maxWidth is Dp and roundToPx uses the
        // composition density, and when they differ (tests without an Activity, rescaled density)
        // tables size columns and images wrong. Use the fallback until measured, then re-render.
        var measuredPx by remember { mutableIntStateOf(0) }
        val widthPx = if (measuredPx > 0) measuredPx else fallbackPx
        val textView = remember {
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                setLineSpacing(0f, 1.15f)
                typeface = Typeface.DEFAULT
                setTextIsSelectable(true)
            }
        }
        val rendered = remember { RenderedMark() }
        anchorBridge.view = textView
        AndroidView(
            factory = { textView },
            update = { view ->
                if (!markdown.isNullOrBlank() && widthPx > 0 && rendered.needs(markdown, widthPx, palette, textSizeSp, baseUrl, linkBaseUrl, repo)) {
                    rendered.record(markdown, widthPx, palette, textSizeSp, baseUrl, linkBaseUrl, repo)
                    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                    val sections = ArrayList<OutlineSection>()
                    // Malformed Markdown must not take down the whole block: HtmlText already
                    // guards its renderer the same way.
                    runCatching {
                        MarkDownProvider.setMdText(
                            view,
                            ReferenceLinks.expand(capForRender(markdown, truncatedNote), repo),
                            widthPx,
                            palette,
                            baseUrl,
                            linkBaseUrl,
                            onImageClick = { preview = it },
                            onAnchorClick = { anchor -> anchorBridge.onAnchor(anchor) },
                            outline = sections,
                        )
                    }
                    view.post { outline?.bind(view, sections) }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned {
                    anchorBridge.topInWindow = it.positionInWindow().y
                    outline?.topInWindow = it.positionInWindow().y
                }
                .onSizeChanged { if (it.width != measuredPx) measuredPx = it.width },
        )
    }
    preview?.let { url ->
        ImageViewerDialog(url = url, onDismiss = { preview = null })
    }
}

/** Renders raw HTML (e.g. GitHub's server-side README rendering) through the same pipeline. */
@Composable
fun HtmlText(
    html: String?,
    modifier: Modifier = Modifier,
    textSizeSp: Float = 14f,
    baseUrl: String? = null,
    linkBaseUrl: String? = null,
    /** Same `onAnchor` as [MarkdownText]: in-page `#xxx` jumps inside a README. */
    onAnchor: ((anchor: String, yInView: Int, viewTopInWindow: Float) -> Unit)? = null,
    /** Receives the document's headings, for a table of contents. */
    outline: OutlineController? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val palette = markdownPalette()
    val truncatedNote = stringResource(R.string.m3_render_truncated)
    var preview by remember { mutableStateOf<String?>(null) }
    val anchorBridge = remember { AnchorBridge() }
    anchorBridge.handler = onAnchor

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fallbackPx = with(density) { maxWidth.roundToPx() }
        // Prefer the TextView's real measured px width: maxWidth is Dp and roundToPx uses the
        // composition density, and when they differ (tests without an Activity, rescaled density)
        // tables size columns and images wrong. Use the fallback until measured, then re-render.
        var measuredPx by remember { mutableIntStateOf(0) }
        val widthPx = if (measuredPx > 0) measuredPx else fallbackPx
        val textView = remember {
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                setLineSpacing(0f, 1.15f)
                setTextIsSelectable(true)
            }
        }
        val rendered = remember { RenderedMark() }
        anchorBridge.view = textView
        AndroidView(
            factory = { textView },
            update = { view ->
                if (!html.isNullOrBlank() && widthPx > 0 && rendered.needs(html, widthPx, palette, textSizeSp, baseUrl, linkBaseUrl, null)) {
                    rendered.record(html, widthPx, palette, textSizeSp, baseUrl, linkBaseUrl, null)
                    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                    val sections = ArrayList<OutlineSection>()
                    runCatching {
                        HtmlHelper.htmlIntoTextView(
                            view,
                            capForRender(html, truncatedNote),
                            widthPx,
                            palette,
                            baseUrl,
                            linkBaseUrl,
                            onImageClick = { preview = it },
                            onAnchorClick = { anchor -> anchorBridge.onAnchor(anchor) },
                            outline = sections,
                        )
                    }
                    view.post { outline?.bind(view, sections) }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned {
                    anchorBridge.topInWindow = it.positionInWindow().y
                    outline?.topInWindow = it.positionInWindow().y
                }
                .onSizeChanged { if (it.width != measuredPx) measuredPx = it.width },
        )
    }
    preview?.let { url ->
        ImageViewerDialog(url = url, onDismiss = { preview = null })
    }
}

/**
 * Base URL for **relative images** in a repository's README / issue / release markdown.
 *
 * `raw.githubusercontent.com` serves the file bytes directly (no HTML page in between), which is
 * what an image loader needs. `HEAD` works when the branch is not known; pass the real default
 * branch when there is one.
 */
fun repoRawBaseUrl(owner: String, repo: String, branch: String? = null): String =
    "https://raw.githubusercontent.com/$owner/$repo/${branch?.takeIf { it.isNotBlank() } ?: "HEAD"}/"

/**
 * Base URL for **relative links** in a repository's README (`[docs](docs/x.md)`, `LICENSE`…).
 *
 * GitHub's API leaves those hrefs relative (its own renderer rewrites them to
 * `github.com/{o}/{r}/blob/<ref>/…`), and once they are rewritten that way `SchemeParser`
 * turns them into *our* screens — so a README link opens the file in the app instead of
 * going out to a browser.
 */
fun repoBlobBaseUrl(owner: String, repo: String, branch: String? = null): String =
    "https://github.com/$owner/$repo/blob/${branch?.takeIf { it.isNotBlank() } ?: "HEAD"}/"

/**
 * Reading palette, all taken from the current theme: inline `code` uses the faintest layer so it
 * does not compete with the body (and is never red); code blocks use the theme's own code colours
 * ([LocalCodePalette]); links use `primary`; quotes and dividers use `outlineVariant`.
 */
@Composable
private fun markdownPalette(): MarkdownPalette {
    val scheme = MaterialTheme.colorScheme
    val code = LocalCodePalette.current
    return remember(scheme, code) {
        MarkdownPalette(            text = scheme.onSurface.toArgb(),
            link = scheme.primary.toArgb(),
            inlineCodeBackground = scheme.surfaceContainerHigh.toArgb(),
            inlineCodeText = scheme.onSurfaceVariant.toArgb(),
            codeBackground = code.backgroundArgb,
            codeText = code.plainArgb,
            quote = scheme.outlineVariant.toArgb(),
            divider = scheme.outlineVariant.toArgb(),
            // Translation text is secondary: it must never look like the author's own words.
            textSecondary = scheme.onSurfaceVariant.toArgb(),
            codeColors = MarkdownCodeColors(
                keyword = code.keywordArgb,
                comment = code.commentArgb,
                string = code.stringArgb,
                number = code.numberArgb,
                function = code.functionArgb,
                type = code.typeArgb,
            ),
        )
    }
}

    if (markdown.isNullOrBlank()) "" else MarkDownProvider.stripMdText(markdown)

/**
 * Table-of-contents state for a rendered document: the heading list plus the mapping from a heading
 * to its pixel offset inside the text view. Offsets are resolved lazily because images load after
 * the first layout and shift everything below them.
 */
class OutlineController {
    var sections: List<OutlineSection> by mutableStateOf(emptyList())
        internal set

    /** The text view's Y in the window as of the last layout pass. */
    var topInWindow: Float = 0f
        internal set

    private var lineTop: ((Int) -> Int?)? = null

    internal fun bind(view: TextView, sections: List<OutlineSection>) {
        lineTop = { offset -> lineTopOf(view, offset) }
        // Only h1-h3 make a usable list, and the recorded offsets may be a few characters off if the
        // span builder trimmed whitespace, so re-anchor each title in the final text.
        val text = view.text
        if (text == null) {
            this.sections = sections.filter { it.level <= 3 }
            return
        }
        var cursor = 0
        this.sections = sections.mapNotNull { section ->
            if (section.level > 3) return@mapNotNull null
            val offset = anchor(text, section, cursor)
            cursor = offset + section.title.length
            section.copy(offset = offset)
        }
    }

    private fun anchor(text: CharSequence, section: OutlineSection, cursor: Int): Int {
        val recorded = section.offset.coerceIn(0, text.length)
        if (text.startsWith(section.title, recorded)) return recorded
        val found = text.indexOf(section.title, maxOf(cursor, recorded - 64))
        return if (found >= 0 && found <= recorded + 64) found else recorded
    }

    /** Pixel offset of [section] inside the text view, or null before the first layout. */
    fun yOf(section: OutlineSection): Int? = lineTop?.invoke(section.offset)
}

private fun lineTopOf(view: TextView, offset: Int): Int? {
    val layout = view.layout ?: return null
    val text = view.text ?: return null
    if (offset !in 0 until text.length) return null
    return layout.getLineTop(layout.getLineForOffset(offset))
}

/**
 * Remember which content was last rendered, to avoid re-injecting the HTML on every
 * recomposition (which reloads images). The key is the full input set baked into the spans:
 * palette colours and the base URLs change image/link resolution, so omitting them left the
 * old theme's colours on screen after a theme or font-size switch.
 */
private class RenderedMark {
    private var html: String? = null
    private var width: Int = 0
    private var palette: MarkdownPalette? = null
    private var textSizeSp: Float = 0f
    private var baseUrl: String? = null
    private var linkBaseUrl: String? = null
    private var repo: String? = null

    fun needs(
        content: String,
        widthPx: Int,
        palette: MarkdownPalette,
        textSizeSp: Float,
        baseUrl: String?,
        linkBaseUrl: String?,
        repo: String?,
    ): Boolean = html != content || width != widthPx || this.palette != palette ||
        this.textSizeSp != textSizeSp || this.baseUrl != baseUrl ||
        this.linkBaseUrl != linkBaseUrl || this.repo != repo

    fun record(
        content: String,
        widthPx: Int,
        palette: MarkdownPalette,
        textSizeSp: Float,
        baseUrl: String?,
        linkBaseUrl: String?,
        repo: String?,
    ) {
        html = content
        width = widthPx
        this.palette = palette
        this.textSizeSp = textSizeSp
        this.baseUrl = baseUrl
        this.linkBaseUrl = linkBaseUrl
        this.repo = repo
    }
}

/**
 * Upper bound on what the synchronous main-thread parse will chew on. Moving the whole
 * commonmark/HtmlSpanner pipeline off the main thread needs a TextView-less entry point the
 * legacy renderer does not have; until that exists, pathological documents (megabyte READMEs)
 * degrade to a truncated render with a visible note instead of freezing the UI for seconds.
 */
private const val MAX_RENDER_CHARS = 512_000

private fun capForRender(source: String, note: String): String {
    if (source.length <= MAX_RENDER_CHARS) return source
    val cut = source.lastIndexOf("\n\n", MAX_RENDER_CHARS).takeIf { it > 0 } ?: MAX_RENDER_CHARS
    return source.substring(0, cut) + "\n\n---\n\n" + note
}

/**
 * Bridge for in-page anchors. The legacy pipeline does not keep heading ids, so `#foo-bar` is turned
 * back into `foo bar` and searched in the rendered text, then the layout gives that line's top offset.
 * Missing anchors are ignored. Fields are not Compose state: read on click only.
 */
private class AnchorBridge {
    var view: android.widget.TextView? = null
    var topInWindow: Float = 0f
    var handler: ((String, Int, Float) -> Unit)? = null

    fun onAnchor(anchor: String) {
        val textView = view ?: return
        val y = anchorY(textView, anchor) ?: return
        handler?.invoke(anchor, y, topInWindow)
    }
}

private fun anchorY(textView: android.widget.TextView, anchor: String): Int? {
    val layout = textView.layout ?: return null
    val text = textView.text?.toString() ?: return null
    val heading = anchor.removePrefix("user-content-").replace('-', ' ').replace('_', ' ').trim()
    val candidates = listOf(heading, anchor).filter { it.isNotBlank() }
    val index = candidates.map { text.indexOf(it, ignoreCase = true) }
        .filter { it >= 0 }
        .minOrNull() ?: return null
    val line = layout.getLineForOffset(index)
    return layout.getLineTop(line)
}

