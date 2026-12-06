package io.github.busybin.gitrehub.provider.timeline.handler

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.annotation.ColorInt
import io.github.busybin.gitrehub.helper.rendering.FontSpan
import net.nightwhistler.htmlspanner.TagNodeHandler
import org.htmlcleaner.TagNode

/**
 * Renders a translated paragraph appended under its original (bilingual README view).
 *
 * It has to look different from the source without shouting: slightly smaller and tinted with the
 * theme's secondary text colour. Italic is not used — it fights with scripts that do not italicise
 * well (Chinese, Japanese) and would make long Chinese paragraphs hard to read.
 *
 * The handler is registered for [TAG], a tag GitHub never emits, so a translation cannot be
 * confused with real document markup.
 */
class TranslationHandler(@field:ColorInt private val color: Int) : TagNodeHandler() {

    override fun handleTagNode(node: TagNode, builder: SpannableStringBuilder, start: Int, end: Int) {
        if (start < 0 || builder.length <= start) return
        // `end` is where the closing tag sits: styling up to it keeps the span inside the
        // translation instead of bleeding into the next paragraph.
        val to = end.coerceIn(start, builder.length)
        if (to <= start) return
        builder.setSpan(
            FontSpan(0.94f, Typeface.NORMAL, color),
            start,
            to,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }

    companion object {
        /** Not a real HTML tag; only the translation pipeline writes it. */
        const val TAG = "gh-translation"
    }
}
