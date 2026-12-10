package io.github.busybin.gitrehub.compose.repos

import io.github.busybin.gitrehub.core.model.Repo
import io.github.busybin.gitrehub.core.model.User

/**
 * Parses `github.com/trending` HTML into [Repo] rows plus the real per-window star delta.
 *
 * Why scrape instead of search
 * ----------------------------
 * GitHub has no trending API. The previous approach approximated it with
 * `q=created:>N days stars:>3&sort=stars`, which filters by *creation* date: a repo
 * created three days ago that explodes today can never appear, and "today" fills up
 * with brand-new repos whose totals are still small. The trending page carries the
 * actual `+N stars today` figure, so it is the only honest source.
 *
 * Deliberately dependency-free: the app has no Jsoup, and adding a parser for one
 * screen is not worth it. The markup is stable enough for targeted regexes, and a
 * row that fails to parse is skipped rather than breaking the whole page.
 *
 * Verified 2026-12-04: 10 / 14 / 18 rows for daily / weekly / monthly, `page=2`
 * returns the same first page (no pagination), `l=<lang>` does filter, and
 * `spoken_language_code` swaps the whole ranking pool so it must never be sent.
 */
object TrendingPageParser {

    private const val ROW_MARK = "<article class=\"Box-row\""
    private val REPO_H2 = Regex("""<h2 class="h3 lh-condensed">(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)
    private val REPO_HREF = Regex("""href="/([^"/]+/[^"/]+)"""")
    private val DESC = Regex("""<p class="col-9[^"]*"\s*>\s*(.*?)\s*</p>""", RegexOption.DOT_MATCHES_ALL)
    private val LANG = Regex("""itemprop="programmingLanguage">([^<]+)<""")
    private val DELTA = Regex("""([\d,]+)\s+stars?\s+(today|this week|this month)""")
    private val TOTAL = Regex("""/stargazers"[^>]*>(?:\s*<svg.*?</svg>)?\s*([\d,]+)""",
        RegexOption.DOT_MATCHES_ALL)
    private val TAG = Regex("<[^>]+>")
    private val WHITESPACE_RUN = Regex("\\s+")

    /** One parsed row: the repo plus the window-specific delta the page reported. */
    data class Row(val repo: Repo, val delta: Long)

    fun parse(html: String): List<Row> {
        val chunks = html.split(ROW_MARK).drop(1)
        val out = ArrayList<Row>(chunks.size)
        for (chunk in chunks) {
            val row = parseRow(chunk) ?: continue
            out.add(row)
        }
        return out
    }

    private fun parseRow(chunk: String): Row? {
        val h2 = REPO_H2.find(chunk)?.groupValues?.get(1) ?: return null
        val fullName = REPO_HREF.find(h2)?.groupValues?.get(1)?.trim() ?: return null
        // Strict owner/name shape: `/sponsors/x`, `/login?...` and similar anchors in the same
        // heading must not be mistaken for a repository.
        val parts = fullName.split('/')
        if (parts.size != 2) return null
        if (parts.any { it.isBlank() || it == "sponsors" || it == "login" || it == "orgs" }) return null

        val owner = fullName.substringBefore('/')
        val name = fullName.substringAfter('/')
        val description = DESC.find(chunk)?.groupValues?.get(1)
            ?.let { unescape(TAG.replace(it, "")) }
            ?.trim()
            ?.replace(WHITESPACE_RUN, " ")
            ?.takeIf { it.isNotEmpty() }
        val language = LANG.find(chunk)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        val delta = DELTA.find(chunk)?.groupValues?.get(1)
            ?.replace(",", "")?.toLongOrNull() ?: 0L
        val total = TOTAL.find(chunk)?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull() ?: 0L

        val repo = Repo(
            name = name,
            fullName = fullName,
            description = description,
            htmlUrl = "https://github.com/$fullName",
            url = "https://api.github.com/repos/$fullName",
            language = language,
            stargazersCount = total,
            owner = User(login = owner, htmlUrl = "https://github.com/$owner"),
        )
        return Row(repo, delta)
    }

    private fun unescape(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
}
