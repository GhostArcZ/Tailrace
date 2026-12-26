package com.tailrace.app.domain.model

import java.time.Instant

/** A page the Browser tab visited, or one that is bookmarked. */
data class HistoryEntry(
    val url: String,
    val title: String,
    val host: String,
    val visitedAt: Instant,
    /** For a bookmark, the folder it is in; null when it is in none. */
    val folder: String? = null,
)
