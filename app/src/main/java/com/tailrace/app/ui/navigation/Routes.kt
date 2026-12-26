package com.tailrace.app.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object DownloadsRoute

@Serializable
data object FilesRoute

@Serializable
data object BrowserRoute

@Serializable
data class DetailsRoute(val id: Long)

@Serializable
data object SettingsRoute

/** One group of Settings: its [com.tailrace.app.ui.settings.SettingsPage]'s name; [sought]: the place of the setting searched for in SearchableSettings, -1 for none. */
@Serializable
data class SettingsPageRoute(val page: String, val sought: Int = -1)

@Serializable
data object StatsRoute

enum class TopLevel { DOWNLOADS, FILES, BROWSER }
