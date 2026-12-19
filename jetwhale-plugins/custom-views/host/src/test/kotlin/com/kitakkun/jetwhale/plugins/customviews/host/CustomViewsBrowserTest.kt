package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.snapshots.Snapshot
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicEvent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CustomViewsBrowserTest {
    private val users = json("""{"items": [{"id": "u1", "name": "Ada"}]}""")
    private val usersView = json(
        """
        {"id": "users", "title": "Users",
         "data": {"users": {"request": "users/list", "payload": {"query": "${'$'}local.query"}, "refreshOn": ["users/changed"]}},
         "local": {"query": ""},
         "root": {"type": "Table", "rows": "${'$'}data.users.items", "columns": [{"title": "Name", "value": "${'$'}.name"}]}}
        """,
    )

    @Test
    fun `a view with errors is not saved, and a view without them is saved and shown`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))

        val rejected = browser.putView(json("""{"id": "users", "root": {"type": "Tabel"}}"""))
        assertEquals(false, rejected.saved)
        assertNull(browser.definitions.view("users"))

        val saved = browser.putView(usersView)
        assertEquals(true, saved.saved)
        assertEquals(usersView, browser.definitions.view("users")?.definition)
        assertEquals(Selection.View("users"), browser.selection)
    }

    @Test
    fun `an open view sends its request, again when a payload's local value changes and on its refresh event`() = runTest {
        val client = FakeTopicClient(shopCatalog, replies = mapOf("users/list" to TopicReply(users, error = null)))
        val browser = loadedBrowser(client)
        browser.putView(usersView)

        val runtime = checkNotNull(browser.openViewRuntime("users"))
        advanceUntilIdle()
        assertEquals(DataValue.Loaded(users), runtime.dataValue("users"))

        runtime.rootScope.locals["query"] = JsonPrimitive("ad")
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        browser.recordTopicEventAndRefreshViews(TopicEvent("users/changed", JsonObject(emptyMap())))
        advanceUntilIdle()

        assertEquals(listOf("", "ad", "ad"), client.requests.map { (it.second as JsonObject).getValue("query").let { query -> (query as JsonPrimitive).content } })
    }

    @Test
    fun `the bundle the app carries is saved as the app's definitions on connect`() = runTest {
        val bundle = json("""{"format": 1, "namespace": "com.example.shop", "views": [{"id": "flags", "root": {"type": "Divider"}}], "components": []}""")
        val browser = loadedBrowser(FakeTopicClient(shopCatalog.copy(bundle = bundle), replies = emptyMap()))

        assertEquals(DefinitionOrigin.FROM_APP, browser.definitions.view("flags")?.origin)
        assertNull(browser.appBundleProblem)
    }

    @Test
    fun `a bundle exported here is imported on another computer, and importing it again replaces what it holds`() = runTest {
        val here = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))
        here.putComponent(json("""{"component": "Hint", "params": {"text": {"type": "string"}}, "root": {"type": "Text", "text": "${'$'}params.text"}}"""))
        here.putView(usersView)
        val bundle = here.exportBundle()

        val elsewhere = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))
        val first = elsewhere.importBundle(bundle)
        val second = elsewhere.importBundle(bundle)

        assertEquals(listOf("component Hint", "view users"), first.added)
        assertEquals(listOf("component Hint", "view users"), second.replaced)
        assertEquals(DefinitionOrigin.IMPORTED, elsewhere.definitions.view("users")?.origin)
    }

    @Test
    fun `a bundle with an error, or for another namespace, imports nothing`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))

        val broken = browser.importBundle(json("""{"format": 1, "namespace": "com.example.shop", "views": [{"id": "a", "root": {"type": "Divider"}}, {"id": "b", "root": {"type": "Nope"}}], "components": []}"""))
        val foreign = browser.importBundle(json("""{"format": 1, "namespace": "com.example.other", "views": [], "components": []}"""))

        assertEquals(false, broken.imported)
        assertTrue(broken.checkResults.getValue("view b").errors.isNotEmpty())
        assertNull(browser.definitions.view("a"))
        assertEquals("the bundle is for the namespace 'com.example.other', and this app's is 'com.example.shop'", foreign.refusal)
    }

    @Test
    fun `a bundle field that is not an array refuses the import, and an omitted one counts as empty`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))

        val refused = browser.importBundle(json("""{"format": 1, "namespace": "com.example.shop", "views": {"id": "v", "root": {"type": "Divider"}}}"""))
        val withoutComponents = browser.importBundle(json("""{"format": 1, "namespace": "com.example.shop", "views": [{"id": "v", "root": {"type": "Divider"}}]}"""))

        assertEquals("views is an object; it is an array of view objects", refused.refusal)
        assertEquals(listOf("view v"), withoutComponents.added)
    }

    @Test
    fun `saving or importing a view unchanged keeps its open runtime working, and a change replaces it`() = runTest {
        val client = FakeTopicClient(shopCatalog, replies = mapOf("users/list" to TopicReply(users, error = null)))
        val browser = loadedBrowser(client)
        browser.putView(usersView)
        val runtime = checkNotNull(browser.openViewRuntime("users"))
        advanceUntilIdle()

        browser.putView(usersView)
        browser.importBundle(browser.exportBundle())
        runtime.refresh()
        advanceUntilIdle()

        assertSame(runtime, browser.openViewRuntime("users"))
        assertEquals(2, client.requests.size)

        browser.putView(JsonObject(usersView + ("title" to JsonPrimitive("All users"))))

        assertNotSame(runtime, browser.openViewRuntime("users"))
    }

    @Test
    fun `a view saved in one session of an app shows in another session of it`() = runTest {
        val storage = InMemoryPluginStorage()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val first = CustomViewsBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()), storage, scope, FixedClock(0)).apply { loadCatalog() }
        val second = CustomViewsBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()), storage, scope, FixedClock(0)).apply { loadCatalog() }

        first.putView(usersView)
        advanceUntilIdle()

        assertEquals(usersView, second.definitions.view("users")?.definition)
    }

    @Test
    fun `a history view saved in one session of an app makes another session of it keep history`() = runTest {
        val storage = InMemoryPluginStorage()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val first = CustomViewsBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()), storage, scope, FixedClock(0)).apply { loadCatalog() }
        val second = CustomViewsBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()), storage, scope, FixedClock(0)).apply { loadCatalog() }

        first.putView(json("""{"id": "log", "data": {"changes": {"event": "users/changed", "keep": 2}}, "root": {"type": "CodeBlock", "value": "${'$'}data.changes"}}"""))
        advanceUntilIdle()
        listOf("a", "b").forEach { second.recordTopicEventAndRefreshViews(TopicEvent("users/changed", JsonPrimitive(it))) }

        assertEquals(listOf(JsonPrimitive("a"), JsonPrimitive("b")), second.keptTopics["users/changed"]?.history)
    }

    @Test
    fun `a view reading a topic's history gets only as many entries as it keeps`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))
        browser.putView(json("""{"id": "recent", "data": {"changes": {"event": "users/changed", "keep": 2}}, "root": {"type": "CodeBlock", "value": "${'$'}data.changes"}}"""))
        browser.putView(json("""{"id": "all", "data": {"changes": {"event": "users/changed", "keep": 5}}, "root": {"type": "CodeBlock", "value": "${'$'}data.changes"}}"""))

        listOf("a", "b", "c").forEach { browser.recordTopicEventAndRefreshViews(TopicEvent("users/changed", JsonPrimitive(it))) }

        assertEquals(DataValue.Loaded(JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("c")))), browser.openViewRuntime("recent")?.dataValue("changes"))
        assertEquals(DataValue.Loaded(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"), JsonPrimitive("c")))), browser.openViewRuntime("all")?.dataValue("changes"))
    }

    @Test
    fun `a view asking for history makes the host keep it for that topic`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))
        browser.putView(json("""{"id": "log", "data": {"changes": {"event": "users/changed", "keep": 2}}, "root": {"type": "CodeBlock", "value": "${'$'}data.changes"}}"""))

        listOf("a", "b", "c").forEach { browser.recordTopicEventAndRefreshViews(TopicEvent("users/changed", JsonPrimitive(it))) }

        assertEquals(DataValue.Loaded(JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("c")))), browser.openViewRuntime("log")?.dataValue("changes"))
    }

    @Test
    fun `a component in use by a view names that view among its users`() = runTest {
        val browser = loadedBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()))
        browser.putComponent(json("""{"component": "Hint", "root": {"type": "Divider"}}"""))
        browser.putView(json("""{"id": "v", "root": {"type": "Column", "children": [{"type": "Hint"}]}}"""))

        assertEquals(listOf("view v"), browser.usersOf("Hint"))
    }

    // Not the test's own scope: runTest waits for its children, and the open views' collectors
    // never finish. Sharing testScheduler lets advanceUntilIdle run their work.
    private suspend fun TestScope.loadedBrowser(client: TopicClient): CustomViewsBrowser = CustomViewsBrowser(client, InMemoryPluginStorage(), CoroutineScope(StandardTestDispatcher(testScheduler)), FixedClock(0)).apply { loadCatalog() }
}
