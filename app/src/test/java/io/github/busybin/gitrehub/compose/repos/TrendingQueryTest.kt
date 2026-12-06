package io.github.busybin.gitrehub.compose.repos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Trending now reads `github.com/trending` and parses it, so the two things worth
 * pinning are the URL shape (which parameters may and may not be sent) and the row
 * parser (which must not break the screen when the markup shifts).
 */
class TrendingQueryTest {

    @Test
    fun eachPeriodMapsToThePageSinceParameter() {
        assertEquals("https://github.com/trending?since=daily",
            TrendingViewModel.buildUrl(TrendingPeriod.TODAY, null))
        assertEquals("https://github.com/trending?since=weekly",
            TrendingViewModel.buildUrl(TrendingPeriod.WEEK, null))
        assertEquals("https://github.com/trending?since=monthly",
            TrendingViewModel.buildUrl(TrendingPeriod.MONTH, null))
    }

    @Test
    fun languageBecomesTheLowerCaseLParameter() {
        assertEquals("https://github.com/trending?since=daily&l=python",
            TrendingViewModel.buildUrl(TrendingPeriod.TODAY, "python"))
        // C++ must survive URL encoding as `c%2B%2B`.
        assertTrue(TrendingViewModel.buildUrl(TrendingPeriod.WEEK, "c++").contains("l=c%2B%2B"))
    }

    @Test
    fun spokenLanguageCodeIsNeverSent() {
        // Adding it swaps the whole ranking pool, which was the original bug.
        listOf(null, "python", "rust").forEach { lang ->
            val url = TrendingViewModel.buildUrl(TrendingPeriod.MONTH, lang)
            assertTrue(url, !url.contains("spoken_language_code"))
        }
    }

    @Test
    fun languageChipLabelsAreDisplayNames() {
        assertEquals("C++", TrendingViewModel.labelFor("c++"))
        assertEquals("TypeScript", TrendingViewModel.labelFor("typescript"))
        // Unknown slugs are shown as-is; only known ones get a display name.
        assertEquals("klingon", TrendingViewModel.labelFor("klingon"))
    }

    private fun row(
        fullName: String,
        delta: String? = "743",
        total: String = "339,259",
        language: String? = "Shell",
        description: String? = "Skills for Real Engineers",
    ): String {
        val lang = if (language == null) "" else
            """<span class="repo-language-color"></span>
               <span itemprop="programmingLanguage">$language</span>"""
        val desc = if (description == null) "" else
            """<p class="col-9 color-fg-muted my-1 tmp-pr-4">$description</p>"""
        val deltaHtml = if (delta == null) "" else "$delta stars today"
        return """<article class="Box-row">
            <h2 class="h3 lh-condensed">
              <a data-hydro-click="{&quot;x&quot;:1}" href="/$fullName">$fullName</a>
            </h2>
            $desc
            <div class="f6">
              $lang
              <a href="/$fullName/stargazers"><svg aria-label="star"><path d="M0"/></svg> $total</a>
              $deltaHtml
            </div>
        </article>"""
    }

    @Test
    fun parsesRepoIdentityDeltaAndTotal() {
        val rows = TrendingPageParser.parse(row("mattpocock/skills"))
        assertEquals(1, rows.size)
        val r = rows[0]
        assertEquals("mattpocock/skills", r.repo.fullName)
        assertEquals("skills", r.repo.name)
        assertEquals("mattpocock", r.repo.owner?.login)
        assertEquals(743L, r.delta)
        assertEquals(339259L, r.repo.stargazersCount)
        assertEquals("Shell", r.repo.language)
        assertEquals("Skills for Real Engineers", r.repo.description)
    }

    @Test
    fun toleratesMissingOptionalFields() {
        val rows = TrendingPageParser.parse(row("a/b", delta = null, language = null, description = null))
        assertEquals(1, rows.size)
        assertEquals(0L, rows[0].delta)
        assertNull(rows[0].repo.language)
        assertNull(rows[0].repo.description)
    }

    @Test
    fun skipsRowsWithoutARepoName() {
        val broken = "<article class=\"Box-row\"><p>no heading here</p></article>"
        assertTrue(TrendingPageParser.parse(broken).isEmpty())
    }

    @Test
    fun unescapesHtmlInDescriptions() {
        val rows = TrendingPageParser.parse(row("a/b", description = "Rust &amp; WASM &lt;fast&gt;"))
        assertEquals("Rust & WASM <fast>", rows[0].repo.description)
    }

    @Test
    fun parsedRowsCarryNoApiIdSoTheListKeyMustNotUseIt() {
        // Regression: TrendingScreen keyed its LazyColumn on `repo.id`. The parser never gets an
        // API id, so every row had id 0 and Compose crashed on entering the tab with
        // `Key "0" was already used`. The screen now keys on `nameWithOwner`, which this pins as
        // non-blank and unique across a page.
        val html = listOf("a/one", "b/two", "c/three").joinToString("") { row(it) }
        val rows = TrendingPageParser.parse(html)
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.repo.id == 0L })
        val keys = rows.map { it.repo.nameWithOwner }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { it.contains('/') })
    }

    @Test
    fun givenNameLooksLikeAPath() {
        // `/sponsors/x` style anchors must not be mistaken for a repository.
        val bad = """<article class="Box-row">
            <h2 class="h3 lh-condensed"><a href="/sponsors/elementalsouls">x</a></h2>
        </article>"""
        assertTrue(TrendingPageParser.parse(bad).isEmpty())
    }
}
