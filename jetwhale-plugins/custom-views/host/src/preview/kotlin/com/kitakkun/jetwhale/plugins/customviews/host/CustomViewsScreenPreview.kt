package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.sdk.JetWhalePluginStorage
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.ZoneOffset
import kotlin.time.Clock
import kotlin.time.Instant

@Preview
@Composable
private fun CustomViewsScreenPreview() {
    JwTheme(darkTheme = false) {
        Box(Modifier.size(1100.dp, 560.dp)) {
            UsersViewScreen()
        }
    }
}

@Preview
@Composable
private fun CustomViewsScreenEmptyPreview() {
    JwTheme(darkTheme = true) {
        Box(Modifier.size(900.dp, 420.dp)) {
            CustomViewsScreen(
                views = emptyList(),
                components = emptyList(),
                selection = null,
                appBundleProblem = null,
                importExportStatus = null,
                onSelect = {},
                onExport = {},
                onImport = {},
                onDismissImportExportStatus = {},
                detail = {},
            )
        }
    }
}

@Preview
@Composable
private fun ComponentsPreview() {
    val scope = rememberCoroutineScope()
    val runtime = remember {
        val store = DefinitionStore(PreviewStorage(), namespace = "com.example.shop", clock = FixedClock)
        ViewRuntime("status", statusView, PreviewTopicClient, KeptTopics(maxPayloadChars = 1024, maxTopics = 10, maxTotalChars = 10_000), store, scope) { previewCatalog }.also(ViewRuntime::start)
    }
    JwTheme(darkTheme = false) {
        ComponentRenderer(emptyMap(), ValueFormatter(ZoneOffset.UTC)).Node(statusView["root"], runtime.rootScope, "/root", Modifier.size(640.dp, 420.dp))
    }
}

private val statusView: JsonObject = Json.parseToJsonElement(
    """
    {
      "id": "status", "title": "Status",
      "local": { "verbose": true, "level": "info" },
      "root": { "type": "Column", "padding": "medium", "children": [
        { "type": "Toolbar", "title": "Sync", "children": [ { "type": "Button", "label": "Run now", "style": "primary", "onClick": { "set": "verbose", "value": false } } ] },
        { "type": "Banner", "text": "The last sync failed: the server returned 503.", "tone": "warning" },
        { "type": "Row", "children": [
          { "type": "StatusDot", "tone": "success", "text": "Connected" },
          { "type": "Tag", "text": "staging", "tone": "info" },
          { "type": "CountBadge", "count": 3, "tone": "error" }
        ] },
        { "type": "KeyValueList", "entries": { "Last sync": "12:04:31", "Queued writes": 3, "Cache": "warm" } },
        { "type": "Switch", "label": "Verbose logging", "value": "${"$"}local.verbose" },
        { "type": "SegmentedButtons", "value": "${"$"}local.level", "options": ["debug", "info", "warn"] },
        { "type": "Text", "text": "${"$"}data.missing", "style": "body" }
      ] }
    }
    """,
).jsonObject

@Composable
private fun UsersViewScreen() {
    val scope = rememberCoroutineScope()
    val runtime = remember {
        val store = DefinitionStore(PreviewStorage(), namespace = "com.example.shop", clock = FixedClock)
        ViewRuntime("users", usersView, PreviewTopicClient, KeptTopics(maxPayloadChars = 1024, maxTopics = 10, maxTotalChars = 10_000), store, scope) { previewCatalog }.also(ViewRuntime::start)
    }
    val stored = StoredDefinition(id = "users", definition = usersView, origin = DefinitionOrigin.WRITTEN_HERE, appVersion = null, appHasNewerVersion = false, changedAtEpochMillis = 0)
    CustomViewsScreen(
        views = listOf(
            DefinitionListEntry(Selection.View("users"), title = "Users", origin = DefinitionOrigin.WRITTEN_HERE, appHasNewerVersion = false, errorCount = 0),
            DefinitionListEntry(Selection.View("feature-flags"), title = "Feature flags", origin = DefinitionOrigin.FROM_APP, appHasNewerVersion = false, errorCount = 0),
        ),
        components = listOf(DefinitionListEntry(Selection.Component("UserCard"), title = "UserCard", origin = DefinitionOrigin.IMPORTED, appHasNewerVersion = false, errorCount = 1)),
        selection = Selection.View("users"),
        appBundleProblem = null,
        importExportStatus = null,
        onSelect = {},
        onExport = {},
        onImport = {},
        onDismissImportExportStatus = {},
        detail = {
            Box(Modifier.fillMaxSize()) {
                ComponentRenderer(emptyMap(), ValueFormatter(ZoneOffset.UTC)).Node(stored.definition["root"], runtime.rootScope, "/root", Modifier.fillMaxSize())
            }
        },
    )
}

