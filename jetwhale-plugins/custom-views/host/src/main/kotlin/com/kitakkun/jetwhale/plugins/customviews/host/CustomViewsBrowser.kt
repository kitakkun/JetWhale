package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.kitakkun.jetwhale.host.sdk.JetWhalePluginStorage
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicEvent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Clock

/** What the plugin screen shows on its right side. */
internal sealed interface Selection {
    data class View(val id: String) : Selection

    data class Component(val name: String) : Selection
}

/** The answer to saving a definition: what was saved, and every problem the check found. */
internal data class SaveResult(val saved: Boolean, val check: CheckResult)

/** The answer to importing a bundle: what it replaced, or why nothing was imported. */
internal data class ImportResult(
    val imported: Boolean,
    val replaced: List<String>,
    val added: List<String>,
    val checkResults: Map<String, CheckResult>,
    val refusal: String?,
)

/**
 * The app's views for one session: its catalog, the definitions saved for its namespace, the
 * payloads kept for its event topics, and the views open in it. The plugin screen and the MCP
 * commands both work through it.
 */
internal class CustomViewsBrowser(
    private val client: TopicClient,
    private val storage: JetWhalePluginStorage,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    val keptTopics = KeptTopics(maxPayloadChars = MAX_PAYLOAD_CHARS, maxTopics = MAX_KEPT_TOPICS, maxTotalChars = MAX_KEPT_CHARS)
    private val runtimes = mutableMapOf<String, ViewRuntime>()
    private var lastAppBundle: JsonObject? = null

    var catalog: TopicCatalog? by mutableStateOf(null)
        private set

    var store: DefinitionStore? by mutableStateOf(null)
        private set

    var selection: Selection? by mutableStateOf(null)
        private set

    /** Why the bundle the app carries was not applied, when it was not. */
    var appBundleProblem: String? by mutableStateOf(null)
        private set

    val definitions: NamespaceDefinitions get() = store?.definitions ?: NamespaceDefinitions(views = emptyList(), components = emptyList())

    /** The JSON-defined components saved for the namespace, by name. */
    val jsonComponents: Map<String, JsonObject> get() = definitions.components.associate { it.id to it.definition }

    /** Event topics the app sent without declaring them. */
    val undeclaredTopics: Set<String> get() = keptTopics.topics.filter { kept -> !kept.declared && catalog?.sentEventTopics?.none { it.topic == kept.topic } != false }.map(KeptTopic::topic).toSet()

    fun select(selection: Selection?) {
        Snapshot.withMutableSnapshot { this.selection = selection }
    }

    /** Reads the catalog, and with it the namespace's saved definitions. */
    suspend fun loadCatalog() {
        adopt(client.listTopics())
    }

    suspend fun adopt(catalog: TopicCatalog) {
        // This runs on the messaging and MCP threads, so state the screen reads is written in a
        // mutable snapshot, which applies it at once.
        Snapshot.withMutableSnapshot { this.catalog = catalog }
        val store = store ?: DefinitionStore(storage, catalog.namespace, clock).also {
            it.loadDefinitions()
            Snapshot.withMutableSnapshot { store = it }
            scope.launch { it.loadDefinitionsAsTheyChange() }
            scope.launch {
                snapshotFlow { it.definitions }.collect {
                    closeOutdatedRuntimes()
                    updateHistorySizes()
                }
            }
        }
        if (catalog.bundle != lastAppBundle) {
            lastAppBundle = catalog.bundle
            catalog.bundle?.let { saveAppBundleDefinitions(it, store) }
        }
        updateHistorySizes()
    }

    @Synchronized
    private fun closeOutdatedRuntimes() {
        runtimes.filter { (id, runtime) -> definitions.view(id)?.definition != runtime.definition }.keys.toList().forEach { runtimes.remove(it)?.close() }
    }

    private suspend fun saveAppBundleDefinitions(bundle: JsonObject, store: DefinitionStore) {
        val namespace = (bundle["namespace"] as? JsonPrimitive)?.contentOrNull
        val problem = when {
            (bundle["format"] as? JsonPrimitive)?.intOrNull != BUNDLE_FORMAT -> "The app's bundle is not of format $BUNDLE_FORMAT, so its definitions were not applied."
            namespace != null && namespace != catalog?.namespace -> "The app's bundle is for the namespace '$namespace', not '${catalog?.namespace}', so its definitions were not applied."
            else -> null
        }
        Snapshot.withMutableSnapshot { appBundleProblem = problem }
        if (problem != null) return
        (bundle["components"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { component ->
            (component["component"] as? JsonPrimitive)?.contentOrNull?.let { store.saveFromApp(DefinitionKind.COMPONENT, it, component) }
        }
        (bundle["views"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { view ->
            (view["id"] as? JsonPrimitive)?.contentOrNull?.let { store.saveFromApp(DefinitionKind.VIEW, it, view) }
        }
    }

    @Synchronized
    fun recordTopicEventAndRefreshViews(event: TopicEvent) {
        val declared = catalog?.sentEventTopics?.any { it.topic == event.topic } == true
        keptTopics.recordPayload(event.topic, event.payload, declared = declared, readTopics = runtimes.values.flatMapTo(mutableSetOf(), ViewRuntime::readTopics))
        runtimes.values.forEach { it.refreshRequestsOnEvent(event.topic) }
    }

    fun checker(jsonComponents: Map<String, JsonObject>): DefinitionChecker = DefinitionChecker(
        catalog = catalog ?: TopicCatalog(namespace = "", bundle = null, requestTopics = emptyList(), receivedEventTopics = emptyList(), sentEventTopics = emptyList()),
        jsonComponents = jsonComponents,
        undeclaredTopics = undeclaredTopics,
    )

    /** Checks [view] and, when it passes, saves it and shows it. */
    suspend fun putView(view: JsonObject): SaveResult {
        val check = checker(jsonComponents).checkView(view)
        val store = store
        if (check.errors.isNotEmpty() || store == null) return SaveResult(saved = false, check = check)
        val id = (view["id"] as JsonPrimitive).content
        store.saveLocally(DefinitionKind.VIEW, id, view, imported = false)
        closeRuntimeIfDefinitionDiffers(id, view)
        updateHistorySizes()
        Snapshot.withMutableSnapshot { selection = Selection.View(id) }
        return SaveResult(saved = true, check = check)
    }

    /** Checks [component] and, when it passes, saves it. Views that use it are drawn again. */
    suspend fun putComponent(component: JsonObject): SaveResult {
        val name = (component["component"] as? JsonPrimitive)?.contentOrNull
        val check = checker(jsonComponents + listOfNotNull(name?.let { it to component })).checkComponent(component)
        val store = store
        if (check.errors.isNotEmpty() || store == null || name == null) return SaveResult(saved = false, check = check)
        store.saveLocally(DefinitionKind.COMPONENT, name, component, imported = false)
        Snapshot.withMutableSnapshot { selection = Selection.Component(name) }
        return SaveResult(saved = true, check = check)
    }

    suspend fun deleteView(id: String): Boolean {
        val store = store ?: return false
        if (definitions.view(id) == null) return false
        store.delete(DefinitionKind.VIEW, id)
        closeRuntime(id)
        updateHistorySizes()
        if (selection == Selection.View(id)) Snapshot.withMutableSnapshot { selection = null }
        return true
    }

    /** The views and components that use the component [name]. */
    fun usersOf(name: String): List<String> {
        val specOf = { type: String -> BUILT_IN_COMPONENTS_BY_NAME[type] ?: jsonComponents[type]?.let(::jsonComponentSpec) }
        return definitions.views.filter { name in usedTypes(it.definition["root"] ?: JsonObject(emptyMap()), specOf) }.map { "view ${it.id}" } +
            definitions.components.filter { it.id != name && name in usedTypes(it.definition["root"] ?: JsonObject(emptyMap()), specOf) }.map { "component ${it.id}" }
    }

    suspend fun deleteComponent(name: String): Boolean {
        val store = store ?: return false
        if (definitions.component(name) == null) return false
        store.delete(DefinitionKind.COMPONENT, name)
        if (selection == Selection.Component(name)) Snapshot.withMutableSnapshot { selection = null }
        return true
    }

    suspend fun revertToAppVersion(selection: Selection) {
        val store = store ?: return
        when (selection) {
            is Selection.View -> {
                store.revertToAppVersion(DefinitionKind.VIEW, selection.id)
                closeRuntime(selection.id)
                updateHistorySizes()
            }

            is Selection.Component -> store.revertToAppVersion(DefinitionKind.COMPONENT, selection.name)
        }
    }

    /** The open view [id], opened now if it was not; null when no such view is saved. */
    @Synchronized
    fun openViewRuntime(id: String): ViewRuntime? {
        val stored = definitions.view(id) ?: return null
        runtimes[id]?.takeIf { it.definition == stored.definition }?.let { return it }
        runtimes.remove(id)?.close()
        return ViewRuntime(id, stored.definition, client, keptTopics, checkNotNull(store), scope) { catalog }.also {
            runtimes[id] = it
            it.start()
        }
    }

    /** Sends [payload] on [topic]: a request returns its reply; an event returns null once sent. */
    suspend fun send(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply? {
        val catalog = catalog
        return when {
            catalog?.requestTopics?.any { it.topic == topic } == true -> client.request(topic, payload, confirmedDestructive)
            catalog?.receivedEventTopics?.any { it.topic == topic } == true -> if (client.sendEvent(topic, payload)) null else TopicReply(payload = null, error = "'$topic' could not be sent")
            else -> TopicReply(payload = null, error = "the app offers no request or event '$topic'")
        }
    }

    /** The namespace's definitions as one bundle. */
    fun exportBundle(): JsonObject = buildJsonObject {
        put("format", BUNDLE_FORMAT)
        put("namespace", catalog?.namespace.orEmpty())
        put("views", JsonArray(definitions.views.map(StoredDefinition::definition)))
        put("components", JsonArray(definitions.components.map(StoredDefinition::definition)))
    }

    /** Checks every definition in [bundle] and, when all pass, saves them, replacing those with the same id. */
    suspend fun importBundle(bundle: JsonObject): ImportResult {
        val store = store ?: return refusedImport("the app's definitions have not loaded yet")
        val format = (bundle["format"] as? JsonPrimitive)?.intOrNull
        if (format != BUNDLE_FORMAT) return refusedImport("this is not a bundle of format $BUNDLE_FORMAT")
        val namespace = (bundle["namespace"] as? JsonPrimitive)?.contentOrNull
        if (namespace != catalog?.namespace) return refusedImport("the bundle is for the namespace '$namespace', and this app's is '${catalog?.namespace}'")
        val views = when (val field = bundle["views"]) {
            null -> emptyList()
            is JsonArray -> field.map { it as? JsonObject ?: return refusedImport("views holds view objects") }
            else -> return refusedImport("views is ${field.jsonTypeName()}; it is an array of view objects")
        }
        val components = when (val field = bundle["components"]) {
            null -> emptyList()
            is JsonArray -> field.map { it as? JsonObject ?: return refusedImport("components holds component objects") }
            else -> return refusedImport("components is ${field.jsonTypeName()}; it is an array of component objects")
        }
        val componentsAfter = jsonComponents + components.mapNotNull { component -> (component["component"] as? JsonPrimitive)?.contentOrNull?.let { it to component } }
        val checker = checker(componentsAfter)
        val checkResults = views.associate { view -> "view ${(view["id"] as? JsonPrimitive)?.contentOrNull}" to checker.checkView(view) } +
            components.associate { component -> "component ${(component["component"] as? JsonPrimitive)?.contentOrNull}" to checker.checkComponent(component) }
        if (checkResults.values.any { it.errors.isNotEmpty() }) return ImportResult(imported = false, replaced = emptyList(), added = emptyList(), checkResults = checkResults, refusal = "some definitions have errors; nothing was imported")
        val replaced = mutableListOf<String>()
        val added = mutableListOf<String>()
        components.forEach { component ->
            val name = (component["component"] as JsonPrimitive).content
            (if (definitions.component(name) != null) replaced else added) += "component $name"
            store.saveLocally(DefinitionKind.COMPONENT, name, component, imported = true)
        }
        views.forEach { view ->
            val id = (view["id"] as JsonPrimitive).content
            (if (definitions.view(id) != null) replaced else added) += "view $id"
            store.saveLocally(DefinitionKind.VIEW, id, view, imported = true)
            closeRuntimeIfDefinitionDiffers(id, view)
        }
        updateHistorySizes()
        return ImportResult(imported = true, replaced = replaced, added = added, checkResults = checkResults, refusal = null)
    }

    @Synchronized
    fun close() {
        runtimes.values.forEach(ViewRuntime::close)
        runtimes.clear()
    }

    /** Keeps as much history per topic as the views that ask for it want. */
    private fun updateHistorySizes() {
        val sizes = mutableMapOf<String, Int>()
        definitions.views.forEach { view ->
            (view.definition["data"] as? JsonObject).orEmpty().values.filterIsInstance<JsonObject>().forEach { source ->
                val topic = (source["event"] as? JsonPrimitive)?.contentOrNull
                val historySize = (source["keep"] as? JsonPrimitive)?.intOrNull
                if (topic != null && historySize != null) sizes[topic] = maxOf(sizes[topic] ?: 0, historySize.coerceIn(0, DefinitionChecker.MAX_KEEP))
            }
        }
        keptTopics.updateHistorySizes(sizes)
    }

    @Synchronized
    private fun closeRuntime(id: String) {
        runtimes.remove(id)?.close()
    }

    @Synchronized
    private fun closeRuntimeIfDefinitionDiffers(id: String, definition: JsonObject) {
        if (runtimes[id]?.definition != definition) runtimes.remove(id)?.close()
    }

    private fun refusedImport(reason: String) = ImportResult(imported = false, replaced = emptyList(), added = emptyList(), checkResults = emptyMap(), refusal = reason)

    companion object {
        const val BUNDLE_FORMAT = 1
        const val MAX_PAYLOAD_CHARS = 1024 * 1024
        const val MAX_KEPT_TOPICS = 1_000
        const val MAX_KEPT_CHARS = 32L * 1024 * 1024
    }
}

/** A check result as MCP answers it: every error and warning with where it is. */
internal fun CheckResult.toJson(): JsonObject = buildJsonObject {
    putJsonArray("errors") { errors.forEach { add(it.toJson()) } }
    putJsonArray("warnings") { warnings.forEach { add(it.toJson()) } }
}

internal fun CheckProblem.toJson(): JsonObject = buildJsonObject {
    put("at", at)
    put("message", message)
}
