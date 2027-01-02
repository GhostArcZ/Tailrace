package com.tailrace.app.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.newlyCompleted
import com.tailrace.app.engine.android.PrivateBrowsing
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@HiltViewModel
class AppViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val privateBrowsing: PrivateBrowsing,
) : ViewModel() {
    /**
     * A download sheet asks with [session] now (null: none does, or not as the Browser): a private one's
     * cookies stay until it is done. Those for [link] are taken down at once: its tab may be about to close.
     */
    fun sheetAsksWith(session: BrowserSession?, link: String? = null) {
        val private = session?.privateSession
        privateBrowsing.inSheet.value = private
        if (private != null) runCatching { link?.toHttpUrlOrNull()?.let { privateBrowsing.cookieHeader(it, private) } }
    }

    /** Settings → Open the file, read when a download finishes. */
    suspend fun openWhenDone(): Boolean = settings.settings.first().openWhenDone

    /** Settings → Start shared links right away. */
    suspend fun startSharedLinks(): Boolean = settings.settings.first().startSharedLinks

    /**
     * Downloads finishing while this is collected. Cold on purpose: the app collects it only
     * while visible, and each collection starts a fresh baseline, so coming back to the app
     * doesn't buzz for downloads that finished in the background.
     */
    val completions: Flow<Long> = repository.downloads.newlyCompleted()

    fun download(id: Long): Flow<Download?> = repository.download(id)

    /** How many downloads are running now. */
    val running: Flow<Int> = repository.downloads.map { all -> all.count { it.status.isTransferring } }.distinctUntilChanged()

    fun cancel(id: Long) {
        viewModelScope.launch { repository.cancel(id) }
    }
}
