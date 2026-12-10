package io.github.busybin.gitrehub.core.translate

/**
 * A translation engine.
 *
 * Two implementations ship, and the UI never learns which one is in use:
 * - [OpenAiCompatTranslator] — any OpenAI-compatible `/chat/completions` endpoint .
 * - [FoxletTranslator] — the on-device Bergamot engine , no network at all.
 *
 * Keeping one interface is the whole point of the recorded design decision for
 * this feature: supporting a new vendor means letting the user paste a
 * base URL, never adding a class.
 */
interface Translator {

    /**
     * Part of the cache key. Changing the model or the engine version must miss the cache: a
     * different model legitimately produces different text.
     */
    val signature: String

    /** False when this engine cannot run right now (no key configured, missing model, wrong ABI). */
    suspend fun isAvailable(): Boolean

    /** One batch, same order in and out. Throws [TranslationException] with a user-facing message. */
    suspend fun translate(blocks: List<String>, target: String): List<String>

    /** Human-readable name for the settings screen. */
    val displayName: String
}

/** Anything an engine can fail with, carrying a message that can be shown as-is. */
class TranslationException(
    message: String,
    val kind: Kind = Kind.UNKNOWN,
    cause: Throwable? = null,
) : Exception(message, cause) {

    enum class Kind {
        /** No key / no model: the user has to finish setting up, not retry. */
        NOT_CONFIGURED,

        /** The engine is not usable on this device at all (ABI, API level). */
        UNSUPPORTED,

        /** Network, auth, quota: retrying may work. */
        UNAVAILABLE,

        /** The engine answered, but not with something usable. */
        BAD_ANSWER,

        UNKNOWN,
    }
}
