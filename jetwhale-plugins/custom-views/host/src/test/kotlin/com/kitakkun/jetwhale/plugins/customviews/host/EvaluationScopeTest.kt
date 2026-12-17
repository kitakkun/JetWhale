package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvaluationScopeTest {
    private val scope = EvaluationScope(
        runtime = ViewRuntime(
            viewId = "v",
            definition = json("""{"id": "v", "root": {"type": "Divider"}}"""),
            client = FakeTopicClient(shopCatalog, replies = emptyMap()),
            keptTopics = KeptTopics(maxPayloadChars = 1_000, maxTopics = 10, maxTotalChars = 10_000),
            store = DefinitionStore(InMemoryPluginStorage(), namespace = "com.example.shop", clock = FixedClock(0)),
            parentCoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        ) { shopCatalog },
        readsData = false,
        locals = mutableStateMapOf<String, JsonElement>().apply { putAll(json("""{"selected": null, "order": {"status": "PLACED", "total": 1.0, "tags": ["gift"]}}""")) },
        item = null,
        hasItem = false,
        params = null,
    )

    @Test
    fun `not holds while its condition is falsy, and a path that resolves to nothing is falsy`() {
        assertTrue(scope.isConditionMet(json("""{"not": "${'$'}local.selected"}""")))
        assertFalse(scope.isConditionMet(json("""{"not": "${'$'}local.order"}""")))
        assertTrue(scope.isConditionMet(json("""{"not": "${'$'}local.selected.status"}""")))
        assertFalse(scope.isConditionMet(JsonPrimitive("\$local.selected.status")))
    }

    @Test
    fun `equals holds when both sides resolve to equal JSON, numbers by value`() {
        assertTrue(scope.isConditionMet(json("""{"equals": ["${'$'}local.order.status", "PLACED"]}""")))
        assertFalse(scope.isConditionMet(json("""{"equals": ["${'$'}local.order.status", "SHIPPED"]}""")))
        assertTrue(scope.isConditionMet(json("""{"equals": ["${'$'}local.order.total", 1]}""")))
        assertTrue(scope.isConditionMet(json("""{"equals": [["gift"], "${'$'}local.order.tags"]}""")))
        assertTrue(scope.isConditionMet(json("""{"not": {"equals": ["${'$'}local.order.status", "SHIPPED"]}}""")))
    }

    @Test
    fun `equals with a side that resolves to nothing does not hold, not even against null`() {
        assertTrue(scope.isConditionMet(json("""{"equals": ["${'$'}local.selected", null]}""")))
        assertFalse(scope.isConditionMet(json("""{"equals": ["${'$'}local.selected.status", null]}""")))
    }
}
