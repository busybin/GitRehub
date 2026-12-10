package io.github.busybin.gitrehub.core.translate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * any OpenAI-compatible `/chat/completions` endpoint.
 *
 * One class for every vendor — Ollama, LM Studio, vLLM, llama.cpp server, Groq, DeepSeek, OpenRouter,
 * SiliconFlow… — because they all speak the same protocol. Adding a provider is a URL change by the
 * user, not a release.
 *
 * Batches are sent as a **JSON array request**: N paragraphs in, N strings out. Sending them one by
 * one costs N round trips (an 80-paragraph README would take minutes) and gives the model less
 * context to keep terminology consistent.
 */
class OpenAiCompatTranslator(
    private val settings: Config,
    private val client: OkHttpClient = defaultClient(),
) : Translator {

    data class Config(
        val baseUrl: String,
        val apiKey: String,
        val model: String,
    )

    override val displayName: String = "OpenAI-compatible"

    override val signature: String
        get() = "openai-compat:v$PROMPT_VERSION:${settings.model}:${settings.baseUrl.trimEnd('/')}"

    override suspend fun isAvailable(): Boolean =
        settings.baseUrl.isNotBlank() && settings.model.isNotBlank()

    override suspend fun translate(blocks: List<String>, target: String): List<String> {
        if (blocks.isEmpty()) return emptyList()
        if (!isAvailable()) {
            throw TranslationException("The translation service is not set up yet.", TranslationException.Kind.NOT_CONFIGURED)
        }
        return withContext(Dispatchers.IO) {
            val answer = call(blocks, target)
            if (answer.size != blocks.size) {
                throw TranslationException(
                    "The service returned ${answer.size} of ${blocks.size} paragraphs.",
                    TranslationException.Kind.BAD_ANSWER,
                )
            }
            answer
        }
    }

    private fun call(blocks: List<String>, target: String): List<String> {
        val payload = buildJsonObject {
            put("model", settings.model)
            // Deterministic output: the same paragraph must not produce different cached text.
            put("temperature", 0.2)
            put("stream", false)
            // Without an explicit ceiling, endpoints with a low default output limit truncate a
            // full batch mid-array and every retry fails identically. 8192 tokens comfortably
            // covers a 6000-character batch in any target language.
            put("max_tokens", 8192)
            put(
                "messages",
                buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", SYSTEM_PROMPT)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userPrompt(blocks, target))
                    })
                },
            )
        }.toString()

        val url = settings.baseUrl.trimEnd('/') + "/chat/completions"
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA))
            .apply {
                if (settings.apiKey.isNotBlank()) {
                    header("Authorization", "Bearer ${settings.apiKey}")
                }
            }
            .build()

        var body = ""
        var attempt = 0
        while (true) {
            try {
                body = client.newCall(request).execute().use { response ->
                // Bounded read: the endpoint is user-configured and could answer with an
                // unbounded body; peekBody caps what enters memory (an answer truncated by
                // the cap simply fails parsing below, like any malformed answer).
                val text = response.peekBody(MAX_RESPONSE_BYTES).string()
                if (!response.isSuccessful) {
                    val detail = errorMessage(text)
                    throw when (response.code) {
                        401, 403 -> TranslationException(
                            "The translation service rejected the key (${response.code}).",
                            TranslationException.Kind.NOT_CONFIGURED,
                        )
                        429 -> TranslationException(
                            "The translation service is rate limiting (429). Try again later.",
                            TranslationException.Kind.UNAVAILABLE,
                        )
                        else -> TranslationException(
                            "Translation failed (${response.code}): $detail",
                            TranslationException.Kind.UNAVAILABLE,
                        )
                    }
                }
                text
                }
                break
            } catch (e: TranslationException) {
                // One retry for transient failures (429/5xx/network): a single hiccup used to
                // fail the whole batch (and, for a full README, leave it untranslated).
                if (e.kind != TranslationException.Kind.UNAVAILABLE || attempt >= 1) throw e
            } catch (e: IOException) {
                if (attempt >= 1) {
                    throw TranslationException(
                        "Could not reach the translation service: ${e.message ?: "network error"}",
                        TranslationException.Kind.UNAVAILABLE,
                        e,
                    )
                }
            }
            attempt++
            Thread.sleep(1_000L * attempt)
        }

        return parseContent(body, blocks.size)
    }

    /**
     * Pulls the assistant message out of a chat-completions answer and decodes the JSON array of
     * translations. Models wrap JSON in fences or prose often enough that both are tolerated.
     */
    internal fun parseContent(body: String, expected: Int): List<String> {
        val content = try {
            Json.parseToJsonElement(body).jsonObject["choices"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject
                ?.get("content")?.jsonPrimitive?.content
        } catch (e: Exception) {
            throw TranslationException(
                "The service answered with something that is not a chat completion.",
                TranslationException.Kind.BAD_ANSWER,
                e,
            )
        } ?: throw TranslationException(
            "The service answered without any content.",
            TranslationException.Kind.BAD_ANSWER,
        )

        val json = extractJsonArray(content)
            ?: throw TranslationException(
                "The service did not answer with a JSON array.",
                TranslationException.Kind.BAD_ANSWER,
            )

        val parsed = try {
            Json.parseToJsonElement(json).jsonArray.map { element ->
                when (element) {
                    is JsonPrimitive -> element.content
                    is JsonObject -> element["text"]?.jsonPrimitive?.content ?: ""
                    is JsonArray -> element.joinToString(" ") { (it as? JsonPrimitive)?.content.orEmpty() }
                    else -> ""
                }
            }
        } catch (e: Exception) {
            throw TranslationException(
                "The service's JSON array could not be read.",
                TranslationException.Kind.BAD_ANSWER,
                e,
            )
        }

        // A model that merges or splits entries is a bad answer, not something to paper over:
        // misaligned text would land in the wrong paragraph.
        if (parsed.size != expected) {
            throw TranslationException(
                "The service returned ${parsed.size} of $expected paragraphs; the answer was discarded.",
                TranslationException.Kind.BAD_ANSWER,
            )
        }
        return parsed
    }

    private fun extractJsonArray(content: String): String? {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return content.substring(start, end + 1)
    }

    private fun errorMessage(body: String): String {
        // Both {error:{message}} and {message} are in the wild.
        return runCatching {
            val root = Json.parseToJsonElement(body).jsonObject
            (root["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.content
                ?: root["message"]?.jsonPrimitive?.content
        }.getOrNull()?.take(200) ?: "no details"
    }

    private fun userPrompt(blocks: List<String>, target: String): String {
        val source = buildJsonArray { blocks.forEach { add(JsonPrimitive(it)) } }
        return buildString {
            append("Translate each string in this JSON array into ")
            append(languageName(target))
            append(". Keep technical terms, product names and code identifiers in English.\n")
            append("Answer with a JSON array of exactly ")
            append(blocks.size)
            append(" strings, in the same order, and nothing else.\n\n")
            append(source)
        }
    }

    companion object {
        /**
         * Cache-key version for the prompt contract: bump whenever [SYSTEM_PROMPT], the
         * temperature or the request shape changes, or stale translations keep hitting the
         * cache under the old key (the Translator contract says engine changes must miss).
         */
        private const val PROMPT_VERSION = 1

        /** Hard cap on the response body read into memory; batch answers are far below this. */
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private const val SYSTEM_PROMPT =
            "You translate documentation paragraphs. You keep Markdown-free plain text, preserve " +
                "numbers, code identifiers, URLs and product names, and never merge or split " +
                "entries. You answer with a JSON array only."

        /**
         * The endpoint may sit behind a slow local model, but a README batch should never hang the
         * UI: 60s is far beyond a healthy answer and still bounded.
         */
        private val SHARED_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        /** Process-wide client: pipelines are built per translation run, pools must not multiply. */
        fun defaultClient(): OkHttpClient = SHARED_CLIENT

        /** Language names for the prompt; the codes come from [TranslatePrefs]. */
        fun languageName(code: String): String = when (code) {
            "zh-CN" -> "Simplified Chinese"
            "zh-TW" -> "Traditional Chinese"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "es" -> "Spanish"
            "fr" -> "French"
            "ar" -> "Arabic"
            "pt" -> "Portuguese"
            "ru" -> "Russian"
            "de" -> "German"
            else -> code
        }
    }
}
