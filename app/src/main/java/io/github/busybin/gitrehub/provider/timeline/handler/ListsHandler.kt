package io.github.busybin.gitrehub.provider.timeline.handler

import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import io.github.busybin.gitrehub.helper.rendering.SpannableBuilder.Companion.builder
import net.nightwhistler.htmlspanner.TagNodeHandler
import org.htmlcleaner.TagNode

/** `<li>` inside `<ul>`/`<ol>`, including GitHub task-list checkboxes. */
class ListsHandler(private val checked: Drawable?, private val unchecked: Drawable?) :
    TagNodeHandler() {

    /**
     * Next number per `<ol>` node, seeded from its `start` attribute. Counting by rescanning
     * siblings for every item was O(n²) on long lists (and ignored `start`, renumbering
     * `3. a` from 1). One handler instance serves one render, so this map is render-scoped.
     */
    private val counters = HashMap<TagNode, Int>()

    override fun beforeChildren(node: TagNode, builder: SpannableStringBuilder) {
        val parent = node.parent?.name
        if (parent == "ol") {
            val ol = node.parent
            val next = counters[ol] ?: ol?.getAttributeByName("start")?.toIntOrNull() ?: 1
            counters[ol] = next + 1
            builder.append("$next. ")
        } else if (parent == "ul") {
            val task = node.childTags?.firstOrNull { it.name == "input" }
            when {
                task == null -> builder.append("\u2022 ")
                checked == null || unchecked == null ->
                    builder.append(if (task.getAttributeByName("checked") != null) "\u2611" else "\u2610")
                else -> builder.append(
                    builder().append(if (task.getAttributeByName("checked") != null) checked else unchecked)
                ).append(" ")
            }
        }
    }

    override fun handleTagNode(node: TagNode, builder: SpannableStringBuilder, start: Int, end: Int) {
        appendNewLine(builder)
    }
}
