package io.github.busybin.gitrehub.compose.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.Translators
import io.github.busybin.gitrehub.compose.common.formatBytes
import io.github.busybin.gitrehub.core.translate.OpenAiCompatTranslator
import io.github.busybin.gitrehub.core.translate.TranslateEngine
import io.github.busybin.gitrehub.core.translate.TranslatePrefs
import io.github.busybin.gitrehub.core.translate.TranslateTrigger
import io.github.busybin.gitrehub.core.translate.TranslationCache
import io.github.busybin.gitrehub.core.translate.Translator
import io.github.busybin.gitrehub.core.translate.FoxletTranslator

/**
 * The "README translation" settings section.
 *
 * Two engines with very different setup costs share one section because the user only cares about
 * "can it translate, into what, and what does it cost me":
 * - on device: a one-time model download, then nothing leaves the phone;
 * - custom service: four fields (URL, model, key, and that is it) for any OpenAI-compatible server.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranslationSettings() {
    val context = LocalContext.current
    // Detached on purpose: the debounced API-key save must survive leaving settings inside
    // the 500ms debounce window (a page-scoped launch was cancelled on exit and the key was
    // silently lost). Reachable afterwards only through the pending job.
    val keySaveScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val scope = rememberCoroutineScope()
    // Resolved through stringResource so a language change recomposes them; reading resources off
    // LocalContext.current would keep the strings of whatever locale the Activity was created with.
    val testOkMessage = stringResource(R.string.m3_translate_test_ok)
    val testFailedTemplate = stringResource(R.string.m3_translate_test_failed)
    val trigger by TranslatePrefs.trigger.collectAsStateWithLifecycle()
    val engine by TranslatePrefs.engine.collectAsStateWithLifecycle()
    val target by TranslatePrefs.target.collectAsStateWithLifecycle()
    val keepOriginal by TranslatePrefs.showOriginal.collectAsStateWithLifecycle()

    // Must be the process-wide client: the Foxlet SDK refuses a second one, and a private
    // instance here made the download button report "model preparation failed" while the README
    // screen (which uses Translators.foxlet) translated fine.
    val foxlet = remember { Translators.foxlet(context.applicationContext) }
    val deviceSupported = remember { foxlet.runtimeSupported() }

    var baseUrl by remember { mutableStateOf(TranslatePrefs.baseUrl()) }
    var model by remember { mutableStateOf(TranslatePrefs.model()) }
    var apiKey by remember { mutableStateOf(TranslatePrefs.apiKey()) }
    var modelProgress by remember { mutableIntStateOf(-1) }
    // Seeded from disk on every visit: `false` here meant the button stayed on screen after a
    // finished download, so the user could start the same ~52 MB transfer again.
    var modelReady by remember { mutableStateOf<Boolean?>(null) }
    var modelBytes by remember { mutableStateOf(0L) }
    var cacheBytes by remember { mutableStateOf(0L) }
    var cacheCount by remember { mutableIntStateOf(0) }
    var testing by remember { mutableStateOf(false) }

    // API-key save state: debounced + off the main thread + failures surface (see field).
    var apiKeyError by remember { mutableStateOf(false) }
    var pendingKeySave by remember { mutableStateOf<Job?>(null) }

    /** Cache stats touch SQLite; keep them off the main thread. */
    suspend fun refreshCache() {
        val cache = TranslationCache(context.applicationContext)
        val (bytes, count) = withContext(Dispatchers.IO) { cache.bytes() to cache.count() }
        cacheBytes = bytes
        cacheCount = count
    }
    LaunchedEffect(Unit) { refreshCache() }

    // "Is the model installed?" is a fact on disk, not a memory of this session. Ask the SDK
    // (findUsable touches no network) whenever the screen opens or the target language changes,
    // otherwise a model downloaded in a previous visit looks uninstalled.
    LaunchedEffect(target, deviceSupported) {
        if (!deviceSupported) {
            modelReady = false
            return@LaunchedEffect
        }
        modelReady = null
        modelReady = foxlet.isModelInstalled(target)
        modelBytes = foxlet.installedBytes()
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                stringResource(R.string.m3_translate_trigger),
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TranslateTrigger.entries.forEach { option ->
                    FilterChip(
                        selected = trigger == option,
                        onClick = { TranslatePrefs.setTrigger(option) },
                        label = { Text(stringResource(option.labelRes)) },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.m3_translate_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.m3_translate_target), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TranslatePrefs.targets.forEach { code ->
                    FilterChip(
                        selected = target == code,
                        onClick = { TranslatePrefs.setTarget(code) },
                        label = { Text(stringResource(TranslatePrefs.targetLabel(code))) },
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.m3_translate_engine), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TranslateEngine.entries.forEach { option ->
                    // On-device is offered only where it can actually run; picking it on an
                    // unsupported device would just fail later.
                    val enabled = option != TranslateEngine.ON_DEVICE || deviceSupported
                    FilterChip(
                        selected = engine == option,
                        enabled = enabled,
                        onClick = { TranslatePrefs.setEngine(option) },
                        label = { Text(stringResource(option.labelRes)) },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.m3_translate_engine_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!deviceSupported) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.m3_translate_device_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            when (engine) {
                TranslateEngine.ON_DEVICE -> {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.m3_translate_device_model),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        when {
                            // null = still reading the disk; showing "download" during that read
                            // is what let a second tap start a duplicate transfer.
                            modelReady == null -> CircularProgressIndicator(
                                Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            // Progress wins over "ready": a re-download (another target language)
                            // must show the transfer even though a previous model is installed.
                            modelProgress >= 0 -> Text(
                                stringResource(R.string.m3_translate_model_downloading, modelProgress),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            modelReady == true -> Text(
                                if (modelBytes > 0) {
                                    stringResource(
                                        R.string.m3_translate_model_ready_size,
                                        formatBytes(modelBytes),
                                    )
                                } else {
                                    stringResource(R.string.m3_translate_model_ready)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            else -> OutlinedButton(
                                enabled = deviceSupported,
                                onClick = {
                                    modelProgress = 0
                                    scope.launch {
                                        val ok = foxlet.prepareModel(target) { pct ->
                                            modelProgress = pct
                                        }
                                        modelProgress = -1
                                        // Re-ask the SDK rather than trusting `ok`: a partially
                                        // written model must not be reported as ready.
                                        modelReady = foxlet.isModelInstalled(target)
                                        modelBytes = foxlet.installedBytes()
                                        if (!ok) {
                                            Toast.makeText(
                                                context,
                                                R.string.m3_translate_model_failed,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                },
                            ) { Text(stringResource(R.string.m3_translate_device_model)) }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.m3_translate_device_model_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                TranslateEngine.OPENAI_COMPAT -> {
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = {
                            baseUrl = it
                            TranslatePrefs.setBaseUrl(it)
                        },
                        label = { Text(stringResource(R.string.m3_translate_base_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.m3_translate_base_url_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = model,
                        onValueChange = {
                            model = it
                            TranslatePrefs.setModel(it)
                        },
                        label = { Text(stringResource(R.string.m3_translate_model_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { value ->
                            apiKey = value
                            // Debounced and off-main: the keystore wrap per keystroke stuttered
                            // typing, and a failed save was completely silent.
                            pendingKeySave?.cancel()
                            pendingKeySave = keySaveScope.launch {
                                delay(500)
                                val ok = withContext(Dispatchers.IO) { TranslatePrefs.setApiKey(value) }
                                apiKeyError = !ok
                            }
                        },
                        label = { Text(stringResource(R.string.m3_translate_api_key)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions.Default,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.m3_translate_api_key_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (apiKeyError) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.m3_translate_key_save_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            testing = true
                            scope.launch {
                                val translator: Translator = OpenAiCompatTranslator(
                                    OpenAiCompatTranslator.Config(
                                        baseUrl = TranslatePrefs.baseUrl(),
                                        apiKey = TranslatePrefs.apiKey(),
                                        model = TranslatePrefs.model(),
                                    ),
                                )
                                val ok = runCatching {
                                    translator.translate(listOf("Hello, world."), target)
                                }
                                testing = false
                                val message = ok.fold(
                                    onSuccess = { testOkMessage },
                                    onFailure = {
                                        testFailedTemplate.format(
                                            it.message ?: it.javaClass.simpleName,
                                        )
                                    },
                                )
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        },
                    ) { Text(stringResource(R.string.m3_translate_test)) }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.m3_translate_show_original),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        stringResource(R.string.m3_translate_show_original_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = keepOriginal,
                    onCheckedChange = { TranslatePrefs.setShowOriginal(it) },
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.m3_translate_cache), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(
                    R.string.m3_translate_cache_desc,
                    formatBytes(cacheBytes),
                    cacheCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                TranslationCache(context.applicationContext).clear()
                            }
                            refreshCache()
                            Toast.makeText(
                                context,
                                R.string.m3_translate_cache_cleared,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                ) { Text(stringResource(R.string.m3_translate_cache_clear)) }
                if (engine == TranslateEngine.ON_DEVICE && deviceSupported) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                foxlet.deleteModels()
                                // Re-read instead of hardcoding false: deleteModels() reports
                                // per-pair results and can legitimately leave one behind.
                                modelReady = foxlet.isModelInstalled(target)
                                modelBytes = foxlet.installedBytes()
                            }
                        },
                    ) { Text(stringResource(R.string.m3_translate_device_model_clear)) }
                }
            }
        }
    }
}
