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
        private const val RANKS = 3

        /** What [Source.of] gives, for lists looked through only once. */
        fun of(typed: String, page: String?, bookmarks: List<HistoryEntry>, history: List<HistoryEntry>): AddressSuggestions =
            Source(bookmarks, history).of(typed, page)

        /** An address without what doesn't tell two apart: "https://www.example.com/" and "example.com". */
        private fun place(url: String): String = BrowserAddress.display(url.lowercase())

        /** Whether Go would search for [text] instead of opening it. */
        fun isSearch(text: String): Boolean = text.isNotBlank() && !BrowserAddress.isAddress(text)
    }

    /** The places there are, made ready once, as every letter typed looks through all of them. */
    class Source(bookmarks: List<HistoryEntry>, history: List<HistoryEntry>) {
        private class Known(val place: Place, val key: String, val title: String, val url: String)

        private val all = (bookmarks.map { Place(it, bookmark = true) } + history.map { Place(it, bookmark = false) })
            .map { Known(it, place(it.entry.url), it.entry.title.lowercase(), it.entry.url.lowercase()) }
            .distinctBy { it.key }

        /**
         * For [typed], from what is on the phone alone: nothing is sent anywhere until the user picks
         * one or presses Go. The sites whose address begins with it come first, then those with a word
         * that begins with it, then other matches; bookmarks before history. With nothing typed ([typed]
         * blank, or still the open [page]'s own address, as the box holds it when it is tapped) a few of
         * each, the newest first.
         */
        fun of(typed: String, page: String?): AddressSuggestions {
            val text = typed.trim()
            val open = page?.let(::place)
            if (text.isEmpty() || (page != null && (text == page || text == BrowserAddress.display(page)))) {
                val (marked, visited) = all.filter { it.key != open }.map { it.place }.partition { it.bookmark }
                val marks = marked.take(maxOf(MOST / 2, MOST - visited.size))
                return AddressSuggestions(places = marks + visited.take(MOST - marks.size))
            }
            val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
            val start = place(text)
            val ranked = List(RANKS) { ArrayList<Place>() }
            for (known in all) {
                if (known.key == open || !words.all { it in known.title || it in known.url }) continue
                val rank = when {
                    known.key.startsWith(start) -> 0
                    words.all { beginsWord(known.title, it) || beginsWord(known.key, it) } -> 1
                    else -> 2
                }
                // Within each, the order they came in: the newest first.
                ranked[rank] += known.place
                if (ranked[0].size == MOST) break
            }
            return AddressSuggestions(go = Go(text, search = isSearch(text)), places = ranked.flatten().take(MOST))
        }

        private fun beginsWord(text: String, word: String): Boolean {
            var at = text.indexOf(word)
            while (at > 0 && text[at - 1].isLetterOrDigit()) at = text.indexOf(word, at + 1)
            return at >= 0
        }
    }
}
