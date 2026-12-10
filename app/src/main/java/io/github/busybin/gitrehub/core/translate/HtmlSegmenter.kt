package io.github.busybin.gitrehub.core.translate

/**
 * Cuts a rendered README's HTML into translatable text runs.
 *
 * The document is HTML produced by GitHub (`<p>`, `<ul>`, `<table>`, `<pre><code>`…), and the
 * renderer ([io.github.busybin.gitrehub.provider.timeline.HtmlHelper]) keeps every tag it knows,
 * so the segmentation has to respect the same structure:
 *
 * - **Never translated**: `<pre>`, `<code>`, `<script>`, `<style>`, `<svg>`. Those are code or
 *   markup; sending them away costs money and can come back corrupted.
 * - **Split**: `p`, `li`, `td`, `th`, `h1`–`h6`, `blockquote` all end a block. Nested tags inside
 *   them (`strong`, `a`, `img`, `code`) do not.
 * - **Never merged across blocks**: two adjacent paragraphs are two blocks even if there is no
 *   blank line between them, so a translation cannot shift paragraph boundaries.
 *
 * A block keeps **one range per text node**. Text runs separated by inline markup are translated
 * as one sentence but stored back into their own ranges, so `<a href>`, `<strong>` and `<img>` are
 * never cut out — see [TranslateBlock.runs]. The earlier version derived the end offset from the
 * stripped text length, which cut through a tag whenever a paragraph had a link or emphasis and
 * left fragments like `style="…"` visible in the README.
 *
 * Anything not recognised is left alone: a missed paragraph shows the original, which is a far
 * smaller failure than mangling the document.
 */
object HtmlSegmenter {

    /** Tags whose whole subtree must not be translated. */
    private val SKIP_SUBTREE = setOf(
        "pre", "code", "script", "style", "svg", "math", "kbd", "samp", "var", "tt",
        // Not prose either; left alone so a translated README cannot start showing their content.
        "noscript", "textarea", "template", "iframe", "object", "canvas",
    )

    /** Inline skipped tags: their content is never sent, but they do not split the sentence/block. */
    private val INLINE_SKIP = setOf("code", "kbd", "samp", "var", "tt")

    /** Tags that close the current text run (a heading and a paragraph are separate blocks). */
    private val BLOCK_TAGS = setOf(
        "p", "div", "li", "td", "th", "tr", "table", "ul", "ol",
        "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "dt", "dd",
    )

    /** The tag [io.github.busybin.gitrehub.provider.timeline.handler.TranslationHandler] renders. */
    const val TRANSLATION_TAG = "gh-translation"

    /** A run shorter than this is a label/separator ("·", "v1.2.3", "MIT") and is left alone. */
    private const val MIN_TRANSLATABLE = 2

    /**
     * A run needs at least this many letters before it is worth a round trip: badges, version
     * strings and pure symbols are never translated, and neither is a bare "English" word.
     */
    private const val MIN_LETTERS = 2

