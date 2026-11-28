package com.lostf1sh.pixelplayeross.presentation.viewmodel

import com.lostf1sh.pixelplayeross.data.model.LibraryTabId
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.utils.SearchRelevance
import com.lostf1sh.pixelplayeross.utils.TextFold
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Pre-folded search index for a sorted list of [T] within a single search session.
 * Each item's searchable fields are folded once on creation; subsequent keystrokes
 * filter and rank directly against the folded strings without calling [TextFold.fold].
 */
internal class PreFoldedLibraryRows<T>(
    val items: List<T>,
    fieldsOf: (T) -> Array<String>,
) {
    private val foldedFields: Array<Array<String>> = Array(items.size) { index ->
        val raw = fieldsOf(items[index])
        Array(raw.size) { f -> TextFold.fold(raw[f]) }
    }

    fun filterAndRank(foldedNeedle: String): List<T> {
        if (foldedNeedle.isEmpty()) return items
        val scored = ArrayList<Pair<T, Int>>()
        for (i in items.indices) {
            val rank = SearchRelevance.rankFoldedFields(foldedFields[i], foldedNeedle)
            if (rank != SearchRelevance.NO_MATCH_FIELDS) {
                scored.add(items[i] to rank)
            }
        }
        // TimSort (sortedBy) is stable, preserving the original tab sort order on rank ties.
        return scored.sortedBy { it.second }.map { it.first }
    }
}

/** Applied queries only. The field debounces edits; queue builders read the same applied query. */
class LibraryTabSearch {
    private val mutableQueries = MutableStateFlow<Map<LibraryTabId, String>>(emptyMap())
    val queries = mutableQueries.asStateFlow()
    fun query(tab: LibraryTabId): String = queries.value[tab].orEmpty()
    fun set(tab: LibraryTabId, query: String) { mutableQueries.update { it + (tab to query) } }
    fun clear() { mutableQueries.value = emptyMap() }
    fun matches(tab: LibraryTabId, vararg text: String): Boolean = matchesQuery(query(tab), *text)
    companion object {
        fun foldQuery(query: String): String = TextFold.fold(query)

        fun songFields(song: Song): Array<String> =
            arrayOf(song.title, song.displayArtist, song.album)

        fun rankFoldedFields(foldedNeedle: String, vararg rawFields: String): Int {
            if (foldedNeedle.isEmpty()) return SearchRelevance.EXACT
            val folded = Array(rawFields.size) { TextFold.fold(rawFields[it]) }
            return SearchRelevance.rankFoldedFields(folded, foldedNeedle)
        }

        fun matchesFolded(foldedNeedle: String, text: String): Boolean =
            foldedNeedle.isEmpty() || rankFoldedFields(foldedNeedle, text) != SearchRelevance.NO_MATCH_FIELDS

        fun matchesFolded(foldedNeedle: String, vararg text: String): Boolean =
            foldedNeedle.isEmpty() || rankFoldedFields(foldedNeedle, *text) != SearchRelevance.NO_MATCH_FIELDS

        fun songMatchesFolded(foldedNeedle: String, song: Song): Boolean =
            foldedNeedle.isEmpty() ||
                rankFoldedFields(foldedNeedle, song.title, song.displayArtist, song.album) != SearchRelevance.NO_MATCH_FIELDS

        fun matchesQuery(query: String, vararg text: String): Boolean =
            matchesFolded(foldQuery(query), *text)

        fun songMatches(query: String, song: Song): Boolean =
            songMatchesFolded(foldQuery(query), song)

        fun <T> filter(rows: List<T>, query: String, text: (T) -> String): List<T> {
            val needle = foldQuery(query)
            if (needle.isEmpty()) return rows
            return filterAndRankFolded(rows, needle) { arrayOf(text(it)) }
        }

        fun <T> filterAndRankFolded(
            rows: List<T>,
            foldedNeedle: String,
            fieldsOf: (T) -> Array<String>,
        ): List<T> {
            if (foldedNeedle.isEmpty()) return rows
            val scored = ArrayList<Pair<T, Int>>()
            for (row in rows) {
                val rank = rankFoldedFields(foldedNeedle, *fieldsOf(row))
                if (rank != SearchRelevance.NO_MATCH_FIELDS) {
                    scored.add(row to rank)
                }
            }
            return scored.sortedBy { it.second }.map { it.first }
        }

        fun filterSongs(rows: List<Song>, query: String): List<Song> {
            val needle = foldQuery(query)
            return filterAndRankFolded(rows, needle, ::songFields)
        }

        /** Static single-shot PagingData with complete terminal LoadStates so UI and differs never stay Loading or mid-page. */
        fun <T : Any> staticPagingData(rows: List<T>): androidx.paging.PagingData<T> =
            androidx.paging.PagingData.from(
                data = rows,
                sourceLoadStates = androidx.paging.LoadStates(
                    refresh = androidx.paging.LoadState.NotLoading(endOfPaginationReached = rows.isEmpty()),
                    prepend = androidx.paging.LoadState.NotLoading(endOfPaginationReached = true),
                    append = androidx.paging.LoadState.NotLoading(endOfPaginationReached = true),
                ),
            )
    }
}
