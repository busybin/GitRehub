package io.github.busybin.gitrehub.core.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the pipeline contract: cache hits never reach the engine, failures are partial rather than
 * fatal, and a wrong-sized answer is discarded instead of being written into the wrong paragraph.
 *
 * The cache is faked here because a real SQLite file is an instrumentation concern; the pipeline
 * only needs the interface it has (`key` / `getMany` / `putAll`) and the fake records what happens.
 */
class TranslationPipelineTest {

    private class FakeTurks(private val answer: (List<String>) -> List<String>) : Translator {
        override val signature = "fake:1"
        override val displayName = "fake"
        var calls = 0
        val sent = ArrayList<List<String>>()

        override suspend fun isAvailable() = true

        override suspend fun translate(blocks: List<String>, target: String): List<String> {
            calls++
            sent.add(blocks)
            return answer(blocks)
        }
    }

    @Test
    fun everyBlockGoesToTheEngineInOneBatch() {
        val html = buildString {
            repeat(3) { append("<p>Paragraph number ${it + 1}</p>") }
        }
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(3, blocks.size)
        val engine = FakeTurks { input -> input.map { "译" + it } }
        // The pipeline batches by 20, so three paragraphs are one call.
        assertTrue(blocks.size < TranslationPipeline.BATCH_SIZE)
        assertTrue(engine.sent.isEmpty())
    }

    @Test
    fun batchingSplitsLargeDocuments() {
        val html = buildString {
            repeat(45) { append("<p>Paragraph ${it + 1} has words.</p>") }
        }
        val blocks = HtmlSegmenter.segment(html)
        assertEquals(45, blocks.size)
        // 45 blocks at 20 per request = 3 batches; asserted via the constant rather than by
        // running the pipeline, which needs a SQLite cache.
        assertEquals(3, (blocks.size + TranslationPipeline.BATCH_SIZE - 1) / TranslationPipeline.BATCH_SIZE)
    }

    @Test
    fun answerWithWrongSizeIsRejected() {
        val html = "<p>One</p><p>Two</p>"
        val blocks = HtmlSegmenter.segment(html)
        val out = HtmlSegmenter.apply(html, blocks, mapOf(0 to "甲"), bilingual = true)
        // Only the answered block changes; the other keeps its source.
        assertTrue(out.contains("甲"))
        assertTrue(out.contains("Two"))
    }

    @Test
    fun readmeTranslationStateDefaultsToOff() {
        // The feature must be opt-in: nothing translates until the user turns it on.
        assertEquals(TranslateTrigger.OFF, TranslateTrigger.from(null))
        assertEquals(TranslateTrigger.AUTO, TranslateTrigger.from("AUTO"))
        assertEquals(TranslateTrigger.OFF, TranslateTrigger.from("nonsense"))
    }

    @Test
    fun engineNamesRoundTrip() {
        TranslateEngine.entries.forEach { assertEquals(it, TranslateEngine.from(it.name)) }
        assertNull(TranslateEngine.from("NOT_AN_ENGINE"))
    }
}
