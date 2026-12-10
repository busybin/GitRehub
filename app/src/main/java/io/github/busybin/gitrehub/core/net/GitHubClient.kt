package io.github.busybin.gitrehub.core.net

import io.github.busybin.gitrehub.BuildConfig
import io.github.busybin.gitrehub.provider.rest.HttpProvider
import io.github.busybin.gitrehub.provider.rest.interceptors.AuthenticationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

/** One decoded answer plus the headers the callers care about (pagination, scopes). */
data class ApiResponse<T>(
    val value: T,
    val links: PageLinks = PageLinks(),
    /** `X-OAuth-Scopes`, only sent by classic tokens. `null` means "unknown", not "empty". */
    val scopes: Set<String>? = null,
)

/**
 * Status plus body of a call whose answer is not always JSON: the stats endpoints answer `202` with
 * an empty body while GitHub computes them, and the contents endpoint answers an array or an object.
 */
data class RawResponse(val code: Int, val body: String)

/**
 * The single HTTP entry point of the rewritten data layer.
 *
 * No Retrofit: requests are built by hand and decoded with kotlinx.serialization, so there is no
 * runtime generic type to lose to R8 (the 2026-10-20 release crash was exactly that), and every API
 * is an ordinary `suspend fun` on [GitHubApi] with an explicit serializer.
 *
 * Clients come from [HttpProvider], which keeps the shared offline cache and the auth header in
 * place, so new calls behave like the legacy ones until the rest of the app is migrated.
 */
object GitHubClient {

    /** Same base as the legacy stack, so a smoke build can point the whole app at a mock. */
    private val apiRoot = BuildConfig.REST_URL.trimEnd('/')

    /**
     * GraphQL lives next to the API root; on github.com that is `api.github.com/graphql`.
     * An enterprise REST root carries the `/api/v3` prefix, but GraphQL sits beside the API
     * root (`/api/graphql`), not under the REST prefix, so derive it from the origin there.
     */
    private val graphQlUrl: String = run {
        val root = runCatching { java.net.URI(apiRoot) }.getOrNull()
        val path = root?.path?.trimEnd('/') ?: ""
        if (root != null && path.endsWith("/api/v3")) {
            "${root.scheme}://${root.authority}/api/graphql"
        } else {
            "$apiRoot/graphql"
        }
    }

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Status for "the server answered but the payload would not decode". Deliberately distinct
     * from 0 (offline): a write GitHub accepted must not be retried as if it never arrived.
     */
    const val PARSE_ERROR_STATUS = -1

    /** Ceiling for whole-body text reads (JSON answers, README HTML, gist raw files). */
    private const val MAX_TEXT_BYTES = 16L * 1024 * 1024

    /** Authenticated with whatever token the session currently holds (see [HttpProvider]). */
    private val sharedClient: OkHttpClient by lazy { HttpProvider.provideOkHttpClient() }

    /** Same authentication, but never touches the network: reads the offline HTTP cache only. */
    private val cacheOnlyClient: OkHttpClient by lazy {
        HttpProvider.provideCacheOnlyClient(AuthenticationInterceptor())
    }

    /** No disk cache, wide dispatcher: repository zipballs and the parallel blob fallback. */
    private val downloadClient: OkHttpClient by lazy { HttpProvider.provideDownloadClient() }

    /** No auth interceptor at all: absolute payload URLs (gist raw links) must not carry a token. */
    private val plainClient: OkHttpClient by lazy { HttpProvider.providePlainClient() }

    /**
     * Clients keyed by one explicit token. Used to validate a token before it is stored, and by the
     * background pollers, which query every stored account. One client per stored token: building
     * one per request would throw away the connection pool on every 15-second poll.
     */
    private val tokenClients = java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()

    private fun clientFor(token: String?, cacheOnly: Boolean): OkHttpClient = when {
        !token.isNullOrBlank() -> tokenClients.getOrPut(token) {
            HttpProvider.provideOkHttpClient(AuthenticationInterceptor(token))
        }
        cacheOnly -> cacheOnlyClient
        else -> sharedClient
    }

    /** Drops the per-token client (and its live token reference) on sign-out/account removal. */
    fun evictTokenClient(token: String?) {
        if (!token.isNullOrBlank()) tokenClients.remove(token)
    }

