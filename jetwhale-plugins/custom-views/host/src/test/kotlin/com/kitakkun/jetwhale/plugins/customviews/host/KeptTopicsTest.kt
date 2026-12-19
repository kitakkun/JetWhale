package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeptTopicsTest {
    @Test
    fun `the latest payload is kept, and history only for a topic that asks for it`() {
        val keptTopics = KeptTopics(maxPayloadChars = 100, maxTopics = 10, maxTotalChars = 1_000)
        keptTopics.updateHistorySizes(mapOf("log/added" to 2))

        listOf("a", "b", "c").forEach { keptTopics.recordPayload("log/added", text(it), declared = true, readTopics = emptySet()) }
        keptTopics.recordPayload("status", text("on"), declared = true, readTopics = emptySet())

        assertEquals(text("c"), keptTopics["log/added"]?.latest)
        assertEquals(listOf(text("b"), text("c")), keptTopics["log/added"]?.history)
        assertEquals(emptyList(), keptTopics["status"]?.history)
    }

    @Test
    fun `a payload that does not fit the total budget leaves the topic's previous value in place`() {
        val keptTopics = KeptTopics(maxPayloadChars = 100, maxTopics = 10, maxTotalChars = 30)
        keptTopics.recordPayload("small", text("x"), declared = true, readTopics = setOf("small", "large"))
        keptTopics.recordPayload("large", text("y".repeat(25)), declared = true, readTopics = setOf("small", "large"))

        keptTopics.recordPayload("small", text("xxxx"), declared = true, readTopics = setOf("small", "large"))

        assertEquals(text("x"), keptTopics["small"]?.latest)
        assertEquals(1, keptTopics["small"]?.droppedPayloadCount)
    }

    @Test
    fun `a payload over the size cap is dropped and counted`() {
        val keptTopics = KeptTopics(maxPayloadChars = 5, maxTopics = 10, maxTotalChars = 1_000)

        keptTopics.recordPayload("status", text("ok"), declared = true, readTopics = emptySet())
        keptTopics.recordPayload("status", text("far too long"), declared = true, readTopics = emptySet())

        assertEquals(text("ok"), keptTopics["status"]?.latest)
        assertEquals(1, keptTopics["status"]?.droppedPayloadCount)
    }

    @Test
    fun `over the size budget, unread topics lose their latest values first, least recently updated first`() {
        val keptTopics = KeptTopics(maxPayloadChars = 100, maxTopics = 10, maxTotalChars = 30)

        keptTopics.recordPayload("read", text("bbbbbbbb"), declared = true, readTopics = setOf("read"))
        keptTopics.recordPayload("old", text("aaaaaaaa"), declared = true, readTopics = setOf("read"))
        keptTopics.recordPayload("newer", text("cccccccc"), declared = true, readTopics = setOf("read"))
        keptTopics.recordPayload("newest", text("dddddddd"), declared = true, readTopics = setOf("read"))

        assertNull(keptTopics["old"]?.latest)
        assertEquals(1, keptTopics["old"]?.evictedPayloadCount)
        assertEquals(text("bbbbbbbb"), keptTopics["read"]?.latest)
        assertEquals(text("cccccccc"), keptTopics["newer"]?.latest)
        assertEquals(text("dddddddd"), keptTopics["newest"]?.latest)
    }

    @Test
    fun `when only read topics are left, the oldest history entries go next`() {
        val keptTopics = KeptTopics(maxPayloadChars = 100, maxTopics = 10, maxTotalChars = 20)
        keptTopics.updateHistorySizes(mapOf("log" to 10))

        listOf("aaaa", "bbbb", "cccc", "dddd").forEach { keptTopics.recordPayload("log", text(it), declared = true, readTopics = setOf("log")) }

        assertEquals(text("dddd"), keptTopics["log"]?.latest)
        assertEquals(listOf(text("cccc"), text("dddd")), keptTopics["log"]?.history)
        assertEquals(2, keptTopics["log"]?.evictedPayloadCount)
    }

    @Test
    fun `an undeclared topic past the topic count is not added, while a declared one takes an unread topic's place`() {
        val keptTopics = KeptTopics(maxPayloadChars = 100, maxTopics = 2, maxTotalChars = 1_000)
        keptTopics.recordPayload("item/1", text("x"), declared = false, readTopics = emptySet())
        keptTopics.recordPayload("item/2", text("x"), declared = false, readTopics = emptySet())

        keptTopics.recordPayload("item/3", text("x"), declared = false, readTopics = emptySet())
        keptTopics.recordPayload("users/changed", text("x"), declared = true, readTopics = emptySet())

        assertNull(keptTopics["item/3"])
        assertEquals(1, keptTopics.refusedPayloadCount)
        assertNull(keptTopics["item/1"])
        assertEquals(1, keptTopics.evictedTopicCount)
        assertEquals(setOf("item/2", "users/changed"), keptTopics.topics.map(KeptTopic::topic).toSet())
    }

    private fun text(value: String) = JsonPrimitive(value)
}