    fun segment(html: String): List<TranslateBlock> {
        if (html.isBlank()) return emptyList()
        val blocks = ArrayList<TranslateBlock>()
        val runs = ArrayList<IntRange>()
        var runStart = -1
        var runEnd = -1
        var skipDepth = 0
        var i = 0

        fun closeRun() {
            if (runStart >= 0 && runEnd > runStart) runs.add(runStart until runEnd)
            runStart = -1
            runEnd = -1
        }

        fun flush(endAt: Int) {
            closeRun()
            if (runs.isEmpty()) return
            val adjusted = trimEdges(html, runs)
            runs.clear()
            if (adjusted.isEmpty()) return
            val text = textOf(html, adjusted)
            if (!worthTranslating(text)) return
            blocks.add(TranslateBlock(blocks.size, text, adjusted, endAt))
        }

        fun findTagEnd(html: String, from: Int): Int {
            // A '>' inside a quoted attribute value (title="a -> b") must not end the tag early,
            // or the rest of the attribute is treated as text and can be translated in place.
            var quote: Char? = null
            var j = from + 1
            while (j < html.length) {
                val c = html[j]
                if (quote != null) {
                    if (c == quote) quote = null
                } else if (c == '"' || c == '\'') {
                    quote = c
                } else if (c == '>') {
                    return j
                }
                j++
            }
            return -1
        }

        while (i < html.length) {
            if (html[i] == '<') {
                if (html.startsWith("<!--", i)) {
                    // A comment is markup: it ends the current run but must never turn into a block,
                    // and it may contain a `>` that would otherwise be mistaken for a tag end.
                    val end = html.indexOf("-->", i + 4)
                    closeRun()
                    i = if (end < 0) html.length else end + 3
                    continue
                }
                val close = findTagEnd(html, i)
                if (close < 0) {
                    // Unterminated tag: treat the rest as text (the renderer does the same).
                    if (skipDepth == 0) {
                        if (runStart < 0) runStart = i
                        runEnd = html.length
                    }
                    i = html.length
                    continue
                }
                val tag = html.substring(i, close + 1)
                val name = tagName(tag)
                val isClosing = tag.length > 1 && tag[1] == '/'
                val selfClosing = tag.endsWith("/>") || isVoid(tag)
                if (name in SKIP_SUBTREE) {
                    // Block-level skipped subtrees (pre, script, …) end the current block;
                    // inline ones (code, kbd, …) only end the current run, so the sentence
                    // around them stays ONE block and is translated with its context intact
                    // instead of as fragments ("Run" / "and wait.") that read as nonsense.
                    if (!isClosing && !selfClosing) {
                        if (name in INLINE_SKIP) closeRun() else flush(i)
                        skipDepth++
                    } else if (isClosing) {
                        if (skipDepth > 0) skipDepth--
                    }
                    i = close + 1
                    continue
                }
                if (skipDepth > 0) {
                    i = close + 1
                    continue
                }
                if (name in BLOCK_TAGS) {
                    flush(i)
                } else {
                    // Inline markup (`<a>`, `<strong>`, `<br>`): the sentence continues, but the
                    // next text node is a separate range so the tag itself is never touched.
                    closeRun()
                }
                i = close + 1
                continue
            }
            if (skipDepth == 0) {
                if (runStart < 0) runStart = i
                runEnd = i + 1
            }
            i++
        }
        flush(html.length)
        return blocks
    }

    /**
     * Puts [translations] (same order as [blocks]) back into [html].
     *
     * Two modes, matching the two views the proposal settled on:
     * - [bilingual] `true` keeps the original paragraph and appends the translation in a
     *   `<gh-translation>` block right after it — the reader can always check the source.
     * - [bilingual] `false` replaces the visible text, for "only show the translation"; markup
     *   (links, images, emphasis) stays in place, only the text runs are swapped out.
     *
     * The document is rebuilt front to back, so no offset can shift under a previous replacement.
     * Translated text is HTML escaped: it lands inside the host tag, where a stray `<` would
     * corrupt the whole document.
     */
    fun apply(
        html: String,
        blocks: List<TranslateBlock>,
        translations: Map<Int, String>,
        bilingual: Boolean = true,
    ): String {
        if (translations.isEmpty()) return html
        val out = StringBuilder(html.length + translations.size * 32)
        var cursor = 0
        for (block in blocks) {
            val translated = translations[block.index]?.takeIf { it.isNotBlank() } ?: continue
            val safe = sanitize(translated)
            if (safe.isBlank()) continue
            if (block.runs.isEmpty() || block.insertAt < cursor) continue
            if (bilingual) {
                out.append(html, cursor, block.insertAt)
                out.append("<$TRANSLATION_TAG class=\"tr\">").append(safe).append("</$TRANSLATION_TAG>")
            } else {
                // The whole translation goes into the LAST run and every earlier run's text is
                // dropped (its markup stays). Putting it in the first run turned the sentence
                // around a link/emphasis into that element's text and deleted the rest.
                val last = block.runs.last()
                var copied = cursor
                for (run in block.runs.dropLast(1)) {
                    out.append(html, copied, run.first)
                    copied = run.last + 1
                }
                out.append(html, copied, last.first)
                out.append(safe)
                copied = last.last + 1
                out.append(html, copied, block.insertAt)
            }
            cursor = block.insertAt
        }
        out.append(html, cursor, html.length)
        return out.toString()
    }

