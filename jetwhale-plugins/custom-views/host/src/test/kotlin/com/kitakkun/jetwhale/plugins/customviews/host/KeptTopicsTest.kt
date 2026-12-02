package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeptTopicsTest {
    @Test
    fun `the latest payload is kept, and history only for a topic that asks for it`() {
        val kept = KeptTopics(maxPayloadBytes = 100, maxTopics = 10, maxTotalBytes = 1_000)
        kept.updateHistorySizes(mapOf("log/added" to 2))

        listOf("a", "b", "c").forEach { kept.record("log/added", text(it), declared = true, readTopics = emptySet()) }
        kept.record("status", text("on"), declared = true, readTopics = emptySet())

        assertEquals(text("c"), kept["log/added"]?.latest)
        assertEquals(listOf(text("b"), text("c")), kept["log/added"]?.history)
        assertEquals(emptyList(), kept["status"]?.history)
    }

    @Test
    fun `a payload over the size cap is dropped and counted`() {
        val kept = KeptTopics(maxPayloadBytes = 5, maxTopics = 10, maxTotalBytes = 1_000)

        kept.record("status", text("ok"), declared = true, readTopics = emptySet())
        kept.record("status", text("far too long"), declared = true, readTopics = emptySet())

        assertEquals(text("ok"), kept["status"]?.latest)
        assertEquals(1, kept["status"]?.droppedPayloads)
    }

    @Test
    fun `over the byte budget, unread topics lose their latest values first, least recently updated first`() {
        val kept = KeptTopics(maxPayloadBytes = 100, maxTopics = 10, maxTotalBytes = 30)

        kept.record("old", text("aaaaaaaa"), declared = true, readTopics = setOf("read"))
        kept.record("read", text("bbbbbbbb"), declared = true, readTopics = setOf("read"))
        kept.record("newer", text("cccccccc"), declared = true, readTopics = setOf("read"))
        kept.record("newest", text("dddddddd"), declared = true, readTopics = setOf("read"))

        assertNull(kept["old"]?.latest)
        assertEquals(1, kept["old"]?.evictedPayloads)
        assertEquals(text("bbbbbbbb"), kept["read"]?.latest)
        assertEquals(text("cccccccc"), kept["newer"]?.latest)
        assertEquals(text("dddddddd"), kept["newest"]?.latest)
    }

    @Test
    fun `when only read topics are left, the oldest history entries go next`() {
        val kept = KeptTopics(maxPayloadBytes = 100, maxTopics = 10, maxTotalBytes = 20)
        kept.updateHistorySizes(mapOf("log" to 10))

        listOf("aaaa", "bbbb", "cccc", "dddd").forEach { kept.record("log", text(it), declared = true, readTopics = setOf("log")) }

        assertEquals(text("dddd"), kept["log"]?.latest)
        assertEquals(listOf(text("cccc"), text("dddd")), kept["log"]?.history)
        assertEquals(2, kept["log"]?.evictedPayloads)
    }

    @Test
    fun `an undeclared topic past the topic count is not added, while a declared one takes an unread topic's place`() {
        val kept = KeptTopics(maxPayloadBytes = 100, maxTopics = 2, maxTotalBytes = 1_000)
        kept.record("item/1", text("x"), declared = false, readTopics = emptySet())
        kept.record("item/2", text("x"), declared = false, readTopics = emptySet())

        kept.record("item/3", text("x"), declared = false, readTopics = emptySet())
        kept.record("users/changed", text("x"), declared = true, readTopics = emptySet())

        assertNull(kept["item/3"])
        assertEquals(1, kept.refusedTopics)
        assertNull(kept["item/1"])
        assertEquals(1, kept.evictedTopics)
        assertEquals(setOf("item/2", "users/changed"), kept.topics.map(KeptTopic::topic).toSet())
    }

    private fun text(value: String) = JsonPrimitive(value)
}
