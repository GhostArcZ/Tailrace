package com.tailrace.app.ui.browser

import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.domain.model.SearchEngine

/** What the address box can lead to, for what is typed in it so far. */
data class AddressSuggestions(
    /** What Go does with it: an address to open, or a search. Null while nothing is typed. */
    val go: Go? = null,
    val places: List<Place> = emptyList(),
) {
    data class Go(val text: String, val search: Boolean)

    /** A bookmark, or a page of the history. */
    data class Place(val entry: HistoryEntry, val bookmark: Boolean)

    companion object {
        /** As many places as are shown. */
        const val MOST = 8

        /**
         * For [typed], from what is on the phone alone: nothing is sent anywhere until the user picks
         * one or presses Go. The sites whose address begins with it come first, then other matches,
         * bookmarks before history. With nothing typed ([typed] blank, or still the open [page]'s
         * own address, as the box holds it when it is tapped) a few of each, the newest first.
         */
        fun of(typed: String, page: String?, bookmarks: List<HistoryEntry>, history: List<HistoryEntry>): AddressSuggestions {
            val text = typed.trim()
            val nothing = text.isEmpty() || (page != null && (text == page || text == BrowserAddress.display(page)))
            val all = (bookmarks.map { Place(it, bookmark = true) } + history.map { Place(it, bookmark = false) })
                .distinctBy { place(it.entry.url) }
                .filter { page == null || place(it.entry.url) != place(page) }
            if (nothing) {
                val (marked, visited) = all.partition { it.bookmark }
                val marks = marked.take(maxOf(MOST / 2, MOST - visited.size))
                return AddressSuggestions(places = marks + visited.take(MOST - marks.size))
            }
            val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
            val start = place(text)
            return AddressSuggestions(
                go = Go(text, search = isSearch(text)),
                // A stable sort: within each kind, the order they came in (the newest first).
                places = all.filter { p -> words.all { p.entry.title.lowercase().contains(it) || p.entry.url.lowercase().contains(it) } }
                    .sortedByDescending { place(it.entry.url).startsWith(start) }
                    .take(MOST),
            )
        }

        /** An address without what doesn't tell two apart: "https://www.example.com/" and "example.com". */
        private fun place(url: String): String = BrowserAddress.display(url.lowercase())

        /** Whether Go would search for [text] instead of opening it. */
        fun isSearch(text: String): Boolean =
            SearchEngine.entries.map { BrowserAddress.resolve(text, it) }.distinct().size > 1
    }
}