private val usersView: JsonObject = Json.parseToJsonElement(
    """
    {
      "id": "users", "title": "Users",
      "data": { "users": { "request": "users/list" } },
      "local": { "selected": null, "query": "" },
      "root": { "type": "Column", "children": [
        { "type": "TextField", "placeholder": "Filter by name", "value": "${"$"}local.query" },
        { "type": "Table", "rows": "${"$"}data.users.items", "filter": { "text": "${"$"}local.query", "columns": ["name"] },
          "columns": [
            { "title": "Name", "value": "${"$"}.name" },
            { "title": "Plan", "value": "${"$"}.plan" },
            { "title": "Joined", "value": "${"$"}.joinedAt", "format": "datetime" }
          ],
          "selected": "${"$"}local.selected",
          "onSelect": { "set": "selected", "value": "${"$"}." } },
        { "type": "Row", "visible": "${"$"}local.selected", "children": [
          { "type": "Text", "text": "${"$"}local.selected.name", "style": "subtitle" },
          { "type": "Button", "label": "Reset password", "onClick": { "send": "user/resetPassword", "payload": { "userId": "${"$"}local.selected.id" } } }
        ] }
      ] }
    }
    """,
).jsonObject

private val previewCatalog = TopicCatalog(
    namespace = "com.example.shop",
    bundle = null,
    requestTopics = listOf(
        RequestTopic("users/list", description = "Every user", destructive = false, payloadSchema = null, replySchema = null),
        RequestTopic("user/resetPassword", description = null, destructive = true, payloadSchema = null, replySchema = null),
    ),
    receivedEventTopics = emptyList(),
    sentEventTopics = emptyList(),
)

private object PreviewTopicClient : TopicClient {
    private val users = Json.parseToJsonElement(
        """
        {"items": [
          {"id": "u1", "name": "Ada Lovelace", "plan": "pro", "joinedAt": 1764547200000},
          {"id": "u2", "name": "Alan Turing", "plan": "free", "joinedAt": 1764633600000},
          {"id": "u3", "name": "Grace Hopper", "plan": "team", "joinedAt": 1764720000000}
        ]}
        """,
    )

    override suspend fun listTopics(): TopicCatalog = previewCatalog

    override suspend fun request(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply = TopicReply(payload = users, error = null)

    override fun sendEvent(topic: String, payload: JsonElement): Boolean = true
}

private object FixedClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(0)
}

/** Keeps values in memory, as JSON, for the previews. */
private class PreviewStorage : JetWhalePluginStorage {
    private val values = MutableStateFlow<Map<String, String>>(emptyMap())

    override suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>) {
        values.value += key to Json.encodeToString(serializer, value)
    }

    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? = values.value[key]?.let { Json.decodeFromString(serializer, it) }

    override fun <T> getFlow(key: String, serializer: KSerializer<T>): Flow<T?> = values.map { stored -> stored[key]?.let { Json.decodeFromString(serializer, it) } }

    override suspend fun contains(key: String): Boolean = key in values.value

    override suspend fun remove(key: String) {
        values.value -= key
    }

    override suspend fun clear() {
        values.value = emptyMap()
    }

    override val keysFlow: Flow<Set<String>> = values.map { it.keys }
}
