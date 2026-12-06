package io.github.busybin.gitrehub.provider.timeline.handler.drawable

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

    fun probe(url: String): Probe {
        cache[url]?.let { return it }
        val result = runCatching { read(url) }.getOrNull()
        // A failed probe (timeout, DNS, TLS) is not the same answer as "this is a raster image".
        // Caching it as one made a SVG badge render as a bitmap for the rest of the process, which
        // is exactly what a first visit on a weak network looks like.
        if (result == null) return Probe(isSvg = false, size = null)
        if (cache.size >= MAX_ENTRIES) evictOldest()
        cache[url] = result
        return result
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

    private fun read(url: String): Probe {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        // Ask for the SVG source, not a rendered raster. GitHub's camo and shields.io both serve
        // the document as-is to a plain GET.
        connection.setRequestProperty("Accept", "image/svg+xml,image/*;q=0.8,*/*;q=0.5")
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        connection.instanceFollowRedirects = true
        // Force the header exchange: `contentType` is read from the response, and without
        // connecting first it is null, which would silently disable the short-circuit below.
        connection.connect()
        val contentType = connection.contentType?.lowercase().orEmpty()
        // The answer is in the type the server reports. camo URLs carry no extension, so a
        // screenshot used to be downloaded in full — as a String — just to learn that it is a PNG.
        // Deciding here keeps the probe to one header exchange for every raster image.
        if (contentType.isNotEmpty() && !contentType.contains("svg")) {
            connection.disconnect()
            return Probe(isSvg = false, size = null)
        }
        // Only the document head matters (the root element and its width/height), so read a short
        // prefix: an SVG badge is ~1 KB, and a mislabelled bitmap must not be buffered whole.
        return connection.inputStream.use { stream ->
            // readNBytes is API 33; minSdk is 26, so read a bounded prefix by hand.
            val head = headOf(stream, SvgProbe.PROBE_BYTES).toString(Charsets.UTF_8)
            if (!SvgProbe.isSvgDocument(head)) {
                Probe(isSvg = false, size = null)
            } else {
                Probe(isSvg = true, size = SvgProbe.svgSize(head))
            }
        }
    }

    /** Reads at most [limit] bytes, stopping at end of stream. */
    private fun headOf(stream: java.io.InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 8192))
        val chunk = ByteArray(minOf(limit, 8192))
        var remaining = limit
        while (remaining > 0) {
            val read = stream.read(chunk, 0, minOf(remaining, chunk.size))
            if (read <= 0) break
            out.write(chunk, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private const val TIMEOUT_MS = 8000
}
