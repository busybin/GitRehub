package io.github.busybin.gitrehub.core.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the two behaviours the whole feature depends on:
 *
 * 1. code is never translated (a translated code block is worse than an untranslated README);
 * 2. the offsets survive a round trip, so the translation lands in the right paragraph instead of
 *    shifting the document.
 */
class HtmlSegmenterTest {

    @Test
    fun codeBlocksAreNeverTranslated() {
        val html = "<p>Install it first.</p><pre><code>cargo install foo</code></pre>"
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(listOf("Install it first."), blocks.map { it.text })
    }

    @Test
    fun inlineCodeSplitsTheParagraphButIsNeverSent() {
        val html = "<p>Run <code>make build</code> and wait.</p>"
        val blocks = HtmlSegmenter.segment(html)
        // Inline code is never sent, but it no longer splits the sentence into fragments:
        // "Run" and "and wait." stay one block so each fragment keeps its context.
        assertEquals(listOf("Run and wait."), blocks.map { it.text })
        assertTrue(blocks.none { it.text.contains("make build") })
        // The runs still point at the original text on either side of the <code> element.
        blocks.flatMap { it.runs }.forEach { run ->
            assertTrue(!html.substring(run.first, run.last + 1).contains("make build"))
        }
    }

    @Test
    fun inlineMarkupIsNeverCutInHalf() {
        val html = """<p>Click <a href="https://example.com/x?a=1">here</a> and <b>now</b>.</p>"""
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(listOf("Click here and now."), blocks.map { it.text })
        val block = blocks.single()
        // One range per text node: the markup between them is never part of a replacement.
        assertEquals(5, block.runs.size)
        assertEquals(
            "Click here and now.",
            block.runs.joinToString("") { html.substring(it.first, it.last + 1) },
        )
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "点这里"), bilingual = true)
        // The anchor survives byte for byte and the translation lands inside the paragraph.
        assertTrue(out.contains("""<a href="https://example.com/x?a=1">here</a>"""))
        assertTrue(out.endsWith(""".<gh-translation class="tr">点这里</gh-translation></p>"""))
    }

    @Test
    fun replacementModeKeepsLinksAndEmphasis() {
        val html = """<p>Click <a href="https://example.com">here</a> and <b>now</b>.</p>"""
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "点这里"), bilingual = false)
        assertFalse(out.contains("Click"))
        assertFalse(out.contains(">here<"))
        assertFalse(out.contains(">now<"))
        assertTrue(out.contains("""<a href="https://example.com"></a>"""))
        assertTrue(out.contains("<b></b>"))
        assertTrue(out.contains("点这里"))
        assertTrue(out.endsWith("</p>"))
    }

    @Test
    fun brSeparatesWordsWithoutGlueingThem() {
        val html = "<p>Line one<br>Line two</p>"
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(listOf("Line one Line two"), blocks.map { it.text })
    }

    @Test
    fun styleAndCommentsAreNeverTranslated() {
        val html = "<!-- a > b --><style>.a { color: red }</style><p>Hello there</p>"
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(listOf("Hello there"), blocks.map { it.text })
    }

    @Test
    fun headingsAndParagraphsAreSeparateBlocks() {
        val html = "<h2>Getting started</h2><p>First paragraph.</p><ul><li>One item</li><li>Two items</li></ul>"
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(
            listOf("Getting started", "First paragraph.", "One item", "Two items"),
            blocks.map { it.text },
        )
    }

    @Test
    fun tableCellsAreIndividualBlocks() {
        val html = "<table><tr><td>Name</td><td>Description</td></tr></table>"
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(listOf("Name", "Description"), blocks.map { it.text })
    }

    @Test
    fun offsetsPointAtTheOriginalText() {
        val html = "<p>Hello world</p>"
        val block = HtmlSegmenter.segment(html).single()
        assertEquals("Hello world", html.substring(block.start, block.end))
        assertEquals("Hello world", block.text)
    }

    @Test
    fun badgesAndLabelsAreSkipped() {
        val html = "<p>v1.2.3</p><p>·</p><p>MIT</p><p>This is a real sentence.</p>"
        val blocks = HtmlSegmenter.segment(html)
        // "MIT" has three letters, so it is kept; the version and the separator are not sentences
        // worth a request.
        assertTrue(blocks.none { it.text == "v1.2.3" })
        assertTrue(blocks.none { it.text == "·" })
        assertTrue(blocks.any { it.text == "This is a real sentence." })
    }

    @Test
    fun bilingualApplyKeepsTheOriginal() {
        val html = "<p>Hello world</p>"
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "你好，世界"), bilingual = true)
        assertTrue(out.contains("Hello world"))
        assertTrue(out.contains("你好，世界"))
        assertTrue(out.contains(HtmlSegmenter.TRANSLATION_TAG))
    }

    @Test
    fun replacementApplyRemovesTheOriginal() {
        val html = "<p>Hello world</p>"
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "你好，世界"), bilingual = false)
        assertFalse(out.contains("Hello world"))
        assertTrue(out.contains("你好，世界"))
        assertFalse(out.contains(HtmlSegmenter.TRANSLATION_TAG))
    }

    @Test
    fun multipleBlocksKeepOrderWhenReplacedBackToFront() {
        val html = "<p>Alpha</p><p>Beta</p>"
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(
            html,
            blocks,
            mapOf(0 to "甲", 1 to "乙"),
            bilingual = false,
        )
        assertTrue(out.indexOf("甲") < out.indexOf("乙"))
    }

    @Test
    fun markupFromTheEngineIsEscaped() {
        val html = "<p>Hello</p>"
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "<script>x</script>"), bilingual = false)
        assertFalse(out.contains("<script>"))
        assertTrue(out.contains("&lt;script&gt;"))
    }

    @Test
    fun sanitizeStripsProviderHabits() {
        assertEquals("你好", HtmlSegmenter.sanitize("Translation: 你好"))
        assertEquals("你好", HtmlSegmenter.sanitize("```\n你好\n```"))
        assertEquals("你好", HtmlSegmenter.sanitize("  你好  "))
    }

    @Test
    fun alreadyChineseIsNotTranslatedAgain() {
        assertTrue(LanguageGuard.alreadyInTarget("这是一个中文段落。", "zh-CN"))
        assertTrue(LanguageGuard.alreadyInTarget("這是繁體中文段落。", "zh-TW"))
        assertFalse(LanguageGuard.alreadyInTarget("This is an English paragraph.", "zh-CN"))
        // A Chinese README with English identifiers must still count as Chinese.
        assertTrue(LanguageGuard.alreadyInTarget("使用 GitHub Actions 构建发布流程。", "zh-CN"))
    }

    @Test
    fun japaneseNeedsKana() {
        assertTrue(LanguageGuard.alreadyInTarget("これは日本語の段落です。", "ja"))
        // Kanji-only text is Chinese as far as script detection can tell.
        assertFalse(LanguageGuard.alreadyInTarget("中文段落", "ja"))
    }

    @Test
    fun latinTargetsAreNeverSkipped() {
        assertFalse(LanguageGuard.alreadyInTarget("This is English.", "fr"))
    }
}
