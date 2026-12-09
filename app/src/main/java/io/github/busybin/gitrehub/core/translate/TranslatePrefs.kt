package io.github.busybin.gitrehub.core.translate

import androidx.annotation.StringRes
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.core.auth.KeystoreDeviceKey
import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Base64

/** Which engine translates READMEs. */
enum class TranslateEngine(@StringRes val labelRes: Int) {
    /** On-device Bergamot; no network, no key, needs a model download. */
    ON_DEVICE(R.string.m3_translate_engine_on_device),

    /** Any OpenAI-compatible endpoint the user configures. */
    OPENAI_COMPAT(R.string.m3_translate_engine_openai),

    ;

    companion object {
        /** Name-based, so renaming the enum does not silently reset everyone's setting. */
        fun from(name: String?): TranslateEngine? = entries.firstOrNull { it.name == name }
    }
}

/** When translation happens. */
enum class TranslateTrigger(@StringRes val labelRes: Int) {
    /** Off: the README stays as-is. */
    OFF(R.string.m3_translate_off),

    /** Translate as soon as the README opens. */
    AUTO(R.string.m3_translate_auto),

    /** Only after the user taps the translate action. */
    MANUAL(R.string.m3_translate_manual),
    ;

    companion object {
        fun from(name: String?): TranslateTrigger = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * Translation preferences and the OpenAI-compatible endpoint credentials.
 *
 * The API key is **not** stored in [PrefHelper]: that is a plain MMKV file. It goes through the same
 * AndroidKeyStore envelope the account file uses, so the key at rest is encrypted with a key that
 * never leaves the device. Losing it on a factory reset is acceptable — the user can paste it again,
 * unlike an account token.
 */
object TranslatePrefs {

    private const val KEY_TRIGGER = "m3_translate_trigger"
    private const val KEY_ENGINE = "m3_translate_engine"
    private const val KEY_TARGET = "m3_translate_target"
    private const val KEY_BASE_URL = "m3_translate_base_url"
    private const val KEY_MODEL = "m3_translate_model"
    private const val KEY_SHOW_ORIGINAL = "m3_translate_show_original"

    /** Encrypted blob (base64 of iv|ciphertext). Never the key itself. */
    private const val KEY_API_KEY_BLOB = "m3_translate_api_key_blob"

    /**
     * Default is [TranslateTrigger.MANUAL], not OFF: OFF disables the translate action entirely,
     * which made a freshly installed app look like translation was never offered. MANUAL opens
     * READMEs untouched but leaves the button usable; an explicit OFF is still respected.
     */
    private val _trigger = MutableStateFlow(
        PrefHelper.getString(KEY_TRIGGER)
            ?.let { TranslateTrigger.from(it) }
            ?: TranslateTrigger.MANUAL
    )
    val trigger: StateFlow<TranslateTrigger> = _trigger.asStateFlow()

    private val _engine = MutableStateFlow(
        TranslateEngine.from(PrefHelper.getString(KEY_ENGINE)) ?: defaultEngine()
    )
    val engine: StateFlow<TranslateEngine> = _engine.asStateFlow()

    private val _target = MutableStateFlow(
        PrefHelper.getString(KEY_TARGET) ?: defaultTarget()
    )
    val target: StateFlow<String> = _target.asStateFlow()

    private val _showOriginal = MutableStateFlow(
        PrefHelper.isExist<Boolean>(KEY_SHOW_ORIGINAL) && PrefHelper.getBoolean(KEY_SHOW_ORIGINAL)
    )
    val showOriginal: StateFlow<Boolean> = _showOriginal.asStateFlow()

    fun setTrigger(value: TranslateTrigger) {
        PrefHelper.putAny(KEY_TRIGGER, value.name)
        _trigger.value = value
    }

    fun setEngine(value: TranslateEngine) {
        PrefHelper.putAny(KEY_ENGINE, value.name)
        _engine.value = value
    }

    fun setTarget(value: String) {
        PrefHelper.putAny(KEY_TARGET, value)
        _target.value = value
    }

    /** "Show the original text next to the translation" (bilingual view) — the recommended mode. */
    fun setShowOriginal(value: Boolean) {
        PrefHelper.putAny(KEY_SHOW_ORIGINAL, value)
        _showOriginal.value = value
    }

    fun baseUrl(): String = PrefHelper.getString(KEY_BASE_URL).orEmpty()

    fun setBaseUrl(value: String) {
        PrefHelper.putAny(KEY_BASE_URL, value.trim())
    }

    fun model(): String = PrefHelper.getString(KEY_MODEL).orEmpty()

    fun setModel(value: String) {
        PrefHelper.putAny(KEY_MODEL, value.trim())
    }

    fun hasApiKey(): Boolean = apiKey().isNotBlank()

    /**
     * Decrypted key, or empty. A blob that this device cannot open is treated as "no key".
     *
     * The blob is wrapped with the dedicated `gitrehub.translate` keystore alias. Blobs written
     * before that alias existed were wrapped with the accounts alias, so those are still read
     * (and immediately re-wrapped under the new alias) instead of forcing the user to paste the
     * key again after an update.
     */
    fun apiKey(): String {
        val blob = PrefHelper.getString(KEY_API_KEY_BLOB) ?: return ""
        return runCatching {
            val bytes = Base64.getDecoder().decode(blob)
            val plain = KeystoreDeviceKey.translate.unwrap(bytes)
                ?: KeystoreDeviceKey.accounts.unwrap(bytes)?.also { migrateApiKeyBlob(it) }
                ?: return ""
            String(plain, Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun migrateApiKeyBlob(plain: ByteArray) {
        runCatching {
            val wrapped = KeystoreDeviceKey.translate.wrap(plain) ?: return
            PrefHelper.putAny(KEY_API_KEY_BLOB, Base64.getEncoder().encodeToString(wrapped))
        }
    }

    /**
     * @return false when the keystore wrap failed and nothing was stored. Callers that save
     * per keystroke used to swallow this, so a key that would never survive a restart looked
     * saved. Blank clears and reports success.
     */
    fun setApiKey(value: String): Boolean {
        if (value.isBlank()) {
            PrefHelper.clearKey<String>(KEY_API_KEY_BLOB)
            return true
        }
        return runCatching {
            val wrapped = KeystoreDeviceKey.translate.wrap(value.toByteArray(Charsets.UTF_8))
                ?: return@runCatching false
            PrefHelper.putAny(KEY_API_KEY_BLOB, Base64.getEncoder().encodeToString(wrapped))
            true
        }.getOrDefault(false)
    }

    /** Drops every translation preference; used by "reset settings". */
    fun clearAll() {
        setTrigger(TranslateTrigger.OFF)
        setApiKey("")
        listOf(KEY_ENGINE, KEY_TARGET, KEY_BASE_URL, KEY_MODEL, KEY_SHOW_ORIGINAL).forEach { key ->
            PrefHelper.clearKey<String>(key)
        }
    }

    /**
     * The best engine for this device before the user picks one: on-device when the ABI and API
     * level allow it, otherwise the configurable endpoint.
     */
    private fun defaultEngine(): TranslateEngine =
        if (android.os.Build.VERSION.SDK_INT >= 28 &&
            android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
        ) {
            TranslateEngine.ON_DEVICE
        } else {
            TranslateEngine.OPENAI_COMPAT
        }

    private fun defaultTarget(): String {
        val locale = java.util.Locale.getDefault()
        val tag = "${locale.language}-${locale.country}"
        return when {
            locale.language == "zh" && locale.country == "TW" -> "zh-TW"
            locale.language == "zh" -> "zh-CN"
            FoxletTranslator.SUPPORTED_TARGETS.contains(locale.language) -> locale.language
            else -> "zh-CN"
        }
    }

    /** Targets offered in the settings picker, with the label each language shows. */
    val targets: List<String> = listOf("zh-CN", "zh-TW", "ja", "ko", "de", "fr", "es", "pt", "ru", "ar")

    @StringRes
    fun targetLabel(code: String): Int = when (code) {
        "zh-CN" -> R.string.m3_translate_lang_zh_cn
        "zh-TW" -> R.string.m3_translate_lang_zh_tw
        "ja" -> R.string.m3_translate_lang_ja
        "ko" -> R.string.m3_translate_lang_ko
        "de" -> R.string.m3_translate_lang_de
        "fr" -> R.string.m3_translate_lang_fr
        "es" -> R.string.m3_translate_lang_es
        "pt" -> R.string.m3_translate_lang_pt
        "ru" -> R.string.m3_translate_lang_ru
        "ar" -> R.string.m3_translate_lang_ar
        else -> R.string.m3_translate_lang_zh_cn
    }
}
