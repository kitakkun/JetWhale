package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.kitakkun.jetwhale.host.sdk.JetWhalePluginStorage
import com.kitakkun.jetwhale.host.sdk.get
import com.kitakkun.jetwhale.host.sdk.getFlow
import com.kitakkun.jetwhale.host.sdk.put
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock

/** Where a saved definition came from, and how it stands against the app's own version. */
internal enum class DefinitionOrigin(val label: String) {
    WRITTEN_HERE("written here"),
    IMPORTED("imported"),
    FROM_APP("sent by the app"),
    CHANGED_HERE("changed here"),
}

/**
 * A saved view or component.
 *
 * @property appVersion The version the app sent last, for a definition the app carries.
 * @property appHasNewerVersion For a definition [DefinitionOrigin.CHANGED_HERE]: the app has sent a
 *   version other than the one the local copy was made from.
 */
@Serializable
internal data class StoredDefinition(
    val id: String,
    val definition: JsonObject,
    val origin: DefinitionOrigin,
    val appVersion: JsonObject?,
    val appHasNewerVersion: Boolean,
    val changedAtEpochMillis: Long,
)

@Serializable
internal data class NamespaceDefinitions(
    val views: List<StoredDefinition>,
    val components: List<StoredDefinition>,
) {
    fun view(id: String): StoredDefinition? = views.firstOrNull { it.id == id }

    fun component(name: String): StoredDefinition? = components.firstOrNull { it.id == name }
}

/** The `$local` values of one view, and of each component instance in it by its JSON Pointer. */
@Serializable
internal data class StoredLocalValues(
    val view: Map<String, JsonElement>,
    val instances: Map<String, Map<String, JsonElement>>,
)

internal enum class DefinitionKind { VIEW, COMPONENT }

/**
 * The definitions and `$local` values saved for one app namespace, in the plugin's storage. Every
 * change is written at once. Reads are Compose snapshot state.
 */
internal class DefinitionStore(
    private val storage: JetWhalePluginStorage,
    private val namespace: String,
    private val clock: Clock,
) {
    var definitions: NamespaceDefinitions by mutableStateOf(NamespaceDefinitions(views = emptyList(), components = emptyList()))
        private set

    private val definitionsKey get() = "definitions/$namespace"

    suspend fun loadDefinitions() = definitionsMutex.withLock {
        val loaded = readStoredDefinitions()
        Snapshot.withMutableSnapshot { definitions = loaded }
    }

    suspend fun loadDefinitionsAsTheyChange() {
        storage.getFlow<NamespaceDefinitions>(definitionsKey).distinctUntilChanged().collect { loadDefinitions() }
    }

    private suspend fun readStoredDefinitions(): NamespaceDefinitions = storage.get<NamespaceDefinitions>(definitionsKey) ?: NamespaceDefinitions(views = emptyList(), components = emptyList())

    /** Saves [definition] as written or imported here. A definition the app carries becomes a local copy that takes precedence. */
    suspend fun saveLocally(kind: DefinitionKind, id: String, definition: JsonObject, imported: Boolean) = updateDefinition(kind, id) { existing ->
        val appVersion = existing?.appVersion
        StoredDefinition(
            id = id,
            definition = definition,
            origin = when {
                appVersion != null && definition == appVersion -> DefinitionOrigin.FROM_APP
                appVersion != null -> DefinitionOrigin.CHANGED_HERE
                imported -> DefinitionOrigin.IMPORTED
                else -> DefinitionOrigin.WRITTEN_HERE
            },
            appVersion = appVersion,
            appHasNewerVersion = existing?.appHasNewerVersion == true && definition != appVersion,
            changedAtEpochMillis = clock.now().toEpochMilliseconds(),
        )
    }

    /**
     * Takes [definition] as the app's version of [id]. It replaces a definition that is the app's
     * own; a local copy keeps precedence and is marked when the app's version differs.
     */
    suspend fun saveFromApp(kind: DefinitionKind, id: String, definition: JsonObject) = updateDefinition(kind, id) { existing ->
        when {
            existing == null || existing.origin == DefinitionOrigin.FROM_APP -> StoredDefinition(
                id = id,
                definition = definition,
                origin = DefinitionOrigin.FROM_APP,
                appVersion = definition,
                appHasNewerVersion = false,
                changedAtEpochMillis = if (existing?.definition == definition) existing.changedAtEpochMillis else clock.now().toEpochMilliseconds(),
            )

            existing.appVersion == definition -> existing

            else -> existing.copy(
                origin = if (existing.definition == definition) DefinitionOrigin.FROM_APP else DefinitionOrigin.CHANGED_HERE,
                appVersion = definition,
                appHasNewerVersion = existing.definition != definition,
            )
        }
    }

    /** Goes back to the app's version of a definition changed here. */
    suspend fun revertToAppVersion(kind: DefinitionKind, id: String) = updateDefinition(kind, id) { existing ->
        val appVersion = existing?.appVersion ?: return@updateDefinition existing
        existing.copy(definition = appVersion, origin = DefinitionOrigin.FROM_APP, appHasNewerVersion = false, changedAtEpochMillis = clock.now().toEpochMilliseconds())
    }

    suspend fun delete(kind: DefinitionKind, id: String) {
        updateDefinition(kind, id) { null }
        if (kind == DefinitionKind.VIEW) storage.remove(localValuesKey(id))
    }

    private fun localValuesKey(viewId: String) = "locals/$namespace/$viewId"

    suspend fun readLocalValues(viewId: String): StoredLocalValues? = storage.get(localValuesKey(viewId))

    suspend fun writeLocalValues(viewId: String, values: StoredLocalValues) {
        storage.put(localValuesKey(viewId), values)
    }

    /** Applies [change] to the definition [id] of [kind] (null when absent) and saves the result; a null result removes it. */
    private suspend fun updateDefinition(kind: DefinitionKind, id: String, change: (StoredDefinition?) -> StoredDefinition?) = definitionsMutex.withLock {
        val current = readStoredDefinitions()
        val list = if (kind == DefinitionKind.VIEW) current.views else current.components
        val existing = list.firstOrNull { it.id == id }
        val changed = change(existing)
        val updatedList = when {
            changed == null -> list.filterNot { it.id == id }
            existing == null -> list + changed
            else -> list.map { if (it.id == id) changed else it }
        }
        val updated = if (kind == DefinitionKind.VIEW) current.copy(views = updatedList) else current.copy(components = updatedList)
        if (updated != current) storage.put(definitionsKey, updated)
        Snapshot.withMutableSnapshot { definitions = updated }
    }

    private companion object {
        // The host gives every session of a plugin the same storage, so the stores of two sessions
        // of one app read and write the same key.
        val definitionsMutex = Mutex()
    }
}
