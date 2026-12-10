package io.github.busybin.gitrehub.core.translate

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/**
 * On-device translation through Foxlet (Bergamot + Mozilla models).
 *
 * Why this exists rather than ML Kit: the models ship through Google Play Services, and this app
 * also targets an F-Droid build; requiring GMS would exclude it. Foxlet has no GMS dependency,
 * and the text never leaves the device.
 *
 * Two hard constraints, both enforced here instead of in the build:
 * - **arm64-v8a only** — the SDK ships a single ABI. On other devices this engine reports itself
 *   unavailable and the UI falls back to the OpenAI-compatible engine.
 * - **API 28+** — GitRehub's `minSdk` is 26. Raising it would drop Android 8 devices for a feature
 *   most users will not enable, so the check is runtime: below 28 this engine is unavailable.
 *
 * The AAR is vendored in `app/libs` because it is not on Maven Central yet. The class is only
 * touched after the runtime checks pass, so a non-arm64 build never loads the native library.
 */
class FoxletTranslator(private val context: Context) : Translator {

    override val displayName: String = "On-device (Foxlet)"

    override val signature: String = "foxlet:${MODEL_VERSION}"

    /** One client per process, as the SDK requires; shut down when the last user leaves. */
    private val clientRef = AtomicReference<io.github.yinvoker.foxlet.Foxlet?>(null)
    private val clientMutex = Mutex()

    /**
     * Model preparation is slow (a ~52 MB download on first use) and must not run twice for the
     * same language pair when two screens ask at once.
     */
    private val prepareMutex = Mutex()

    override suspend fun isAvailable(): Boolean = runtimeSupported()

    /** True when this build can run the SDK at all, independent of any model being downloaded. */
    fun runtimeSupported(): Boolean {
        if (Build.VERSION.SDK_INT < MIN_SDK) return false
        return Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
    }

    override suspend fun translate(blocks: List<String>, target: String): List<String> {
        if (blocks.isEmpty()) return emptyList()
        if (!runtimeSupported()) {
            throw TranslationException(
                "On-device translation needs Android 9 or newer on a 64-bit ARM device.",
                TranslationException.Kind.UNSUPPORTED,
            )
        }
        val pair = pairFor(target) ?: throw TranslationException(
            "No on-device model covers this language.",
            TranslationException.Kind.UNSUPPORTED,
        )
        // The shipped models pair FROM English only. Feeding them Chinese/Japanese/Korean
        // text yields garbage that the pipeline would then cache permanently under the
        // text hash, so CJK-dominant blocks are refused — but individually: a mixed-language
        // README still gets its English paragraphs translated, and a refused block comes back
        // blank so the pipeline counts it failed and caches nothing for it.
        val translatable = blocks.indices.filter { !LanguageGuard.isCjkDominant(blocks[it]) }
        if (translatable.isEmpty()) {
            throw TranslationException(
                "On-device translation expects English source text. Switch to the remote engine for this README.",
                TranslationException.Kind.UNSUPPORTED,
            )
        }
        return withContext(Dispatchers.Default) {
            val engine = engine()
            val model = prepare(engine, pair)
            // The SDK translates a batch in one call and keeps order.
            val subset = translatable.map { blocks[it] }
            val answers = engine.translator.translate(
                subset,
                model,
                io.github.yinvoker.foxlet.TextFormat.Plain,
            )
            if (answers.size != subset.size) throw TranslationException(
                "The on-device engine returned ${answers.size} of ${subset.size} paragraphs.",
                TranslationException.Kind.BAD_ANSWER,
            )
            val out = Array(blocks.size) { "" }
            translatable.forEachIndexed { index, blockIndex -> out[blockIndex] = answers[index] }
            out.toList()
        }
    }

    /**
     * Prepares (downloads if needed) the model for [target]. Progress is not surfaced here: the
     * pipeline only starts after the settings screen has prepared the model, and a silent wait is
     * better than a progress bar inside a README.
     */
    suspend fun prepareModel(target: String, onProgress: ((Int) -> Unit)? = null): Boolean {
        if (!runtimeSupported()) return false
        val pair = pairFor(target) ?: return false
        return runCatching {
            withContext(Dispatchers.Default) {
                val engine = engine()
                prepare(engine, pair, onProgress)
                true
            }
        }.getOrDefault(false)
    }

    /** Deletes the on-device models for every supported language; settings "clear cache" calls it. */
    suspend fun deleteModels(): Int = runCatching {
        withContext(Dispatchers.Default) {
            val engine = engine()
            var removed = 0
            supportedTargets().forEach { target ->
                val pair = pairFor(target) ?: return@forEach
                val report = engine.models.deleteAll(pair)
                removed += report.results.count {
                    it.status != io.github.yinvoker.foxlet.DeleteStatus.Failed
                }
            }
            removed
        }
    }.getOrDefault(0)

