package com.tailrace.app.ui.browser

import com.tailrace.app.domain.model.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class AddressSuggestionsTest {
    private fun entry(url: String, title: String) = HistoryEntry(url, title, url.substringAfter("//").substringBefore('/'), Instant.EPOCH)

    private val marks = listOf(entry("https://films.example.com/", "Films"), entry("https://news.example.org/", "The news"))
    private val visited = listOf(
        entry("https://www.films.example.com", "Films, again"),
        entry("https://blog.example.net/films-of-the-year", "Best films of the year"),
        entry("https://example.net/watch?v=1", "A walk"),
    )

    private fun urls(typed: String, page: String? = null) = AddressSuggestions.of(typed, page, marks, visited).places.map { it.entry.url }

    @Test
    fun goSaysWhetherItSearches() {
        fun go(typed: String) = AddressSuggestions.of(typed, null, marks, visited).go
        assertEquals(AddressSuggestions.Go("films", search = true), go(" films "))
        assertEquals(AddressSuggestions.Go("films.example.com", search = false), go("films.example.com"))
        assertEquals(AddressSuggestions.Go("https://a.example/x", search = false), go("https://a.example/x"))
        assertEquals(AddressSuggestions.Go("what is example.com", search = true), go("what is example.com"))
        assertNull(go("  "))
    }

    @Test
    fun placesMatchByTitleOrAddressAndComeOnce() {
        // The bookmark stands for the same page of the history.
        assertEquals(listOf("https://films.example.com/", "https://blog.example.net/films-of-the-year"), urls("films"))
        // The address that begins with it first, a bookmark or not.
        assertEquals(listOf("https://blog.example.net/films-of-the-year"), urls("blog"))
        assertEquals("https://example.net/watch?v=1", urls("example").first())
        assertEquals("every word", listOf("https://blog.example.net/films-of-the-year"), urls("year films"))
        assertEquals(emptyList<String>(), urls("nothing like it"))
    }

    @Test
    fun aWordThatBeginsWithWhatIsTypedComesBeforeOneThatOnlyHasIt() {
        val places = AddressSuggestions.of("art", null, listOf(entry("https://a.example/", "How to start")), listOf(entry("https://b.example/", "Modern art"), entry("https://art.example/", "Pictures"))).places
        assertEquals(listOf("https://art.example/", "https://b.example/", "https://a.example/"), places.map { it.entry.url })
    }

    @Test
    fun beforeAnythingIsTypedAFewOfEachWithoutTheOpenPage() {
        val page = "https://news.example.org/"
        val open = AddressSuggestions.of(page, page, marks, visited)
        assertNull(open.go)
        assertEquals(listOf("https://films.example.com/", "https://blog.example.net/films-of-the-year", "https://example.net/watch?v=1"), open.places.map { it.entry.url })
        assertEquals(open, AddressSuggestions.of("news.example.org", page, marks, visited))
        val many = List(20) { entry("https://m$it.example/", "m") }
        val both = AddressSuggestions.of("", null, many, List(20) { entry("https://v$it.example/", "v") }).places
        assertEquals(List(4) { true } + List(4) { false }, both.map { it.bookmark })
        assertEquals(AddressSuggestions.MOST, AddressSuggestions.of("", null, many, emptyList()).places.size)
    }

    @Test
    fun onlyALinkIsTakenFromTheClipboard() {
        assertEquals("https://a.example/film", linkIn("Look at this: https://a.example/film"))
        assertEquals("https://a.example/film", linkIn("a.example/film"))
        assertNull(linkIn("my secret note"))
        assertNull(linkIn("password123"))
        assertNull(linkIn(null))
    }
}