    suspend fun <T> get(
        path: String,
        serializer: KSerializer<T>,
        query: Map<String, String> = emptyMap(),
        token: String? = null,
        cacheOnly: Boolean = false,
    ): ApiResponse<T> = withContext(Dispatchers.IO) {
        val url = (apiRoot + path).toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val (body, headers) = execute(Request.Builder().url(url).get().build(), token, cacheOnly)
        ApiResponse(decode(body, serializer), PageLinks.parse(headers["Link"]), scopesOf(headers))
    }

    /**
     * GET an absolute URL taken from a payload (`latest_comment_url` and friends). The path is
     * re-rooted on [apiRoot] so a mock / smoke build stays on the mock host instead of github.com.
     */
    suspend fun <T> getUrl(
        url: String,
        serializer: KSerializer<T>,
        token: String? = null,
    ): ApiResponse<T> =
        withContext(Dispatchers.IO) {
            val path = payloadPath(url)
            val target = (apiRoot + "/" + path).toHttpUrl()
            val (body, headers) = execute(
                Request.Builder().url(target).get().build(),
                token = token,
                cacheOnly = false,
            )
            ApiResponse(decode(body, serializer), PageLinks.parse(headers["Link"]), scopesOf(headers))
        }

    /** For endpoints whose answer body is empty or irrelevant (`204`/`205`): only the status matters. */
    suspend fun sendNoContent(
        method: String,
        path: String,
        body: JsonElement? = null,
        token: String? = null,
    ) =
        withContext(Dispatchers.IO) {
            // OkHttp rejects a null body for PUT/POST/PATCH; an empty one is what GitHub expects
            // for the star/watch endpoints.
            val payload = when {
                method == "DELETE" -> null
                body == null -> ByteArray(0).toRequestBody(null, 0, 0)
                else -> body.toString().toRequestBody(jsonMediaType)
            }
            execute(
                Request.Builder().url(apiRoot + path).method(method, payload).build(),
                token = token,
                cacheOnly = false,
            )
            Unit
        }

    /** Raw text answer (`README` HTML, file contents), for endpoints that do not answer JSON. */
    suspend fun getText(
        path: String,
        accept: String? = null,
        query: Map<String, String> = emptyMap(),
        cacheOnly: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val url = (apiRoot + path).toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val builder = Request.Builder().url(url).get()
        if (accept != null) builder.header("Accept", accept)
        execute(builder.build(), token = null, cacheOnly = cacheOnly).first
    }

    /**
     * Plain text behind an absolute URL on another host (gist raw links). Uses [plainClient]: a
     * `token = null` argument alone is not enough, because the shared client's interceptor would
     * still attach the session token from `PrefGetter`.
     */
    suspend fun getTextAbsolute(url: String): String = withContext(Dispatchers.IO) {
        executeWith(plainClient, Request.Builder().url(url).get().build()).first
    }

    /**
     * Status plus body, for answers that are not always the same shape: `202`/empty for stats,
     * array-or-object for the contents endpoint.
     */
    suspend fun getRaw(
        path: String,
        accept: String? = null,
        query: Map<String, String> = emptyMap(),
        cacheOnly: Boolean = false,
    ): RawResponse = withContext(Dispatchers.IO) {
        val url = (apiRoot + path).toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val builder = Request.Builder().url(url).get()
        if (accept != null) builder.header("Accept", accept)
        val request = builder.build()
        val response = try {
            clientFor(null, cacheOnly).newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
        }
        response.use { r ->
            val text = try {
                r.body?.readTextLimited() ?: ""
            } catch (e: ApiException) {
                // ApiException is an IOException: the too-large (413) failure must keep its
                // status instead of being rewritten to 0/offline by the catch below.
                throw e
            } catch (e: IOException) {
                throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
            }
            if (!r.isSuccessful) throw errorFor(r.code, text, r.headers)
            RawResponse(r.code, text)
        }
    }

    /** Raw text at an absolute API URL taken from a payload (file contents, `blob_url`). */
    suspend fun getTextUrl(url: String, accept: String? = null): String =
        withContext(Dispatchers.IO) {
            val path = payloadPath(url)
            val builder = Request.Builder().url(apiRoot + "/" + path).get()
            if (accept != null) builder.header("Accept", accept)
            execute(builder.build(), token = null, cacheOnly = false).first
        }

