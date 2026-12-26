package com.tailrace.app.di

import javax.inject.Qualifier

/** Lives as long as the process; for work that must outlive any screen. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** Separate Preferences DataStore for proxy credentials, excluded from Android backups. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ProxyDataStore

/** Automatic backups' own Preferences DataStore: tied to this install, so excluded from Android backups too. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AutoBackupDataStore

/** HTTP client / helpers routed according to Settings → Network → Use for Browser. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class BrowserProxy
