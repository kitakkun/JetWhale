package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import com.kitakkun.jetwhale.tools.docsscreenshots.DocsScreenshot
import com.kitakkun.jetwhale.tools.docsscreenshots.DocsScreenshotRecorder
import com.kitakkun.jetwhale.tools.docsscreenshots.InMemoryPluginStorage
import com.kitakkun.jetwhale.tools.docsscreenshots.PluginSceneSurface
import com.kitakkun.jetwhale.tools.docsscreenshots.onSurface
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * [CustomViewsScreen] with a live view rather than its Root: the Root binds a [CustomViewsBrowser],
 * which needs the app on the other end.
 */
@OptIn(ExperimentalTestApi::class)
class CustomViewsDocsScreenshots {
    private val recorder = DocsScreenshotRecorder.fromImagesDirectorySystemProperty()

    @Test
    fun `an orders view an agent wrote, with an order selected`() = recorder.record(
        DocsScreenshot(page = "custom-views", name = "views", surfaceSize = DpSize(860.dp, 520.dp), density = 1.6f, displayWidthCssPx = 688),
    ) { darkTheme ->
        setContent {
            PluginSceneSurface(darkTheme = darkTheme, storage = InMemoryPluginStorage(emptyMap())) {
                val scope = rememberCoroutineScope()
                val runtime = remember {
                    val store = DefinitionStore(InMemoryPluginStorage(emptyMap()), namespace = "com.example.shop", clock = FixedClock)
                    ViewRuntime("orders", ORDERS_VIEW, OrdersClient, KeptTopics(maxPayloadChars = 10_000, maxTopics = 10, maxTotalChars = 100_000), store, scope) { CATALOG }.also(ViewRuntime::start)
                }
                CustomViewsScreen(
                    views = listOf(
                        DefinitionListEntry(Selection.View("orders"), title = "Orders", origin = DefinitionOrigin.WRITTEN_HERE, appHasNewerVersion = false, errorCount = 0),
                        DefinitionListEntry(Selection.View("flags"), title = "Feature flags", origin = DefinitionOrigin.FROM_APP, appHasNewerVersion = false, errorCount = 0),
                        DefinitionListEntry(Selection.View("sync"), title = "Sync queue", origin = DefinitionOrigin.CHANGED_HERE, appHasNewerVersion = true, errorCount = 0),
                    ),
                    components = listOf(DefinitionListEntry(Selection.Component("Money"), title = "Money", origin = DefinitionOrigin.IMPORTED, appHasNewerVersion = false, errorCount = 0)),
                    selection = Selection.View("orders"),
                    appBundleProblem = null,
                    importExportStatus = null,
                    onSelect = {},
                    onExport = {},
                    onImport = {},
                    onDismissImportExportStatus = {},
                    detail = {
                        Box(Modifier.fillMaxSize()) {
                            if (runtime.started) ComponentRenderer(emptyMap(), ValueFormatter(ZoneOffset.UTC)).Node(ORDERS_VIEW["root"], runtime.rootScope, "/root", Modifier.fillMaxSize())
                        }
                    },
                )
            }
        }
        onSurface()
    }
}

private val CATALOG = TopicCatalog(
    namespace = "com.example.shop",
    bundle = null,
    requestTopics = listOf(
        RequestTopic("orders/list", description = "The shop's orders", destructive = false, payloadSchema = null, replySchema = null),
        RequestTopic("order/cancel", description = "Cancels an order", destructive = true, payloadSchema = null, replySchema = null),
    ),
    receivedEventTopics = emptyList(),
    sentEventTopics = emptyList(),
)

private object OrdersClient : TopicClient {
    private val orders = Json.parseToJsonElement(
        """
        {"items": [
          {"id": "A-1042", "customer": "Ada Lovelace", "total": "128.00", "status": "PLACED", "placedAt": 1764662400000},
          {"id": "A-1041", "customer": "Alan Turing", "total": "45.00", "status": "SHIPPED", "placedAt": 1764576000000},
          {"id": "A-1040", "customer": "Grace Hopper", "total": "239.90", "status": "PLACED", "placedAt": 1764489600000},
          {"id": "A-1039", "customer": "Katherine Johnson", "total": "99.00", "status": "CANCELLED", "placedAt": 1764403200000}
        ]}
        """,
    )

    override suspend fun listTopics(): TopicCatalog = CATALOG

    override suspend fun request(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply = TopicReply(payload = orders, error = null)

    override fun sendEvent(topic: String, payload: JsonElement): Boolean = true
}

private object FixedClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(0)
}

private val ORDERS_VIEW: JsonObject = Json.parseToJsonElement(
    """
    {
      "id": "orders", "title": "Orders",
      "data": { "orders": { "request": "orders/list" } },
      "local": {
        "query": "",
        "selected": {"id": "A-1042", "customer": "Ada Lovelace", "total": "128.00", "status": "PLACED", "placedAt": 1764662400000}
      },
      "root": { "type": "SplitPane",
        "first": { "type": "Column", "padding": "small", "children": [
          { "type": "TextField", "placeholder": "Filter by customer", "value": "${'$'}local.query" },
          { "type": "Table", "rows": "${'$'}data.orders.items", "filter": { "text": "${'$'}local.query", "columns": ["customer"] },
            "columns": [
              { "title": "Order", "value": "${'$'}.id", "width": 0.6 },
              { "title": "Customer", "value": "${'$'}.customer" },
              { "title": "Status", "value": "${'$'}.status", "width": 0.7 }
            ],
            "selected": "${'$'}local.selected", "onSelect": { "set": "selected", "value": "${'$'}." } }
        ] },
        "second": { "type": "Column", "padding": "small", "children": [
          { "type": "Panel", "title": "Order", "visible": "${'$'}local.selected", "children": [
            { "type": "KeyValueList", "entries": "${'$'}local.selected" },
            { "type": "Button", "label": "Cancel order", "tone": "error",
              "onClick": { "send": "order/cancel", "payload": { "orderId": "${'$'}local.selected.id" } } }
          ] }
        ] }
      }
    }
    """,
).jsonObject
