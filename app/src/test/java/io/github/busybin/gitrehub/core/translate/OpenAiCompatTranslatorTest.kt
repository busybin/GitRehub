package io.github.busybin.gitrehub.core.translate

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The OpenAI-compatible engine against a real HTTP server: this is the contract that decides
 * whether a user's Ollama / DeepSeek / OpenRouter endpoint works.
 *
 * Covers the three things that silently break in the wild: the request shape (model + messages),
 * the JSON-array batching, and the ways providers wrap their answers (fences, prose, `{"text":…}`).
 */
class OpenAiCompatTranslatorTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun engine() = OpenAiCompatTranslator(
        OpenAiCompatTranslator.Config(
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            apiKey = "test-key",
            model = "test-model",
        ),
    )

    private fun chatAnswer(content: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"choices":[{"message":{"role":"assistant","content":${jsonString(content)}}}]}""",
        )

    private fun jsonString(value: String): String =
        buildString {
            append('"')
            value.forEach { c ->
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(c)
                }
            }
            append('"')
        }

    @Test
    fun sendsModelAndBatchInOneRequest() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(chatAnswer("""["你好","世界"]"""))
        val out = engine().translate(listOf("Hello", "World"), "zh-CN")
        assertEquals(listOf("你好", "世界"), out)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue("model must be sent", body.contains("\"model\":\"test-model\""))
        assertTrue("both paragraphs in one request", body.contains("Hello") && body.contains("World"))
        assertTrue("asks for a JSON array", body.contains("JSON array"))
    }

    @Test
    fun toleratesMarkdownFencesAroundTheArray() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(chatAnswer("```json\n[\"甲\"]\n```"))
        assertEquals(listOf("甲"), engine().translate(listOf("One"), "zh-CN"))
    }

    @Test
    fun toleratesProseBeforeTheArray() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(chatAnswer("Here is the translation:\n[\"乙\"]"))
        assertEquals(listOf("乙"), engine().translate(listOf("One"), "zh-CN"))
    }

    @Test
    fun acceptsObjectsWithTextField() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(chatAnswer("""[{"text":"丙"}]"""))
        assertEquals(listOf("丙"), engine().translate(listOf("One"), "zh-CN"))
    }

    @Test(expected = TranslationException::class)
    fun wrongCountIsARejectionNotAMisalignment(): Unit = kotlinx.coroutines.runBlocking {
        // Two paragraphs in, one out: writing it anywhere would put text in the wrong paragraph.
        server.enqueue(chatAnswer("""["只有一句"]"""))
        engine().translate(listOf("One", "Two"), "zh-CN")
    }

    @Test
    fun unauthorizedIsReportedAsNotConfigured() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"error":{"message":"invalid api key"}}"""),
        )
        val error = runCatching { engine().translate(listOf("One"), "zh-CN") }.exceptionOrNull()
        assertTrue(error is TranslationException)
        assertEquals(
            TranslationException.Kind.NOT_CONFIGURED,
            (error as TranslationException).kind,
        )
    }

    @Test
    fun rateLimitIsRetryable() = kotlinx.coroutines.runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(429).setBody("slow down"))
        val error = runCatching { engine().translate(listOf("One"), "zh-CN") }.exceptionOrNull()
        assertEquals(
            TranslationException.Kind.UNAVAILABLE,
            (error as TranslationException).kind,
        )
    }

    @Test
    fun missingConfigurationIsReportedBeforeAnyRequest() = kotlinx.coroutines.runBlocking<Unit> {
        val engine = OpenAiCompatTranslator(
            OpenAiCompatTranslator.Config(baseUrl = "", apiKey = "", model = ""),
        )
        assertTrue(!engine.isAvailable())
        val error = runCatching { engine.translate(listOf("One"), "zh-CN") }.exceptionOrNull()
        assertEquals(
            TranslationException.Kind.NOT_CONFIGURED,
            (error as TranslationException).kind,
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun signatureChangesWithModelSoCacheIsNotShared() {
        val a = OpenAiCompatTranslator.Config("https://x/v1", "k", "model-a")
        val b = OpenAiCompatTranslator.Config("https://x/v1", "k", "model-b")
        assertTrue(OpenAiCompatTranslator(a).signature != OpenAiCompatTranslator(b).signature)
    }
}
