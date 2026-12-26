package com.tailrace.app.ui.navigation

import kotlinx.coroutines.flow.first
import com.tailrace.app.data.settings.SettingsRepository
import kotlinx.coroutines.launch
import com.tailrace.app.domain.model.Download
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModel
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.domain.model.newlyCompleted
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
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
