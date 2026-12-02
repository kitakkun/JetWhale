package com.kitakkun.jetwhale.host.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

@Qualifier
annotation class DebuggerSettingsDataStoreQualifier

@Qualifier
annotation class ThemeDataStoreQualifier

@Qualifier
annotation class EnabledPluginsDataStoreQualifier

@Qualifier
annotation class WindowStateDataStoreQualifier

@Qualifier
annotation class AppQaDataStoreQualifier

@ContributesTo(AppScope::class)
interface DataStoreDependencyProvider {
    @DebuggerSettingsDataStoreQualifier
    @Provides
    @SingleIn(AppScope::class)
    fun provideDebuggerSettingsDataStore(
        appDataDirectoryProvider: AppDataDirectoryProvider,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO),
    ) { appDataDirectoryProvider.resolveDataStoreFilePath("debugger_settings.preferences_pb") }

    @ThemeDataStoreQualifier
    @Provides
    @SingleIn(AppScope::class)
    fun provideThemeDataStore(
        appDataDirectoryProvider: AppDataDirectoryProvider,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO),
    ) { appDataDirectoryProvider.resolveDataStoreFilePath("theme.preferences_pb") }

    @EnabledPluginsDataStoreQualifier
    @Provides
    @SingleIn(AppScope::class)
    fun provideEnabledPluginsDataStore(
        appDataDirectoryProvider: AppDataDirectoryProvider,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO),
    ) { appDataDirectoryProvider.resolveDataStoreFilePath("enabled_plugins.preferences_pb") }

    @WindowStateDataStoreQualifier
    @Provides
    @SingleIn(AppScope::class)
    fun provideWindowStateDataStore(
        appDataDirectoryProvider: AppDataDirectoryProvider,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO),
    ) { appDataDirectoryProvider.resolveDataStoreFilePath("window_state.preferences_pb") }

    @AppQaDataStoreQualifier
    @Provides
    @SingleIn(AppScope::class)
    fun provideAppQaDataStore(
        appDataDirectoryProvider: AppDataDirectoryProvider,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO),
    ) { appDataDirectoryProvider.resolveDataStoreFilePath("app_qa.preferences_pb") }
}
