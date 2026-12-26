package com.tailrace.app.ui.browser

import java.util.Locale

/** The rules of the Browser's tabs, apart from WebViews so they can be tested as plain code. */
internal object TabPolicy {
    /**
     * At most this many tabs keep a WebView. A WebView holds its page's memory, and every one
     * shares a single renderer process the system ends when memory runs short; a tab beyond this
     * keeps its saved page instead and is built again (the page reloaded) when it is shown.
     */
    const val MAX_LIVE_VIEWS = 4

    /** A tab that has a WebView. */
    data class Live(val id: Long, val lastShown: Long, val onScreen: Boolean)

    /**
     * Which of [live] let go of their WebView so that at most [max] keep one: the least recently
     * shown first, never one on a screen (or [keep], the one about to be shown).
     */
    fun toLetGo(live: List<Live>, keep: Long? = null, max: Int = MAX_LIVE_VIEWS): List<Long> {
        val excess = live.size - max
        if (excess <= 0) return emptyList()
        return live.asSequence()
            .filter { !it.onScreen && it.id != keep }
            .sortedBy { it.lastShown }
            .take(excess)
            .map { it.id }
            .toList()
    }

    /** A tab as the rules see it: its id and the tab it was opened from. */
    data class Entry(val id: Long, val openerId: Long?)

    /**
     * Where a new tab goes in [tabs]: right after the tab it was opened from, after the tabs that
     * one opened before it (links opened one after another stay in that order, as in Chrome), or at
     * the end when it was opened from no tab (the start screen) or its opener is gone.
     */
    fun insertAt(tabs: List<Entry>, openerId: Long?): Int {
        val at = tabs.indexOfFirst { it.id == openerId }
        if (openerId == null || at < 0) return tabs.size
        var index = at + 1
        while (index < tabs.size && tabs[index].openerId == openerId) index++
        return index
    }

    /**
     * The tab shown once a tab is closed: the one it was opened from, while that is open (a sign-in
     * window that closes itself goes back to its page, as does Back from a link opened in a new
     * tab); otherwise none, which is the start screen, where the tabs button leads to the rest.
     */
    fun afterClosing(openerId: Long?, remaining: List<Long>): Long? = openerId?.takeIf { it in remaining }

    /** The number on the tabs button: up to two digits fit in its square. */
    fun countLabel(count: Int, locale: Locale = Locale.ROOT): String = if (count > 99) "∞" else "%d".format(locale, count)

    /** The tabs as saved for after process death: their addresses and titles, and which was shown (-1: the start screen). */
    data class Saved(val urls: List<String>, val titles: List<String?>, val current: Int)

    /** Reads back what [Saved] was stored as; anything that doesn't fit together is no tabs. */
    fun restore(urls: List<String>?, titles: List<String>?, current: Int?): Saved {
        if (urls.isNullOrEmpty()) return Saved(emptyList(), emptyList(), -1)
        val names = titles?.takeIf { it.size == urls.size }?.map { it.ifEmpty { null } } ?: urls.map { null }
        val shown = current?.takeIf { it in urls.indices } ?: -1
        return Saved(urls, names, shown)
    }
}
