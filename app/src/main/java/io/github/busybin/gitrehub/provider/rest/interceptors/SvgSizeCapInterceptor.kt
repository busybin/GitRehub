package io.github.busybin.gitrehub.provider.rest.interceptors

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException

/**
 * Caps SVG response bodies at [MAX_SVG_BYTES] for the image loader.
 *
 * Coil's SvgDecoder parses the whole document into a DOM-ish tree with no size or complexity
 * limit of its own: a hundred-megabyte (or million-element) "SVG" from an untrusted README
 * would be buffered and parsed there. Over the cap we hand the decoder an empty body, which
 * fails decoding and leaves the placeholder — the same outcome as any other broken image.
 * Only bodies declared as SVG are touched; everything else streams through untouched.
 */
class SvgSizeCapInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        val contentType = body.contentType()
        if (contentType == null || !contentType.toString().contains("svg", ignoreCase = true)) {
            return response
        }
        if (body.contentLength() > MAX_SVG_BYTES) {
            val empty = response.newBuilder()
                .body(ByteArray(0).toResponseBody(contentType))
                .build()
            response.close()
            return empty
        }
        val source = body.source()
        val buffer = Buffer()
        var total = 0L
        var tooBig = false
        try {
            while (!source.exhausted()) {
                total += source.read(buffer, 8192)
                if (total > MAX_SVG_BYTES) {
                    tooBig = true
                    break
                }
            }
        } catch (failure: IOException) {
            response.close()
            throw failure
        }
        source.close()
        return if (tooBig) {
            response.newBuilder()
                .body(ByteArray(0).toResponseBody(contentType))
                .build()
        } else {
            response.newBuilder()
                .body(buffer.readByteArray().toResponseBody(contentType))
                .build()
        }
    }

    private companion object {
        /** Real-world SVG badges/icons are a few KB; 5 MB is generous headroom, not a target. */
        const val MAX_SVG_BYTES = 5L * 1024 * 1024
    }
}
