package com.kitakkun.jetwhale.host.data.appqa

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.kitakkun.jetwhale.host.data.AppQaDataStoreQualifier
import com.kitakkun.jetwhale.host.model.AppQaPreferencesRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class DefaultAppQaPreferencesRepository(
    @param:AppQaDataStoreQualifier
    private val dataStore: DataStore<Preferences>,
) : AppQaPreferencesRepository {
    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    override val shownInSidebarFlow = dataStore.data
        .map { it[KEY_SHOWN_IN_SIDEBAR] ?: true }
        .stateIn(scope = coroutineScope, started = SharingStarted.Eagerly, initialValue = true)

    override val runsDirectoriesFlow = dataStore.data
        .map { it[KEY_RUNS_DIRECTORIES].orEmpty() }
        .stateIn(scope = coroutineScope, started = SharingStarted.Eagerly, initialValue = emptySet())

    override suspend fun updateShownInSidebar(shown: Boolean) {
        dataStore.edit { it[KEY_SHOWN_IN_SIDEBAR] = shown }
    }

    override suspend fun addRunsDirectory(runsDirectory: String) {
        dataStore.edit { it[KEY_RUNS_DIRECTORIES] = it[KEY_RUNS_DIRECTORIES].orEmpty() + runsDirectory }
    }

    private companion object {
        val KEY_SHOWN_IN_SIDEBAR = booleanPreferencesKey("shown_in_sidebar")
        val KEY_RUNS_DIRECTORIES = stringSetPreferencesKey("runs_directories")
    }
}
