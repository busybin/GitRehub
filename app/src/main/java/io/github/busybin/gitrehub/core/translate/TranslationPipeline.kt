package io.github.busybin.gitrehub.core.translate

import kotlinx.coroutines.CancellationException
import android.content.Context

/**
 * Turns a README's HTML into a translated copy of it, reusing everything already cached.
 *
 * Flow: [HtmlSegmenter] cuts the document → cache lookup by `sha256(text|target|engine)` → the
 * misses go to the engine in batches → [HtmlSegmenter.apply] puts the results back into the same
 * markup. Code blocks, inline code, links and images are never touched because the segmenter never
 * produced them.
 *
 * Batching is what makes this usable: an 80-paragraph README is 4 requests at 20 paragraphs each
 * instead of 80, and one failing batch leaves the other paragraphs translated (partial success is
 * reported, not swallowed).
 */
class TranslationPipeline(
    private val context: Context,
    private val translator: Translator,
    private val cache: TranslationCache,
) {

    data class Result(
        /** The document with translated runs substituted in. */
        val html: String,
        /** Blocks actually translated in this call (cache hits excluded). */
        val translated: Int,
        /** Blocks served from the cache. */
        val cached: Int,
        /** Blocks no engine could handle; they keep their original text. */
        val failed: Int,
        /** Blocks already in the target language, deliberately left untouched. */
        val skipped: Int = 0,
        /** Set when the whole run failed; the caller shows it and keeps the original README. */
        val error: Throwable? = null,
    ) {
        val hasTranslation: Boolean get() = translated + cached > 0

        /** Progress for the UI: 0..1 of the translatable blocks that carry a translation. */
        fun coverage(total: Int): Float =
            if (total <= 0) 0f else ((translated + cached + skipped).toFloat() / total).coerceIn(0f, 1f)
    }

    /**
     * Translates [html]. Blocks whose translation is already cached are applied immediately; the
     * rest are requested from the engine. [onPartial] is called with the document as each batch
     * lands, so the reader sees paragraphs fill in instead of waiting for the whole README.
     */
    suspend fun translate(
        html: String,
        target: String,
        /** Keep the original paragraph above each translation (bilingual view). */
        bilingual: Boolean = true,
        onPartial: ((Result) -> Unit)? = null,
    ): Result {
        if (html.isBlank()) return Result(html = html, translated = 0, cached = 0, failed = 0)
        val blocks = HtmlSegmenter.segment(html)
        if (blocks.isEmpty()) return Result(html = html, translated = 0, cached = 0, failed = 0)

        val keys = blocks.map { cache.key(it.text, target, translator.signature) }
        val cached = cache.getMany(keys)
        val translations = HashMap<Int, String>(blocks.size)
        blocks.forEachIndexed { i, block ->
            cached[keys[i]]?.let { translations[block.index] = it }
        }
        val cachedCount = translations.size

        // Serve the cached part at once: reopening a README should not touch the network at all.
        var current = HtmlSegmenter.apply(html, blocks, translations, bilingual = bilingual)
        val result = Result(html = current, translated = 0, cached = cachedCount, failed = 0)

        val missing = blocks.filterIndexed { i, block ->
            !cached.containsKey(keys[i]) && !LanguageGuard.alreadyInTarget(block.text, target)
        }
        // Paragraphs already in the target language are counted as done, not failed: they are
        // intentionally left untouched.
        val skipped = blocks.size - cachedCount - missing.size

        if (cachedCount + skipped > 0) onPartial?.invoke(result)
        if (missing.isEmpty()) return result.copy(skipped = skipped)
        var translatedCount = 0
        var failedCount = 0
        var lastError: Throwable? = null

        // 20 paragraphs per request: big enough to amortise the round trip, small enough that one
        // bad batch does not throw away a whole README.
        missing.chunked(BATCH_SIZE).forEach { batch ->
            val texts = batch.map { it.text }
            val answers = runCatching { translator.translate(texts, target) }
                .getOrElse { error ->
                    // Leaving the screen must stop the work, not count as one failed batch: the old
                    // catch treated cancellation like any error and carried on with the rest of the
                    // README, still writing rows for a page nobody is looking at.
                    if (error is CancellationException) throw error
                    lastError = error
                    failedCount += batch.size
                    return@forEach
                }
            val stored = ArrayList<Triple<String, String, String>>(batch.size)
            batch.forEachIndexed { i, block ->
                val answer = answers.getOrNull(i)?.let(HtmlSegmenter::sanitize)
                if (answer.isNullOrBlank()) {
                    failedCount++
                    return@forEachIndexed
                }
                translations[block.index] = answer
                translatedCount++
                stored.add(Triple(keys[block.index], answer, translator.signature))
            }
            cache.putAll(stored)
            current = HtmlSegmenter.apply(html, blocks, translations, bilingual = bilingual)
            // Only report progress once something was actually translated. Publishing the
            // untouched document after a failed batch made the UI believe a translation existed
            // (translatedHtml != null) and flipped the action to "keep the original" while the
            // README still showed the source text. A batch that produced nothing is a failure to
            // surface, not progress.
            if (translatedCount + cachedCount > 0) {
                onPartial?.invoke(
                    Result(
                        html = current,
                        translated = translatedCount,
                        cached = cachedCount,
                        failed = failedCount,
                        error = lastError,
                    )
                )
            }
        }

        // Bound the cache after a run, not per insertion: trimming mid-document would evict the
        // paragraphs the user is currently reading.
        runCatching { cache.trim() }

        return Result(
                    html = current,
                    translated = translatedCount,
                    cached = cachedCount,
                    failed = failedCount,
                    error = lastError,
                )
    }

    companion object {
        /** Paragraphs per engine request. */
        const val BATCH_SIZE = 20
    }
}
