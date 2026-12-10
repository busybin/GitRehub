package io.github.busybin.gitrehub.provider.rest.interceptors

import io.github.busybin.gitrehub.exception.AuthNullOrBlankException
import io.github.busybin.gitrehub.helper.PrefGetter
import io.github.busybin.gitrehub.provider.scheme.LinkParserHelper
import okhttp3.Interceptor
import okhttp3.Response

/** Adds the token (and a pending 2FA code) to outgoing requests. */
class AuthenticationInterceptor(
    private val token: String? = null,
    private val otp: String? = null,
    private val scraping: Boolean = false,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Payload URLs (gist raw links, redirect targets) are untrusted. A token must never leave
        // the API surface: exact host match only, never a suffix/substring of a configured host.
        if (!LinkParserHelper.isTokenHost(request.url.host)) return chain.proceed(request)
        val enterprise = LinkParserHelper.isEnterprise(request.url.host)
        val authToken = token?.takeIf { it.isNotBlank() }
            ?: if (enterprise) (PrefGetter.enterpriseToken ?: PrefGetter.token) else PrefGetter.token
        // OTP codes are one-time by definition and no current flow stores one; only an
        // explicitly supplied code goes out. Reading a leftover code from MMKV resent it
        // (in plaintext) on every request, forever.
        val otpCode = otp?.takeIf { it.isNotBlank() }

        val builder = chain.request().newBuilder()
        var authorised = false
        authToken?.takeIf { it.isNotBlank() }?.let {
            builder.header("Authorization", if (it.startsWith("Basic")) it else "token $it")
            authorised = true
        }
        otpCode?.takeIf { it.isNotBlank() }?.let {
            builder.addHeader("X-GitHub-OTP", it.trim())
            authorised = true
        }
        if (!authorised && request.url.host == "api.github.com" && request.url.encodedPath == "/user") {
            throw AuthNullOrBlankException()
        }
        if (!scraping) builder.addHeader("User-Agent", "GitRehub")
        return chain.proceed(builder.build())
    }
}
