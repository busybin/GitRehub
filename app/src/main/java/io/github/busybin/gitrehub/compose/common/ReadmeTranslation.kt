package io.github.busybin.gitrehub.compose.common

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.core.translate.FoxletTranslator
import io.github.busybin.gitrehub.core.translate.OpenAiCompatTranslator
import io.github.busybin.gitrehub.core.translate.TranslateEngine
import io.github.busybin.gitrehub.core.translate.TranslatePrefs
import io.github.busybin.gitrehub.core.translate.TranslationCache
import io.github.busybin.gitrehub.core.translate.TranslationException
import io.github.busybin.gitrehub.core.translate.TranslationPipeline
import io.github.busybin.gitrehub.core.translate.Translator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Minimum gap between two intermediate translated documents handed to the renderer. */
private const val PUBLISH_INTERVAL_MS = 1200L

/**
 * Builds the engine the settings point at.
 *
 * Constructed on demand rather than injected everywhere: the engine choice is a preference that can
 * change while a screen is open, and a stale engine would keep translating with the old model.
 */
object Translators {

    /** One on-device client for the process: the SDK refuses a second one. */
    private var foxlet: FoxletTranslator? = null

    fun current(context: Context): Translator = when (TranslatePrefs.engine.value) {
        TranslateEngine.ON_DEVICE -> foxlet(context)
        TranslateEngine.OPENAI_COMPAT -> OpenAiCompatTranslator(
            OpenAiCompatTranslator.Config(
                baseUrl = TranslatePrefs.baseUrl(),
                apiKey = TranslatePrefs.apiKey(),
                model = TranslatePrefs.model(),
            ),
        )
    }

    fun foxlet(context: Context): FoxletTranslator = synchronized(this) {
        foxlet ?: FoxletTranslator(context.applicationContext).also { foxlet = it }
    }

    fun cache(context: Context): TranslationCache =
        TranslationCache(context.applicationContext)

    fun pipeline(context: Context, useCache: Boolean = true): TranslationPipeline =
        TranslationPipeline(
            context.applicationContext,
            current(context),
            if (useCache) cache(context) else null,
        )
}

/**
 * State of the README translation for one repository screen.
 *
 * Kept as a plain holder instead of inside the screen's ViewModel: the README may be re-rendered
 * (offline pack → network refresh) without re-running a translation that is already in flight.
 */
