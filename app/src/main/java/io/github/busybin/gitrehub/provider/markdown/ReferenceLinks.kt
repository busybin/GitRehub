package io.github.busybin.gitrehub.provider.markdown

/**
 * Turns GitHub cross-references in Markdown (`#123`, `owner/repo#123`) into links, the way the
 * website renders them. Code spans and fenced blocks are left alone; mentions already have their
 * own extension and are not touched here.
 */
object ReferenceLinks {

    private val CROSS = Regex("""(?<![\w/.\-])([A-Za-z0-9][\w.\-]*/[A-Za-z0-9][\w.\-]*)#(\d+)\b""")
    private val LOCAL = Regex("""(?<![\[\w/&(])#(\d+)\b""")

    /** [repo] is `owner/name`; without it local `#123` references stay plain text. */
    fun expand(markdown: String, repo: String?): String {
        if (markdown.isEmpty() || (repo.isNullOrBlank() && !markdown.contains('/'))) return markdown
        val out = StringBuilder(markdown.length + 64)
        var inFence = false
        markdown.lineSequence().forEach { line ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence
                out.append(line)
            } else if (inFence) {
                out.append(line)
            } else {
                out.append(linkLine(line, repo))
            }
            out.append('\n')
        }
        return out.toString()
    }

    /**
     * Code spans (delimited by equal-length backtick runs, so ``code`` works) must not be
     * rewritten. The old single-character split flipped its parity on a double-backtick span
     * and rewrote the code inside it.
     */
    private fun linkLine(line: String, repo: String?): String {
        val out = StringBuilder(line.length + 16)
        var i = 0
        var segStart = 0
        var openRun = 0
        while (i < line.length) {
            if (line[i] == '`') {
                var j = i
                while (j < line.length && line[j] == '`') j++
                val run = j - i
                if (openRun == 0) {
                    out.append(replaceRefs(line.substring(segStart, i), repo))
                    out.append(line, i, j)
                    openRun = run
                    segStart = j
                } else if (run == openRun) {
                    out.append(line, segStart, j)
                    openRun = 0
                    segStart = j
                }
                i = j
            } else {
                i++
            }
        }
        out.append(
            if (openRun == 0) replaceRefs(line.substring(segStart), repo)
            else line.substring(segStart)
        )
        return out.toString()
    }

    private fun replaceRefs(text: String, repo: String?): String {
        // Only plain-text segments are rewritten. Markdown link destinations (`](...)`) and
        // HTML tags (`<a href="#123">`) are copied verbatim: the old whole-line regex rewrote
        // inside them too, leaking literal `[#123](…)` into href attributes and mangling
        // targets like `[guide](other/repo#7)`.
        val out = StringBuilder(text.length + 16)
        var cursor = 0
        var i = 0
        // Next-closer positions are cached and only ever move forward: re-searching from every
        // '<' to end-of-line made a long line with no '>' quadratic (tens of thousands of
        // "<x" repeats in one line froze the main thread). Once a closer is absent it stays
        // absent for the rest of the line.
        var nextGt = -1
        var nextParen = -1
        fun findGt(from: Int): Int {
            if (nextGt == -2) return -1
            if (nextGt < from) {
                nextGt = text.indexOf('>', from)
                if (nextGt < 0) nextGt = -2
            }
            return nextGt
        }
        fun findParen(from: Int): Int {
            if (nextParen == -2) return -1
            if (nextParen < from) {
                nextParen = text.indexOf(')', from)
                if (nextParen < 0) nextParen = -2
            }
            return nextParen
        }
        fun flushPlain(until: Int) {
            if (until > cursor) out.append(rewritePlain(text.substring(cursor, until), repo))
        }
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            when {
                c == '<' && next != null && (next.isLetter() || next == '/' || next == '!' || next == '?') -> {
                    val close = findGt(i + 1)
                    if (close < 0) {
                        i++
                        continue
                    }
                    flushPlain(i)
                    out.append(text, i, close + 1)
                    i = close + 1
                    cursor = i
                }
                c == ']' && next == '(' -> {
                    val close = findParen(i + 2)
                    if (close < 0) {
                        i++
                        continue
                    }
                    flushPlain(i)
                    out.append(text, i, close + 1)
                    i = close + 1
                    cursor = i
                }
                else -> i++
            }
        }
        flushPlain(text.length)
        return out.toString()
    }

    private fun rewritePlain(text: String, repo: String?): String {
        var result = CROSS.replace(text) { match ->
            val slug = match.groupValues[1]
            val number = match.groupValues[2]
            "[$slug#$number](https://github.com/$slug/issues/$number)"
        }
        if (!repo.isNullOrBlank()) {
            result = LOCAL.replace(result) { match ->
                val number = match.groupValues[1]
                "[#$number](https://github.com/$repo/issues/$number)"
            }
        }
        return result
    }
}
