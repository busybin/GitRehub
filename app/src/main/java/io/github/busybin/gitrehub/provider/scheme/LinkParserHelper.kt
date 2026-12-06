package io.github.busybin.gitrehub.provider.scheme

import android.net.Uri
import io.github.busybin.gitrehub.BuildConfig
import io.github.busybin.gitrehub.helper.PrefGetter
import java.util.Locale

/** Helpers for GitHub Enterprise URLs and for cleaning escaped characters out of links. */
object LinkParserHelper {
    private const val GITHUB_API_HOST = "api.github.com"

    /**
     * Host of the configured Enterprise instance, or null. Callers must compare it as a whole:
     * a substring match would let `api.github.com.evil.test` borrow the Enterprise token.
     */
    @JvmStatic
    fun enterpriseHost(): String? {
        val base = PrefGetter.enterpriseUrl?.trim()?.trimEnd('/') ?: return null
        return runCatching { hostOf(base) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Accepts both a full URL and a bare host (OkHttp's `url.host` is passed in by the interceptor).
     */
    private fun hostOf(value: String): String? {
        val candidate = if (value.contains("://")) value else "https://$value"
        return Uri.parse(candidate).host?.lowercase(Locale.ROOT)?.trimEnd('.')
    }

    /** Exact host equality only — never a substring of the configured Enterprise URL. */
    @JvmStatic
    fun isEnterprise(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { hostOf(url) }.getOrNull() ?: return false
        return host == enterpriseHost()
    }

    /**
     * Hosts allowed to receive a token. Only GitHub's API, the configured Enterprise host, and the
     * build-time REST base (so a mock/smoke build still authenticates) qualify; payload URLs such as
     * gist raw links never do.
     */
    @JvmStatic
    fun isTokenHost(host: String): Boolean {
        val value = runCatching { hostOf(host) }.getOrNull() ?: return false
        val restHost = runCatching { hostOf(BuildConfig.REST_URL) }.getOrNull()
        return value == GITHUB_API_HOST || value == enterpriseHost() || value == restHost
    }

    private val HTML_ESCAPES = mapOf(
        "&quot;" to "\"",
        "&apos;" to "'",
        "&lt;" to "<",
        "&gt;" to ">",
        "&amp;" to "&",
    )

    /** GitHub sometimes puts HTML-escaped query parameters into deep links. */
    @JvmStatic
    fun parseReferenceSymbols(uri: Uri): Uri {
        var text = uri.toString()
        HTML_ESCAPES.forEach { (escaped, plain) -> text = text.replace(escaped, plain) }
        return Uri.parse(text)
    }
}