    /**
     * True when the model for [target] is already on disk and passes the SDK's usability check.
     *
     * This is a **local** question: `findUsable` inspects the model directory and verifies the
     * stored model, it does not reach the network. The settings screen calls it on every visit, so
     * a finished download from an earlier session is recognised instead of offering the button
     * again (which used to re-download the same ~52 MB).
     */
    suspend fun isModelInstalled(target: String): Boolean {
        if (!runtimeSupported()) return false
        val pair = pairFor(target) ?: return false
        return runCatching {
            withContext(Dispatchers.Default) { engine().models.findUsable(pair) != null }
        }.getOrDefault(false)
    }

    /** Installed model size on disk, for the settings screen. */
    suspend fun installedBytes(): Long = runCatching {        withContext(Dispatchers.Default) {
            val engine = engine()
            supportedTargets().sumOf { target ->
                val pair = pairFor(target) ?: return@sumOf 0L
                engine.models.listInstalled(pair).sumOf { it.sizeBytes }
            }
        }
    }.getOrDefault(0L)

    /** Releases the native engines. Called when the app goes to the background for good. */
    suspend fun shutdown() {
        val client = clientRef.getAndSet(null) ?: return
        runCatching {
            withContext(Dispatchers.Default) { client.shutdown() }
        }
    }

    // --- SDK bridge -------------------------------------------------------
    // Everything below is the only place that mentions Foxlet types. It is reached after
    // [runtimeSupported], so non-arm64 or pre-28 devices never load the native library.

    private suspend fun engine(): io.github.yinvoker.foxlet.Foxlet {
        clientRef.get()?.let { return it }
        return clientMutex.withLock {
            clientRef.get()?.let { return@withLock it }
            val created = io.github.yinvoker.foxlet.Foxlet.create(context) {
                models {
                    // Models live beside the app's private data; never on shared storage.
                    directory = java.io.File(context.noBackupFilesDir, "translation-models")
                }
                translation {
                    threading = io.github.yinvoker.foxlet.Threading.Auto(
                        io.github.yinvoker.foxlet.Workload.BATCH,
                    )
                    // Keep the model resident briefly between paragraphs, then let it go.
                    retention = io.github.yinvoker.foxlet.ModelRetention.Idle(60.seconds)
                }
            }
            clientRef.set(created)
            created
        }
    }

    private suspend fun prepare(
        engine: io.github.yinvoker.foxlet.Foxlet,
        pair: io.github.yinvoker.foxlet.LanguagePair,
        onProgress: ((Int) -> Unit)? = null,
    ): io.github.yinvoker.foxlet.LocalModel = prepareMutex.withLock {
        // Already installed and verified: no network at all.
        engine.models.findUsable(pair)?.let { return@withLock it }
        // Downloads need network; bound the wait so a dead network cannot hang a README forever.
        withTimeoutOrNull(PREPARE_TIMEOUT_SECONDS * 1000L) {
            engine.models.prepare(pair) { progress ->
                val total = progress.totalBytes
                if (onProgress != null && total > 0) {
                    onProgress(((progress.downloadedBytes * 100) / total).toInt())
                }
            }
        } ?: throw TranslationException(
            "Downloading the on-device model timed out.",
            TranslationException.Kind.UNAVAILABLE,
        )
    }

    /**
     * Maps our target language code onto a Foxlet pair, using English as the pivot where a direct
     * pair does not exist. Foxlet keeps full tags; `zh` is not auto-mapped to `zh-Hans`.
     */
    private fun pairFor(target: String): io.github.yinvoker.foxlet.LanguagePair? = when (target) {
        // Direct pairs with English exist for these; anything else pivots through English.
        else -> {
            val code = languageCode(target) ?: return null
            if (code == "en") return null
            io.github.yinvoker.foxlet.LanguagePair("en", code)
        }
    }

    private fun languageCode(tag: String): String? = when (tag) {
        "zh-CN", "zh" -> "zh-Hans"
        "zh-TW" -> "zh-Hant"
        else -> tag.takeIf { SUPPORTED_TARGETS.contains(it) }
    }

    private fun supportedTargets(): List<String> = SUPPORTED_TARGETS

    companion object {
        /** Foxlet's own floor; below this the native library refuses to load. */
        private const val MIN_SDK = 28

        /** Part of the cache key: a model update should invalidate old translations. */
        private const val MODEL_VERSION = "0.5.0"

        private const val PREPARE_TIMEOUT_SECONDS = 180L

        /**
         * Target languages the app offers for on-device translation. Kept to what the UI can name
         * in the eight shipped locales, not all 54 Foxlet supports: an untranslated picker label
         * is worse than a shorter list.
         */
        val SUPPORTED_TARGETS = listOf("zh-CN", "zh-TW", "ja", "ko", "es", "fr", "de", "ru", "pt", "ar")
    }
}
