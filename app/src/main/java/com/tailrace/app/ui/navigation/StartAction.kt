package com.tailrace.app.ui.navigation

/**
 * Where the app opens when it is started from outside its own screens: an app shortcut (long-press
 * the icon), the Quick Settings tile or the home-screen widget. Each is an intent action on
 * MainActivity, so every way in shares one route.
 */
enum class StartAction(val action: String) {
    NEW_DOWNLOAD("com.tailrace.app.action.NEW_DOWNLOAD"),
    BROWSER("com.tailrace.app.action.OPEN_BROWSER"),
    DOWNLOADS("com.tailrace.app.action.OPEN_DOWNLOADS"),
    ;

    companion object {
        fun of(action: String?): StartAction? = entries.firstOrNull { it.action == action }
    }
}
