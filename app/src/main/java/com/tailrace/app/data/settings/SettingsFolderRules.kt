package com.tailrace.app.data.settings

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.engine.FolderRules
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Settings → Sort into folders, read when a download's part is first made. */
class SettingsFolderRules @Inject constructor(private val settings: SettingsRepository) : FolderRules {
    override suspend fun subFolder(download: DownloadEntity): String? =
        settings.settings.first().organize.subFolder(download.category, download.url)
}
