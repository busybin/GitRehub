package io.github.busybin.gitrehub.provider.markdown.extension.emoji.internal

import io.github.busybin.gitrehub.provider.emoji.EmojiStore
import io.github.busybin.gitrehub.provider.markdown.extension.emoji.Emoji
import org.commonmark.node.Node
import org.commonmark.node.Nodes
import org.commonmark.parser.delimiter.DelimiterProcessor
import org.commonmark.parser.delimiter.DelimiterRun

/** Pairs the two `:` of an alias and moves the text between them into an [Emoji] node. */
class EmojiDelimiterProcessor : DelimiterProcessor {
    override fun getOpeningCharacter() = ':'
    override fun getClosingCharacter() = ':'
    override fun getMinLength() = 1

    override fun process(openerRun: DelimiterRun, closerRun: DelimiterRun): Int {
        if (openerRun.length() < 1 || closerRun.length() < 1) return 0
        // Pair only when the text between the colons is a known alias. Pairing blindly turned
        // "10:30:00" into "103000" and ate the colons of any alias the local table does not have
        // (shipit, octocat, trollface, probot); the delimiter is consumed and never given back, so
        // there was no way to recover the text later in the pipeline.
        if (EmojiStore.unicode(textBetween(openerRun, closerRun)) == null) return 0
        val node: Node = Emoji()
        for (child in Nodes.between(openerRun.opener, closerRun.closer)) {
            node.appendChild(child)
        }
        openerRun.opener.insertAfter(node)
        return 1
    }

    /** The literal text between the two delimiter runs, without the colons. */
    private fun textBetween(openerRun: DelimiterRun, closerRun: DelimiterRun): String {
        val builder = StringBuilder()
        var node = openerRun.opener.next
        while (node != null && node !== closerRun.closer) {
            builder.append((node as? org.commonmark.node.Text)?.literal ?: "")
            node = node.next
        }
        return builder.toString().trim()
    }
}