    /**
     * Engines sometimes answer with markdown fences, quotes or leading labels. Only plain text is
     * acceptable here: it lands inside the host tag, where a stray `<` would corrupt the document.
     */
    internal fun sanitize(text: String): String {
        var t = text.trim()
        // Engines sometimes prefix the answer with a label; strip the common ones.
        t = t.removePrefix("Translation:").removePrefix("译文：").removePrefix("译文:").trim()
        t = t.removeSurrounding("```", "```").trim()
        t = t.removeSurrounding("\"", "\"").trim()
        return t.replace("<", "&lt;").replace(">", "&gt;")
    }

    private fun worthTranslating(text: String): Boolean {
        if (text.length < MIN_TRANSLATABLE) return false
        // Needs real words: a run of digits/punctuation/a single Latin letter is a label.
        val letters = text.count { it.isLetter() }
        if (letters < MIN_LETTERS) return false
        // A URL or a path is not prose.
        if (text.startsWith("http://") || text.startsWith("https://")) return false
        return true
    }

    /** Drops leading/trailing whitespace, which can span several runs around inline tags. */
    private fun trimEdges(html: String, runs: List<IntRange>): List<IntRange> {
        val out = ArrayList<IntRange>(runs.size)
        var leading = true
        for (run in runs) {
            var start = run.first
            if (leading) {
                while (start <= run.last && html[start].isWhitespace()) start++
                if (start > run.last) continue
                leading = false
            }
            out.add(start..run.last)
        }
        var trailing = true
        for (i in out.indices.reversed()) {
            val run = out[i]
            var last = run.last
            if (trailing) {
                while (last >= run.first && html[last].isWhitespace()) last--
                if (last < run.first) {
                    out.removeAt(i)
                    continue
                }
                trailing = false
            }
            out[i] = run.first..last
        }
        return out
    }

    /**
     * Engine-facing text: each run's own characters, with one space inserted where two runs were
     * only separated by a tag and are both word characters (`Line one<br>Line two` must not become
     * `Line oneLine two`, while `now<b>.</b>` must stay `now.`).
     */
    private fun textOf(html: String, runs: List<IntRange>): String {
        val sb = StringBuilder()
        runs.forEachIndexed { index, run ->
            // Runs split by inline markup often carry their own surrounding spaces; joining
            // them verbatim produced double spaces ("Run  and wait.").
            val piece = html.substring(run.first, run.last + 1)
                .let { if (sb.isNotEmpty() && sb.last() == ' ') it.trimStart() else it }
            if (index > 0 && sb.isNotEmpty() && piece.isNotEmpty() &&
                sb.last().isLetterOrDigit() && piece.first().isLetterOrDigit()
            ) {
                sb.append(' ')
            }
            sb.append(piece)
        }
        return sb.toString().trim()
    }

    private fun tagName(tag: String): String {
        var i = 1
        if (i < tag.length && tag[i] == '/') i++
        val start = i
        while (i < tag.length && tag[i].isLetterOrDigit()) i++
        return tag.substring(start, i).lowercase()
    }

    private fun isVoid(tag: String): Boolean {
        val name = tagName(tag)
        return name in VOID_TAGS
    }

    private val VOID_TAGS = setOf(
        "br", "img", "hr", "input", "meta", "link", "area", "base", "col", "embed", "source", "track", "wbr",
    )
}
