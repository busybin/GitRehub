package io.github.busybin.gitrehub.compose.repos

import androidx.annotation.StringRes
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.PageResult
import io.github.busybin.gitrehub.compose.common.PagedViewModel
import io.github.busybin.gitrehub.core.model.Repo
import io.github.busybin.gitrehub.core.net.GitHubClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Trending time window, mapped to the page's `since` parameter. */
enum class TrendingPeriod(@StringRes val labelRes: Int) {
    TODAY(R.string.m3_trending_today),
    WEEK(R.string.m3_trending_week),
    MONTH(R.string.m3_trending_month),
}

/**
 * Trending repos, read from `github.com/trending`.
 *
 * There is no trending API, and the previous search-based approximation (`created:>date`
 * + `sort=stars`) measured *creation* time rather than *rise* time, so a repo that blew up
 * today but was created last week could never show up. The page itself carries the real
 * per-window delta, so it is parsed instead — see [TrendingPageParser].
 *
 * Consequences visible to the UI: the page offers 10 / 14 / 18 rows and has no real
 * pagination, so [hasMore] is always false. Changing the period or language refetches.
 */
class TrendingViewModel : PagedViewModel<Repo>() {
    override fun itemKey(item: Repo): Any? = item.fullName.ifBlank { null }

    /** `null` = every language; otherwise a page slug from [LANGUAGES]. */
    private val _language = MutableStateFlow<String?>(null)
    val language: StateFlow<String?> = _language.asStateFlow()

    /**
     * Window delta per repo, from the page's own "+N stars today" figure.
     *
     * A StateFlow, not a plain `var`: the screen reads it during composition, and a plain field
     * would be updated after the list was already built, leaving the deltas invisible until some
     * unrelated state happened to change.
     */
    private val _lastDeltas = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lastDeltas: StateFlow<Map<String, Long>> = _lastDeltas.asStateFlow()

    private val _period = MutableStateFlow(TrendingPeriod.WEEK)
    val period: StateFlow<TrendingPeriod> = _period.asStateFlow()

    fun setPeriod(period: TrendingPeriod) {
        if (_period.value == period) return
        _period.value = period
        refresh()
    }

    fun setLanguage(language: String?) {
        if (_language.value == language) return
        _language.value = language
        refresh()
    }

    override suspend fun fetch(page: Int): PageResult<Repo> {
        // The trending page has no real pagination (`page=N` returns the first page again),
        // so only page 1 is ever requested and there is never a "load more".
        if (page > 1) return PageResult(emptyList(), hasMore = false)
        val url = buildUrl(_period.value, _language.value)
        val html = GitHubClient.getTextAbsolute(url)
        val rows = TrendingPageParser.parse(html)
        if (rows.isEmpty()) {
            throw IllegalStateException(
                "Trending page returned no parsable rows (markup may have changed)"
            )
        }
        _lastDeltas.value = rows.associate { it.repo.fullName to it.delta }
        return PageResult(rows.map { it.repo }, hasMore = false)
    }

    companion object {
        /**
         * Language filter values as the trending page expects them in `l=`: lowercase,
         * hyphenated slugs. Display names are derived from [labelFor].
         */
        val LANGUAGES = listOf(
            "kotlin", "java", "python", "javascript", "typescript", "go", "rust",
            "c++", "c#", "swift", "dart", "ruby", "php", "shell",
        )

        private val DISPLAY = mapOf(
            "kotlin" to "Kotlin", "java" to "Java", "python" to "Python",
            "javascript" to "JavaScript", "typescript" to "TypeScript", "go" to "Go",
            "rust" to "Rust", "c++" to "C++", "c#" to "C#", "swift" to "Swift",
            "dart" to "Dart", "ruby" to "Ruby", "php" to "PHP", "shell" to "Shell",
        )

        /** Chip text for a slug; unknown slugs are shown as given rather than lowercased. */
        fun labelFor(slug: String): String = DISPLAY[slug] ?: slug

        /**
         * Percent-encodes the characters that actually appear in our slugs (`+`, `#`).
         * Hand-rolled instead of `Uri.encode` because that class is unavailable in JVM
         * unit tests, and this screen's tests are the ones guarding the URL shape.
         */
        fun encodeSlug(slug: String): String = slug
            .replace("+", "%2B")
            .replace("#", "%23")

        /**
         * Builds the trending URL. `spoken_language_code` is never sent: adding it swaps the
         * whole ranking pool (the default 10 rows and the 24 it returns share one entry).
         */
        fun buildUrl(period: TrendingPeriod, language: String?): String {
            val since = when (period) {
                TrendingPeriod.TODAY -> "daily"
                TrendingPeriod.WEEK -> "weekly"
                TrendingPeriod.MONTH -> "monthly"
            }
            val base = "https://github.com/trending?since=$since"
            return if (language.isNullOrBlank()) base
            else base + "&l=" + encodeSlug(language)
        }

    }
}
