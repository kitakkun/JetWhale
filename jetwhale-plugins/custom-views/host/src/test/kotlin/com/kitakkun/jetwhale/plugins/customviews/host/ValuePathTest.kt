package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ValuePathTest {
    @Test
    fun `a data path names its source and the steps after it`() {
        val path = assertIs<ParsedPath.Valid>(ValuePath.parse("\$data.users.items[0].name")).path

        assertEquals(PathRoot.DATA, path.root)
        assertEquals("users", path.name)
        assertEquals(listOf(PathStep.Field("items"), PathStep.Index(0), PathStep.Field("name")), path.steps)
    }

    @Test
    fun `the current item is a dollar and a dot, alone or followed by steps`() {
        assertEquals(emptyList(), assertIs<ParsedPath.Valid>(ValuePath.parse("\$.")).path.steps)
        assertEquals(listOf(PathStep.Field("tags"), PathStep.Index(1)), assertIs<ParsedPath.Valid>(ValuePath.parse("\$.tags[1]")).path.steps)
    }

    @Test
    fun `text that is not a path is explained rather than read as one`() {
        listOf("\$user.name", "\$data", "\$data.", "\$data..x", "\$local.a[x]", "\$local.a[-1]", "\$data.a b").forEach { text ->
            assertIs<ParsedPath.Invalid>(ValuePath.parse(text), text)
        }
    }

    @Test
    fun `two dollars start a literal string that begins with one`() {
        assertEquals(PropValue.Literal(JsonPrimitive("\$5 off")), JsonPrimitive("\$\$5 off").toPropValue())
        assertEquals(PropValue.Literal(JsonPrimitive("plain")), JsonPrimitive("plain").toPropValue())
        assertIs<PropValue.Bound>(JsonPrimitive("\$local.query").toPropValue())
    }

    @Test
    fun `selecting a field or an index that is not there gives nothing`() {
        val value = Json.parseToJsonElement("""{"items":[{"name":"Ada"}]}""")

        assertEquals(JsonPrimitive("Ada"), value.select(listOf(PathStep.Field("items"), PathStep.Index(0), PathStep.Field("name"))))
        assertNull(value.select(listOf(PathStep.Field("items"), PathStep.Index(3))))
        assertNull(value.select(listOf(PathStep.Index(0))))
    }

    @Test
    fun `null, false, zero, empty strings and empty collections are false and the rest true`() {
        val falsy = listOf(null, JsonNull, JsonPrimitive(false), JsonPrimitive(0), JsonPrimitive(0.0), JsonPrimitive(""), JsonArray(emptyList()), JsonObject(emptyMap()))
        val truthy = listOf(JsonPrimitive(true), JsonPrimitive(1), JsonPrimitive("0"), JsonPrimitive("false"), JsonArray(listOf(JsonNull)), Json.parseToJsonElement("""{"a":null}"""))

        falsy.forEach { assertEquals(false, it.isTruthy(), "$it") }
        truthy.forEach { assertEquals(true, it.isTruthy(), "$it") }
    }
}
