package com.tailrace.app.ui.browser

/**
 * How often a page is looked through for its videos. Players add them late, and one that plays moves
 * between qualities; but a page read quietly says the same each time, and is then asked less often: its
 * requests, and the script in it, tell of a video by themselves meanwhile.
 */
internal class ScanPace {
    private var last: VideoSources.PageScan? = null
    private var same = 0
    private var fresh = FRESH

    /** Something happened that may bring a video: a new page, its end of loading, one that began to play. */
    fun again() {
        fresh = FRESH
        same = 0
    }

    /** What the page said this time. */
    fun heard(scan: VideoSources.PageScan) {
        // Found again only when the page has new scripts or links, so left out here.
        val now = scan.copy(named = emptyList(), linked = emptyList(), said = emptyList())
        if (now == last && now.shown?.playing != true) same++ else same = 0
        last = now
        if (fresh > 0) fresh--
    }

    /** Until the page is asked again. */
    val waitMs: Long get() = if (fresh > 0) FIRST_MS else if (same < QUIET_AFTER) OFTEN_MS else SELDOM_MS

    private companion object {
        const val QUIET_AFTER = 5

        /** How many times a page that has just come is looked through every [FIRST_MS], as its scripts put it together. */
        const val FRESH = 3
        const val FIRST_MS = 700L
        const val OFTEN_MS = 2_000L
        const val SELDOM_MS = 6_000L
    }
}
