package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.snapshots.Snapshot
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ViewRuntimeTest {
    @Test
    fun `saving local values keeps the saved values of component instances not shown yet`() = runTest {
        val store = DefinitionStore(InMemoryPluginStorage(), namespace = "com.example.shop", clock = FixedClock(0))
        val unopenedTabInstances = mapOf("/root/tabs/1/content" to mapOf("expanded" to JsonPrimitive(true)))
        store.writeLocalValues("v", StoredLocalValues(view = mapOf("query" to JsonPrimitive("")), instances = unopenedTabInstances))
        val runtime = ViewRuntime(
            viewId = "v",
            definition = json("""{"id": "v", "local": {"query": ""}, "root": {"type": "Divider"}}"""),
            client = FakeTopicClient(shopCatalog, replies = emptyMap()),
            keptTopics = KeptTopics(maxPayloadChars = 1_000, maxTopics = 10, maxTotalChars = 10_000),
            store = store,
            parentCoroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        ) { shopCatalog }

        runtime.start()
        advanceUntilIdle()
        Snapshot.withMutableSnapshot { runtime.rootScope.locals["query"] = JsonPrimitive("ada") }
        advanceUntilIdle()

        assertEquals(StoredLocalValues(view = mapOf("query" to JsonPrimitive("ada")), instances = unopenedTabInstances), store.readLocalValues("v"))
    }

    @Test
    fun `a second destructive action waits for the first one's confirmation instead of replacing it`() = runTest {
        val client = FakeTopicClient(shopCatalog, replies = mapOf("user/resetPassword" to TopicReply(payload = JsonPrimitive("sent"), error = null)))
        val runtime = ViewRuntime(
            viewId = "v",
            definition = json("""{"id": "v", "root": {"type": "Divider"}}"""),
            client = client,
            keptTopics = KeptTopics(maxPayloadChars = 1_000, maxTopics = 10, maxTotalChars = 10_000),
            store = DefinitionStore(InMemoryPluginStorage(), namespace = "com.example.shop", clock = FixedClock(0)),
            parentCoroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        ) { shopCatalog }
        val resetPasswordAction = json("""{"send": "user/resetPassword", "payload": {"userId": "u1"}}""")

        runtime.runAction(resetPasswordAction, runtime.rootScope)
        runtime.runAction(resetPasswordAction, runtime.rootScope)
        advanceUntilIdle()
        val firstConfirmation = assertNotNull(runtime.confirmation)
        runtime.answerConfirmation(send = true)
        advanceUntilIdle()
        val secondConfirmation = assertNotNull(runtime.confirmation)
        runtime.answerConfirmation(send = true)
        advanceUntilIdle()

        assertNotSame(firstConfirmation, secondConfirmation)
        assertNull(runtime.confirmation)
        assertEquals(2, client.requests.size)
    }
}
