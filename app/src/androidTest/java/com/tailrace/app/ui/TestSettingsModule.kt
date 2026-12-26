package com.tailrace.app.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.tailrace.app.di.AutoBackupDataStore
import com.tailrace.app.di.ProxyDataStore
import com.tailrace.app.di.SettingsModule
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.io.File
import java.util.UUID
import javax.inject.Singleton

/**
 * Fresh default settings for every test. Hilt builds new singletons per test, and two
 * DataStores on one file in one process is an error, so each test gets its own file.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [SettingsModule::class])
object TestSettingsModule {
    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create {
            File(context.cacheDir, "test-settings/${UUID.randomUUID()}.preferences_pb").also { it.deleteOnExit() }
        }

    @Provides
    @Singleton
    @ProxyDataStore
    fun provideProxyDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create {
            File(context.cacheDir, "test-settings/${UUID.randomUUID()}-proxy.preferences_pb").also { it.deleteOnExit() }
        }

    @Provides
    @Singleton
    @AutoBackupDataStore
    fun provideAutoBackupDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create {
            File(context.cacheDir, "test-settings/${UUID.randomUUID()}-auto-backup.preferences_pb").also { it.deleteOnExit() }
        }
}
