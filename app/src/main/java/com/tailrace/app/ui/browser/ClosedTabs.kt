package com.tailrace.app.ui.browser

import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A closed tab, for bringing it back: its address, where it was, and its page while that is kept. */
class ClosedTab internal constructor(
    val url: String,
    val title: String?,
    internal val openerId: Long?,
    internal val index: Int,
    internal val desktop: Boolean,
    internal var page: Bundle?,
    /** It was the one on screen. */
    internal val shown: Boolean,
)

/** The tabs closed, the last one last; in memory only. */
internal class ClosedTabs {
    private val all = ArrayDeque<ClosedTab>()
    private val some = MutableStateFlow(false)

    /** Whether there is one to bring back. */
    val any: StateFlow<Boolean> = some

    /** The one closed last. */
    val last: ClosedTab? get() = all.lastOrNull()

    fun add(tab: ClosedTab) {
        all += tab
        // A page's saved state can be large: only the last few keep theirs, the others load their address.
        if (all.size > WITH_PAGE) all[all.size - 1 - WITH_PAGE].page = null
        some.value = true
    }

    /** Takes [tab] out, to bring it back; false when it isn't here any more. */
    fun take(tab: ClosedTab): Boolean = all.remove(tab).also { some.value = all.isNotEmpty() }

    fun keepLast(count: Int) {
        while (all.size > count) all.removeFirst()
        some.value = all.isNotEmpty()
    }

    fun clear() = keepLast(0)

    companion object {
        const val WITH_PAGE = 10
    }
}