    /**
     * Binary answer (Actions run logs are a zip behind a 302). Redirects are followed by OkHttp and
     * the auth header is dropped on the cross-host hop; [maxBytes] guards the phone's memory.
     */
    suspend fun getBytes(path: String, maxBytes: Long): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(apiRoot + path).get().build()
        val response = try {
            clientFor(null, cacheOnly = false).newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
        }
        response.use { r ->
            if (!r.isSuccessful) {
                throw errorFor(r.code, r.body?.let { runCatching { it.readTextLimited(1_000_000) }.getOrDefault("") }.orEmpty(), r.headers)
            }
            val declared = r.body?.contentLength() ?: -1
            if (declared > maxBytes) throw ApiException(413, "Response is too large")
            val stream = r.body?.byteStream() ?: return@use ByteArray(0)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw ApiException(413, "Response is too large")
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    /**
     * Streams a GET into [target] and reports bytes as they arrive. No HTTP cache is involved.
     *
     * [maxBytes] is checked twice: against the declared `Content-Length` (so a huge archive is
     * abandoned before a single byte is read) and while copying, because chunked answers have no
     * declared length. The partial file is deleted on any failure.
     */
    suspend fun download(
        path: String,
        target: File,
        maxBytes: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(apiRoot + path).get().build()
        val call = downloadClient.newCall(request)
        // Cancelling the coroutine must abort the socket, not just ignore its bytes until EOF.
        val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Download cancelled")
                throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
            }
            response.use { r ->
                if (!r.isSuccessful) throw errorFor(r.code, r.body?.let { runCatching { it.readTextLimited(1_000_000) }.getOrDefault("") }.orEmpty(), r.headers)
                val body = r.body ?: throw ApiException(0, "Empty response")
                val declared = body.contentLength()
                if (declared > maxBytes) throw ApiException(413, "Response is too large")
                target.parentFile?.mkdirs()
                var total = 0L
                body.byteStream().use { input ->
                    target.outputStream().buffered(64 * 1024).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) throw ApiException(413, "Response is too large")
                            output.write(buffer, 0, read)
                            onProgress(total, declared)
                        }
                    }
                }
                total
            }
        } catch (t: Throwable) {
            runCatching { target.delete() }
            if (t is CancellationException) throw t
            if (!currentCoroutineContext().isActive) throw CancellationException("Download cancelled")
            throw t
        } finally {
            cancellation?.dispose()
        }
    }

    /** `true` on 2xx, `false` on 404; anything else still throws (used for 204/404 probes). */
    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            execute(Request.Builder().url(apiRoot + path).get().build(), token = null, cacheOnly = false)
            true
        } catch (e: ApiException) {
            if (e.error.status == 404) false else throw e
        }
    }

    suspend fun <T> send(
        method: String,
        path: String,
        body: JsonElement?,
        serializer: KSerializer<T>,
        token: String? = null,
    ): ApiResponse<T> = withContext(Dispatchers.IO) {
        // `DELETE .../assignees` is the one DELETE that carries a body; everything else passes null.
        val payload = if (body == null) null else body.toString().toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(apiRoot + path)
            .method(method, payload)
            .build()
        val (text, headers) = execute(request, token, cacheOnly = false)
        ApiResponse(decode(text, serializer), PageLinks.parse(headers["Link"]), scopesOf(headers))
    }

    /**
     * Runs a GraphQL query and returns its `data` object.
     * GraphQL answers `200` even when it failed, so `errors` is checked here, once.
     */
    suspend fun graphQl(query: String, variables: JsonObject = JsonObject(emptyMap())): JsonObject =
        withContext(Dispatchers.IO) {
            val payload = JsonObject(
                mapOf("query" to JsonPrimitive(query), "variables" to variables)
            ).toString().toRequestBody(jsonMediaType)
            val (body, _) = execute(Request.Builder().url(graphQlUrl).post(payload).build(), null, cacheOnly = false)
            val root = runCatching { json.parseToJsonElement(body).jsonObject }
                .getOrElse { throw ApiException(PARSE_ERROR_STATUS, "Could not read the response: ${it.message}") }
            val errors = root["errors"] as? JsonArray
            if (errors != null && errors.isNotEmpty()) {
                val message = errors.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.content
                    ?: "GraphQL error"
                throw ApiException(422, message)
            }
            root["data"]?.takeIf { it !is JsonNull }?.jsonObject
                ?: throw ApiException(422, "GraphQL: empty response")
        }

    private fun <T> decode(body: String, serializer: KSerializer<T>): T = try {
        json.decodeFromString(serializer, body)
    } catch (t: Throwable) {
        // NOT status 0: the server answered, so this is not "offline". Reporting it as offline
        // made offline queues retry writes GitHub had already accepted (duplicate comments).
        throw ApiException(PARSE_ERROR_STATUS, "Could not read the response: ${t.message}")
    }

    /** Performs the call; throws [ApiException] for anything that is not a 2xx answer. */
    private fun execute(request: Request, token: String?, cacheOnly: Boolean): Pair<String, Headers> =
        executeWith(clientFor(token, cacheOnly), request)

    /** Same as [execute] but with an explicitly selected client (the unauthenticated one). */
    private fun executeWith(client: OkHttpClient, request: Request): Pair<String, Headers> {
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
        }
        response.use { r ->
            // A mid-body disconnect surfaces here, after execute() already succeeded: normalise
            // it to the same offline ApiException so ApiException-only callers (exists probes,
            // 404 checks) see the documented failure shape instead of a raw IOException.
            val text = try {
                r.body?.readTextLimited().orEmpty()
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                throw ApiException(ApiError(0, e.message ?: e.javaClass.simpleName), e)
            }
            if (!r.isSuccessful) throw errorFor(r.code, text, r.headers)
            return text to r.headers
        }
    }

    internal fun scopesOf(headers: Headers): Set<String>? = headers["X-OAuth-Scopes"]?.let { raw ->
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    private fun errorFor(code: Int, body: String, headers: Headers): ApiException {
        val parsed = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val base = parsed?.get("message")?.jsonPrimitive?.content.orEmpty().ifBlank { "HTTP $code" }
        // 422s carry the actionable detail in errors[0].message ("Validation Failed" alone
        // tells the user nothing about which field was rejected); surface it when present.
        val detail = parsed?.get("errors")
            ?.let { runCatching { it.jsonArray }.getOrNull() }
            ?.firstOrNull()
            ?.let { runCatching { it.jsonObject["message"]?.jsonPrimitive?.content }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != base }
        val message = if (detail != null) "$base: $detail" else base
        val remaining = headers["X-RateLimit-Remaining"]?.toIntOrNull()
        val reset = headers["X-RateLimit-Reset"]?.toLongOrNull()
        // Secondary rate limits answer 429 (or 403) with Retry-After while the primary window
        // still has quota left; those are rate limits too, with their own retry moment.
        val retryAfterSeconds = headers["Retry-After"]?.toLongOrNull()?.takeIf { it >= 0 }
        val rateLimited = code == 429 || retryAfterSeconds != null ||
            ((code == 403) && remaining == 0)
        val retryAt = when {
            retryAfterSeconds != null -> System.currentTimeMillis() / 1000 + retryAfterSeconds
            rateLimited -> reset
            else -> null
        }
        val fullMessage = if (retryAfterSeconds != null) {
            "$message (retry after ${retryAfterSeconds}s)"
        } else {
            message
        }
        return ApiException(ApiError(code, fullMessage, rateLimited, retryAt))
    }

    /**
     * Path of an absolute payload URL, re-rootable on [apiRoot]. When the REST root itself has
     * a path prefix (`https://ghe.example.com/api/v3`), payload URLs already contain it, so it
     * is stripped before re-prefixing — otherwise the request goes to `/api/v3/api/v3/…`.
     */
    private fun payloadPath(url: String): String {
        val path = url.trim().substringAfter("://", url).substringAfter('/', "")
        val rootPath = runCatching { java.net.URI.create(apiRoot).path }
            .getOrDefault("")
            .trim('/')
        if (rootPath.isEmpty()) return path
        return when {
            path == rootPath -> ""
            path.startsWith("$rootPath/") -> path.substring(rootPath.length + 1)
            else -> path
        }
    }

    /**
     * Reads the whole body as text with a hard size cap, honouring the declared charset.
     * Throws [ApiException] 413 past [MAX_TEXT_BYTES]; stream IO errors stay [IOException]
     * for the caller to normalise.
     */
    private fun ResponseBody.readTextLimited(maxBytes: Long = MAX_TEXT_BYTES): String {
        val bytes = byteStream().use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw ApiException(413, "Response is too large")
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
        val charset = contentType()?.charset()?.let { mediaCharset ->
            runCatching { Charset.forName(mediaCharset.name()) }.getOrNull()
        } ?: Charsets.UTF_8
        return bytes.decodeToString(charset)
    }
}
