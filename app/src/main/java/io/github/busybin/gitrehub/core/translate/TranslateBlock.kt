package io.github.busybin.gitrehub.core.translate

/**
 * One translatable piece of a rendered HTML document.
 *
 * The README is cut at the **text-node** level, not the block level: a heading, a paragraph, a
 * table cell and a list item each become one [TranslateBlock], while images, links and inline code
 * stay inside the block as markup.
 *
 * A block is a list of [runs]: the visible text nodes in document order. Markup between two runs
 * (`<a href=…>`, `<strong>`…) is left byte-for-byte untouched, so a translation can never be spliced
 * into the middle of a tag — the earlier version computed the end from the stripped text length and
 * did exactly that whenever a paragraph contained a link or emphasis.
 *
 * [text] is what an engine sees and what the cache hashes; [insertAt] is where a bilingual
 * translation is appended (just before the tag that ended the block).
 */
data class TranslateBlock(
    /** Stable index inside the document; the pipeline keeps this order for every engine call. */
    val index: Int,
    /** The visible text, tags stripped. This is what is sent to an engine and hashed for the cache. */
    val text: String,
    /** Text-only ranges (inclusive) in document order; markup between them is not covered. */
    val runs: List<IntRange>,
    /** Offset just past the block's markup, i.e. the position of the tag that ended it. */
    val insertAt: Int,
) {
    init {
        require(runs.isNotEmpty()) { "a block must carry at least one text run" }
    }

    /** First character of the first run. */
    val start: Int get() = runs.first().first

    /** Exclusive end of the last run. */
    val end: Int get() = runs.last().last + 1

    /** Short form for logs; never used as content. */
    fun preview(limit: Int = 60): String =
        if (text.length <= limit) text else text.take(limit) + "…"
}
