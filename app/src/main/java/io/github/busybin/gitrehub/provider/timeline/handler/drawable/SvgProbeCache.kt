package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import io.github.busybin.gitrehub.helper.PrefGetter
import java.util.concurrent.ConcurrentHashMap

/**
 * Caches the answer to "is this URL an SVG, and at what CSS size".
 *
 * The probe costs one short network round trip, and READMEs repeat the same handful of badge URLs
 * across screens and re-renders (font-size changes re-run the whole layout), so the result is kept
 * per process. Entries are tiny (two floats and a flag) and bounded: a long session that scrolls
 * through hundreds of repositories must not grow this without limit.
 */
internal object SvgProbeCache {

    data class Probe(val isSvg: Boolean, val size: Pair<Float, Float>?)

    private const val MAX_ENTRIES = 512

    private val cache = ConcurrentHashMap<String, Probe>()

    private val inFlight = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Probe>>()

    fun probe(url: String): Probe {
        cache[url]?.let { return it }
        if (url.startsWith("data:", ignoreCase = true)) {
            return sniffDataUri(url) ?: Probe(isSvg = false, size = null)
        }
        // Only http(s) can be probed over the wire; anything else (file:, content:) has no
        // business being opened here, and treating it as raster at least keeps Coil in charge.
        val scheme = runCatching { java.net.URI.create(url).scheme }.getOrNull()?.lowercase()
        if (scheme != "http" && scheme != "https") return Probe(isSvg = false, size = null)
        // Request coalescing: the same badge URL repeated across a README must cost one probe,
        // not one per occurrence — the result cache above only helps after the first probe lands.
        val future = java.util.concurrent.CompletableFuture<Probe>()
        inFlight.putIfAbsent(url, future)?.let { leader ->
            return runCatching {
                leader.get(DEADLINE_MS + TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrDefault(Probe(isSvg = false, size = null))
        }
        try {
            val result = runCatching { read(url) }.getOrNull()
            // A failed probe (timeout, DNS, TLS) is not the same answer as "this is a raster
            // image". Caching it as one made a SVG badge render as a bitmap for the rest of the
            // process, which is exactly what a first visit on a weak network looks like.
            val answer = if (result == null) {
                Probe(isSvg = false, size = null)
            } else {
                if (cache.size >= MAX_ENTRIES) evictOldest()
                cache[url] = result
                result
            }
            future.complete(answer)
            return answer
        } finally {
            inFlight.remove(url, future)
            if (!future.isDone) future.complete(Probe(isSvg = false, size = null))
        }
    }

    /** Sniffs a `data:` URI's payload prefix for an SVG document, so inline SVGs decode as SVG. */
    private fun sniffDataUri(url: String): Probe? {
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma).lowercase()
        val payload = url.substring(comma + 1)
        val bytes = if (meta.contains(";base64")) {
            runCatching {
                android.util.Base64.decode(payload.take(4096), android.util.Base64.DEFAULT)
            }.getOrNull()
        } else {
            runCatching {
                java.net.URLDecoder.decode(payload.take(4096), "UTF-8").toByteArray(Charsets.UTF_8)
            }.getOrNull()
        } ?: return null
        val text = bytes.decodeToString()
        return if (SvgProbe.isSvgDocument(text)) Probe(true, SvgProbe.svgSize(text)) else Probe(false, null)
    }

    /**
     * Drops the oldest quarter instead of wiping the map. Clearing everything brought back a burst
     * of re-probes (one thread and one request per badge) at the worst possible moment.
     */
    private fun evictOldest() {
        val drop = cache.size / 4
        cache.keys.take(drop).forEach { cache.remove(it) }
    }

    /** Visible for tests: drop everything, so one test cannot pollute the next. */
    fun clear() = cache.clear()

    /**
     * One probe round trip. Returns null for "indeterminate" (non-2xx, deadline, IO error):
     * the caller then treats the URL as raster for THIS render only and caches nothing, so a
     * later render probes again. Only definitive answers are cached: an SVG document (by head
     * bytes or a declared svg content type), or a 2xx answer whose declared raster type or
     * non-SVG head settles it. (Previously a 404's `text/html` type and an `octet-stream` SVG
     * both short-circuited to a permanently cached "raster".)
     */
    private fun read(url: String): Probe? {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        val deadlineNanos = System.nanoTime() + DEADLINE_MS * 1_000_000L
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        // Ask for the SVG source, not a rendered raster. GitHub's camo and shields.io both serve
        // the document as-is to a plain GET.
        connection.setRequestProperty("Accept", "image/svg+xml,image/*;q=0.8,*/*;q=0.5")
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        // Private-repository raw images answer 404 anonymously. Send the session token under
        // exactly the host rule Coil uses (ImageAuthInterceptor) — never to arbitrary hosts.
        val host = runCatching { java.net.URI.create(url).host }.getOrNull()
        if (host in AUTH_HOSTS) {
            PrefGetter.token?.takeIf { it.isNotBlank() }?.let { token ->
                connection.setRequestProperty("Authorization", "token $token")
            }
        }
        connection.instanceFollowRedirects = true
        // Force the header exchange: `contentType` is read from the response, and without
        // connecting first it is null, which would silently disable the short-circuit below.
        connection.connect()
        val code = runCatching { connection.responseCode }.getOrDefault(-1)
        if (code !in 200..299) {
            connection.disconnect()
            return null
        }
        val contentType = connection.contentType?.lowercase().orEmpty()
        // The answer is in the type the server reports. camo URLs carry no extension, so a
        // screenshot used to be downloaded in full — as a String — just to learn that it is a PNG.
        // Deciding here keeps the probe to one header exchange for every declared raster type.
        // `octet-stream` proves nothing either way, so those still go through the head check.
        if (contentType.isNotEmpty() &&
            !contentType.contains("svg") &&
            !contentType.contains("octet-stream")
        ) {
            connection.disconnect()
            return Probe(isSvg = false, size = null)
        }
        // Only the document head matters (the root element and its width/height), so read a short
        // prefix: an SVG badge is ~1 KB, and a mislabelled bitmap must not be buffered whole.
        val headBytes = try {
            connection.inputStream.use { stream ->
                headOf(stream, connection, SvgProbe.PROBE_BYTES, deadlineNanos)
            }
        } catch (_: Exception) {
            connection.disconnect()
            null
        } ?: run {
            connection.disconnect()
            return null
        }
        val head = headBytes.toString(Charsets.UTF_8)
        return when {
            SvgProbe.isSvgDocument(head) -> Probe(isSvg = true, size = SvgProbe.svgSize(head))
            contentType.contains("svg") -> Probe(isSvg = true, size = SvgProbe.svgSize(head))
            else -> Probe(isSvg = false, size = null)
        }
    }

    /**
     * Reads at most [limit] bytes, stopping at end of stream OR at [deadlineNanos]. A server
     * dripping one byte every few seconds previously held one of only four probe threads
     * forever (each individual read stayed under the socket timeout), starving every later
     * probe behind it. Returns null when the deadline ran out.
     */
    private fun headOf(
        stream: java.io.InputStream,
        connection: java.net.HttpURLConnection,
        limit: Int,
        deadlineNanos: Long,
    ): ByteArray? {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 8192))
        val chunk = ByteArray(minOf(limit, 8192))
        var remaining = limit
        while (remaining > 0) {
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) return null
            connection.readTimeout = remainingMs.toInt().coerceIn(1, TIMEOUT_MS)
            val read = stream.read(chunk, 0, minOf(remaining, chunk.size))
            if (read <= 0) break
            out.write(chunk, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }
    private const val TIMEOUT_MS = 8000

    /** Whole-probe deadline (connect + head read), independent of per-read socket timeouts. */
    private const val DEADLINE_MS = 8000L

    /** Hosts that may receive the session token, mirroring ImageAuthInterceptor. */
    private val AUTH_HOSTS = setOf("raw.githubusercontent.com", "user-images.githubusercontent.com")
}