class ReadmeTranslationState(
    private val scope: CoroutineScope,
    private val context: Context,
    htmlInitial: String,
    /** Private repositories: never sent to a remote engine, never persisted in the plain cache. */
    private val isPrivateRepo: Boolean = false,
) {
    /** The README this state belongs to; updated by [onHtmlChanged] when a refresh swaps it. */
    var html by mutableStateOf(htmlInitial)
        private set
    /** The translated HTML, or null while nothing has come back yet. */
    var translatedHtml by mutableStateOf<String?>(null)
        private set

    /** Blocks translated so far (cache hits included) and the document total, for the progress text. */
    var done by mutableStateOf(0)
        private set
    var total by mutableStateOf(0)
        private set

    var running by mutableStateOf(false)
        private set

    /** User-facing failure of the last run; the original README stays visible. */
    var error by mutableStateOf<Throwable?>(null)
        private set

    /** True once every translatable block has an answer (or the run ended). */
    val finished: Boolean get() = !running && (done > 0 || error != null)

    val hasTranslation: Boolean get() = translatedHtml != null

    private var job: Job? = null

    /**
     * Uptime of the last published intermediate document, see [PUBLISH_INTERVAL_MS]. Written
     * from the pipeline's IO callback and reset on the main thread, hence volatile.
     */
    @Volatile
    private var lastPublish = 0L

    /**
     * The README HTML changed under this state (pull-to-refresh, offline → online swap).
     * The old behaviour kept translating — and forever showing — the FIRST html the screen
     * ever saw: the state captured it in a constructor val, a blank first load made start()
     * a permanent no-op, and after a refresh `translatedHtml ?: detail.readmeHtml` flipped
     * back to the stale translation. New HTML resets everything (the cache still helps).
     */
    fun onHtmlChanged(newHtml: String) {
        if (newHtml == html) return
        cancel()
        html = newHtml
        translatedHtml = null
        done = 0
        total = 0
        error = null
        lastPublish = 0L
    }

    /** Starts translating the current README into the configured language. */
    fun start() {
        if (running || html.isBlank()) return
        val target = TranslatePrefs.target.value
        running = true
        error = null
        job = scope.launch {
            try {
                // On-device translation needs a downloaded model. Without this check the run
                // reached the SDK, failed inside it, and the README simply stayed untranslated —
                // the settings toggle looked like it did nothing.
                if (TranslatePrefs.engine.value == TranslateEngine.ON_DEVICE) {
                    val foxlet = Translators.foxlet(context)
                    if (!foxlet.runtimeSupported()) {
                        throw TranslationException(
                            context.getString(R.string.m3_translate_needs_arm64),
                            TranslationException.Kind.UNSUPPORTED,
                        )
                    }
                    if (!foxlet.isModelInstalled(target)) {
                        throw TranslationException(
                            context.getString(R.string.m3_translate_needs_model),
                            TranslationException.Kind.UNAVAILABLE,
                        )
                    }
                }
                // A private README must never leave the device for a remote endpoint, manual
                // button included (AUTO mode was already gated in the screen; this is the
                // same rule at the engine boundary so no caller can bypass it).
                if (isPrivateRepo && TranslatePrefs.engine.value != TranslateEngine.ON_DEVICE) {
                    throw TranslationException(
                        context.getString(R.string.m3_translate_private_blocked),
                        TranslationException.Kind.UNAVAILABLE,
                    )
                }
                val pipeline = Translators.pipeline(context, useCache = !isPrivateRepo)
                val result = pipeline.translate(
                    html,
                    target,
                    // "Show original next to the translation" is the default; turning it off means
                    // the user only wants the translation.
                    bilingual = TranslatePrefs.showOriginal.value,
                ) { partial ->
                    // A long README is translated in batches, and every batch used to publish a new
                    // document. The renderer re-parses and re-lays out the whole README for each
                    // one (hundreds of milliseconds on a large page), so the page stuttered once
                    // per batch while it filled in. Throttle the intermediate documents: the batch
                    // results keep accumulating in the pipeline, and the next publish carries them.
                    done = partial.translated + partial.cached + partial.skipped
                    total = done + partial.failed
                    // Surface partial failures instead of dropping them: some paragraphs
                    // translated, others kept the source text, and the reader must know.
                    if (partial.error != null) error = partial.error
                    val now = android.os.SystemClock.uptimeMillis()
                    if (partial.hasTranslation &&
                        (translatedHtml == null || now - lastPublish >= PUBLISH_INTERVAL_MS)
                    ) {
                        lastPublish = now
                        translatedHtml = partial.html
                    }
                }
                // The result is the complete document: publish it even if the batch loop ended
                // inside the throttle window, so the last paragraphs are never left out. But
                // only publish when something was actually translated — publishing the
                // untouched original flipped the button to "show original" on total failure.
                if (result.hasTranslation) translatedHtml = result.html
                done = result.translated + result.cached + result.skipped
                total = done + result.failed
                error = result.error ?: if (result.hasTranslation) null else TranslationException(
                    "Translation produced no usable text.",
                    TranslationException.Kind.BAD_ANSWER,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cancelled (page switch, README replaced): not a failure, and writing it into
                // error would surface a bogus "Job was cancelled" on the next document.
                throw e
            } catch (e: Throwable) {
                error = e
            } finally {
                running = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        running = false
    }

    /** Drops the translation and shows the original again (the cache is kept). */
    fun reset() {
        cancel()
        translatedHtml = null
        done = 0
        total = 0
        error = null
    }
}

/**
 * The translate / show-original control next to the README title.
 *
 * Three states, all reachable from here:
 * - nothing translated yet → "Translate" (or a spinner while the first batch runs);
 * - translating → spinner plus a done/total count, tapping cancels nothing but the stop is silent;
 * - translated → "Show original", which drops the translation but keeps the cache, so tapping
 *   translate again returns instantly.
 */
@Composable
fun ReadmeTranslateAction(
    translation: ReadmeTranslationState,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val hasTranslation = translation.translatedHtml != null
    val label = when {
        translation.running && !hasTranslation -> stringResource(R.string.m3_translate_running)
        translation.running -> stringResource(R.string.m3_translate_progress, translation.done, translation.total)
        hasTranslation -> stringResource(R.string.m3_translate_show_original)
        else -> stringResource(R.string.m3_translate)
    }
    TextButton(
        onClick = {
            if (hasTranslation && !translation.running) translation.reset() else translation.start()
        },
        modifier = modifier,
    ) {
        if (translation.running) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        } else {
            Icon(
                imageVector = if (hasTranslation) Icons.Outlined.Translate else Icons.Outlined.Language,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
