package io.github.busybin.gitrehub.compose.common

import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A search the user pinned: the query plus the tab it was run on (`SearchScope.name`). */
@Serializable
data class SavedSearch(val query: String, val scope: String)

/**
 * Saved searches and favourite repositories.
 *
 * Both are local-only (no API exists for either): a search is just a query string, and a favourite
 * is a `owner/repo` name fetched on demand, so it works for repositories the list never loaded.
 */
object SavedPrefs {

    private const val KEY_SEARCHES = "m3_saved_searches"
    private const val KEY_FAVORITES = "m3_favorite_repos"
    private const val MAX_SEARCHES = 20
    private const val MAX_FAVORITES = 500
    private val json = Json { ignoreUnknownKeys = true }

    private val _searches = MutableStateFlow(readSearches())
    val searches: StateFlow<List<SavedSearch>> = _searches.asStateFlow()

    private val _favorites = MutableStateFlow(PrefHelper.getStringSet(KEY_FAVORITES))
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    fun saveSearch(query: String, scope: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val next = listOf(SavedSearch(clean, scope)) +
            _searches.value.filterNot { it.query == clean && it.scope == scope }
        writeSearches(next.take(MAX_SEARCHES))
    }

    fun isSaved(query: String, scope: String): Boolean =
        _searches.value.any { it.query == query.trim() && it.scope == scope }

    fun removeSearch(search: SavedSearch) {
        writeSearches(_searches.value.filterNot { it == search })
    }

    fun toggleFavorite(fullName: String) {
        val clean = fullName.trim()
        if (clean.isEmpty()) return
        val next = _favorites.value.toMutableSet()
        if (!next.add(clean)) next.remove(clean)
        PrefHelper.putStringSet(KEY_FAVORITES, next)
        _favorites.value = next
    }

    fun isFavorite(fullName: String): Boolean = fullName in _favorites.value

    /** Replace both lists at once (settings import). */
    fun replaceAll(searches: List<SavedSearch>, favorites: Set<String>) {
        // Sanitise like saveSearch does: a poisoned backup with duplicate (query, scope) rows
        // used to persist verbatim and crash the search screen's LazyRow keys on every open.
        writeSearches(sanitize(searches))
        // Same bar for favorites: trim, drop blanks, cap — a poisoned backup must not seed
        // unbounded junk that every later favorites read then drags into memory.
        val cleanFavorites = favorites.map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_FAVORITES).toSet()
        PrefHelper.putStringSet(KEY_FAVORITES, cleanFavorites)
        _favorites.value = cleanFavorites
    }

    private fun writeSearches(value: List<SavedSearch>) {
        PrefHelper.putAny(KEY_SEARCHES, json.encodeToString(value))
        _searches.value = value
    }

    /** Trims, drops blanks and duplicates (first wins), caps the list — the saveSearch invariants. */
    private fun sanitize(value: List<SavedSearch>): List<SavedSearch> =
        value.map { SavedSearch(it.query.trim(), it.scope) }
            .filter { it.query.isNotEmpty() }
            .distinctBy { it.query to it.scope }
            .take(MAX_SEARCHES)

    private fun readSearches(): List<SavedSearch> {
        val raw = PrefHelper.getString(KEY_SEARCHES) ?: return emptyList()
        runCatching { json.decodeFromString<List<SavedSearch>>(raw) }.getOrNull()?.let { return sanitize(it) }
        // Legacy tab-separated rows from before the JSON format.
        return sanitize(raw.lineSequence().mapNotNull { line ->
            val at = line.indexOf('\t')
            if (at <= 0) null else SavedSearch(line.substring(at + 1), line.take(at))
        }.toList())
    }
}
