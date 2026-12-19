@file:OptIn(ExperimentalSerializationApi::class, ExperimentalJetWhaleApi::class)

package com.kitakkun.jetwhale.host.sdk

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.annotations.McpDescription
import kotlinx.serialization.Contextual
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class McpJsonSchemaTest {
    @Test
    fun `primitive kinds map onto the JSON Schema types`() {
        val schema = schemaOf<Primitives>()
        assertEquals("string", schema.property("text").string("type"))
        assertEquals("string", schema.property("letter").string("type"))
        assertEquals("integer", schema.property("count").string("type"))
        assertEquals("integer", schema.property("size").string("type"))
        assertEquals("number", schema.property("ratio").string("type"))
        assertEquals("boolean", schema.property("flag").string("type"))
    }

    private inline fun <reified T> schemaOf(json: Json = DefaultArgumentJson): JsonObject = serializer<T>().descriptor.toJsonSchema(json, describesOutput = false)

    private fun JsonObject.property(name: String): JsonObject = obj("properties").obj(name)

    private fun JsonObject.obj(key: String): JsonObject = get(key) as JsonObject

    private fun JsonObject.string(key: String): String = (getValue(key) as JsonPrimitive).content

    @Test
    fun `a nullable property without a default is still required`() {
        assertEquals(listOf("requiredHere"), schemaOf<Optionality>().strings("required"))
    }

    private fun JsonObject.strings(key: String): List<String> = (get(key) as JsonArray).map { (it as JsonPrimitive).content }

    @Test
    fun `a format without explicit nulls requires no nullable property`() {
        val json = Json(from = DefaultArgumentJson) { explicitNulls = false }
        assertNull(schemaOf<Optionality>(json)["required"])
    }

    @Test
    fun `a nullable property admits null next to its type`() {
        assertEquals(listOf("string", "null"), schemaOf<Optionality>().property("requiredHere").strings("type"))
    }

    @Test
    fun `a nullable enum lists null among its entries`() {
        val verb = schemaOf<NullableKinds>().property("verb")
        assertEquals(listOf("string", "null"), verb.strings("type"))
        assertEquals(listOf(JsonPrimitive("GET"), JsonPrimitive("POST"), JsonNull), (verb.getValue("enum") as JsonArray).toList())
    }

    @Test
    fun `a nullable sealed value gains a null variant`() {
        val variants = schemaOf<NullableKinds>().property("shape").variants()
        assertEquals("null", variants.last().string("type"))
        assertEquals(3, variants.size)
    }

    @Test
    fun `a nullable value class around a nullable sealed value gains one null variant`() {
        val variants = schemaOf<HasNullableShapeHolder>().property("holder").variants()
        assertEquals(1, variants.count { it["type"] == JsonPrimitive("null") })
    }

    @Test
    fun `an output of a format that writes the discriminator on every object pins it on every class`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS }
        val schema = outputSchemaOf<Optionality>(json)
        assertEquals(serializer<Optionality>().descriptor.serialName, schema.property("type").string("const"))
        assertEquals(listOf("type", "requiredHere"), schema.strings("required"))
    }

    private inline fun <reified T> outputSchemaOf(json: Json): JsonObject = serializer<T>().descriptor.toJsonSchema(json, describesOutput = true)

    @Test
    fun `a nullable class in an output pins the discriminator to the class's own serial name`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS }
        val optionality = outputSchemaOf<NullableHolder>(json).property("optionality")
        assertEquals(serializer<Optionality>().descriptor.serialName, optionality.property("type").string("const"))
    }

    @Test
    fun `a parameter of a format that writes the discriminator on every object leaves it off every class`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS }
        val schema = schemaOf<Optionality>(json)
        assertEquals(listOf("requiredHere", "optionalHere"), schema.obj("properties").keys.toList())
        assertEquals(listOf("requiredHere"), schema.strings("required"))
    }

    @Test
    fun `a sealed base's discriminator replaces the one its subclass carries on its own`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS }
        val circle = outputSchemaOf<Drawing>(json).property("shape").variants().single { it.property("kind").string("const") == "circle" }
        assertEquals(listOf("kind", "radius"), circle.strings("required"))
        assertEquals(listOf("kind", "radius"), circle.obj("properties").keys.toList())
    }

    @Test
    fun `maps and nested lists keep their element schemas`() {
        val schema = schemaOf<Nested>()
        assertEquals("integer", schema.property("counts").obj("additionalProperties").string("type"))
        assertEquals("string", schema.property("rows").obj("items").obj("items").string("type"))
    }

    @Test
    fun `a value class is transparent, showing its underlying type`() {
        assertEquals("string", schemaOf<HasValueClass>().property("id").string("type"))
    }

    @Test
    fun `a self-referencing type stops recursing at the second visit`() {
        val child = schemaOf<Node>().property("children").obj("items")
        assertEquals("object", child.string("type"))
        assertNull(child["properties"])
    }

    @Test
    fun `a JsonClassDiscriminator overrides the discriminator key of every variant`() {
        val variants = schemaOf<Shape>().variants()
        assertEquals(listOf("circle", "nothing"), variants.map { it.property("kind").string("const") })
        variants.forEach { assertEquals("kind", it.strings("required").first()) }
    }

    private fun JsonObject.variants(): List<JsonObject> = (getValue("oneOf") as JsonArray).map { it as JsonObject }

    @Test
    fun `a sealed variant with no properties still requires the discriminator`() {
        val nothing = schemaOf<Shape>().variants().single { it.property("kind").string("const") == "nothing" }
        assertEquals(listOf("kind"), nothing.strings("required"))
        assertEquals(listOf("kind"), nothing.obj("properties").keys.toList())
    }

    @Test
    fun `a class-level McpDescription describes its sealed variant`() {
        val circle = schemaOf<Shape>().variants().single { it.property("kind").string("const") == "circle" }
        assertEquals("A circle.", circle.string("description"))
    }

    @Test
    fun `a contextual type is described by the serializer the format's module registers`() {
        val json = Json(from = DefaultArgumentJson) { serializersModule = SerializersModule { contextual(Opaque::class, OpaqueAsStringSerializer) } }
        assertEquals("string", schemaOf<HasContextual>(json).property("value").string("type"))
    }

    @Test
    fun `a contextual type registered through a provider of its type arguments' serializers admits any value`() {
        val json = Json(from = DefaultArgumentJson) { serializersModule = SerializersModule { contextual(Box::class) { args -> BoxSerializer(args[0]) } } }
        assertEquals(JsonObject(emptyMap()), schemaOf<HasBox>(json).property("box"))
    }

    @Test
    fun `a map keyed by a contextual type is an object when its provider gives a primitive without type arguments, as the format writes it`() {
        val json = Json(from = DefaultArgumentJson) { serializersModule = SerializersModule { contextual(Box::class) { BoxSerializer(String.serializer()) } } }

        assertEquals("object", schemaOf<HasBoxKeys>(json).property("byBox").string("type"))
        assertIs<JsonObject>(json.encodeToJsonElement(HasBoxKeys(mapOf(Box("key") to 1))).jsonObject["byBox"])
    }

    @Test
    fun `a map keyed by a contextual type whose provider needs type arguments admits any value`() {
        val json = Json(from = DefaultArgumentJson) { serializersModule = SerializersModule { contextual(Box::class) { args -> BoxSerializer(args[0]) } } }
        assertEquals(JsonObject(emptyMap()), schemaOf<HasBoxKeys>(json).property("byBox"))
    }

    @Test
    fun `a contextual type with nothing registered admits any value`() {
        assertEquals(JsonObject(emptyMap()), schemaOf<HasContextual>().property("value"))
    }

    @Test
    fun `a sealed type whose descriptor lists no subclasses admits any value`() {
        assertEquals(JsonObject(emptyMap()), schemaOf<HasContentChosen>().property("payload"))
    }

    @Test
    fun `an open polymorphic type is advertised as an unconstrained object`() {
        val schema = PolymorphicSerializer(OpenBase::class).descriptor.toJsonSchema(DefaultArgumentJson, describesOutput = false)
        assertEquals("object", schema.string("type"))
        assertNull(schema["oneOf"])
    }

    @Test
    fun `the format's class discriminator is used when the type does not pin one`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminator = "@case" }
        val variants = schemaOf<Payload>(json).variants()
        assertEquals(listOf("text"), variants.map { it.property("@case").string("const") })
    }

    @Test
    fun `a type-level JsonClassDiscriminator still wins over the format's`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminator = "@case" }
        val variants = schemaOf<Shape>(json).variants()
        variants.forEach { assertEquals("kind", it.strings("required").first()) }
    }

    @Test
    fun `ClassDiscriminatorMode NONE drops the discriminator from every variant and lets any of them match`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.NONE }
        val schema = schemaOf<Payload>(json)
        assertNull(schema["oneOf"])
        val variants = (schema.getValue("anyOf") as JsonArray).map { it as JsonObject }
        assertEquals(listOf("body"), variants.single().obj("properties").keys.toList())
    }

    @Test
    fun `a nullable sealed value of a format without discriminators gains a null variant too`() {
        val json = Json(from = DefaultArgumentJson) { classDiscriminatorMode = ClassDiscriminatorMode.NONE }
        val variants = (schemaOf<NullableKinds>(json).property("shape").getValue("anyOf") as JsonArray).map { it as JsonObject }
        assertEquals("null", variants.last().string("type"))
        assertEquals(3, variants.size)
    }

    @Test
    fun `the format's naming strategy renames properties and the required list`() {
        val json = Json(from = DefaultArgumentJson) { namingStrategy = JsonNamingStrategy.SnakeCase }
        val schema = schemaOf<Optionality>(json)
        assertEquals(listOf("required_here", "optional_here"), schema.obj("properties").keys.toList())
        assertEquals(listOf("required_here"), schema.strings("required"))
    }

    @Serializable
    private data class Primitives(val text: String, val letter: Char, val count: Int, val size: Long, val ratio: Double, val flag: Boolean)

    @Serializable
    private data class Optionality(val requiredHere: String?, val optionalHere: String? = null)

    /** A sealed type that pins no discriminator of its own, so the format's is used. */
    @Serializable
    private sealed interface Payload {
        @Serializable
        @SerialName("text")
        data class Text(val body: String) : Payload
    }

    @Serializable
    private data class Node(val name: String, val children: List<Node> = emptyList())

    @Serializable
    @JvmInline
    private value class RuleId(val value: String)

    @Serializable
    private data class HasValueClass(val id: RuleId)

    @Serializable
    @JvmInline
    private value class ShapeHolder(val shape: Shape?)

    @Serializable
    private data class HasNullableShapeHolder(val holder: ShapeHolder?)

    @Serializable
    private data class Nested(val counts: Map<String, Int>, val rows: List<List<String>>)

    @Serializable
    @JsonClassDiscriminator("kind")
    private sealed interface Shape {
        @Serializable
        @SerialName("circle")
        @McpDescription("A circle.")
        data class Circle(val radius: Double) : Shape

        @Serializable
        @SerialName("nothing")
        data object Nothing : Shape
    }

    @Serializable
    private abstract class OpenBase

    @Serializable
    private enum class Verb { GET, POST }

    @Serializable
    private data class NullableKinds(val verb: Verb?, val shape: Shape?)

    @Serializable
    private data class Drawing(val shape: Shape)

    @Serializable
    private data class NullableHolder(val optionality: Optionality?)

    private class Opaque

    private object OpaqueAsStringSerializer : KSerializer<Opaque> {
        override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("test.Opaque", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: Opaque) = encoder.encodeString("opaque")
        override fun deserialize(decoder: Decoder): Opaque = Opaque().also { decoder.decodeString() }
    }

    @Serializable
    private data class HasContextual(@Contextual val value: Opaque)

    private class Box<T>(val content: T)

    private class BoxSerializer<T>(private val contentSerializer: KSerializer<T>) : KSerializer<Box<T>> {
        override val descriptor: SerialDescriptor = contentSerializer.descriptor
        override fun serialize(encoder: Encoder, value: Box<T>) = encoder.encodeSerializableValue(contentSerializer, value.content)
        override fun deserialize(decoder: Decoder): Box<T> = Box(decoder.decodeSerializableValue(contentSerializer))
    }

    @Serializable
    private data class HasBox(@Contextual val box: Box<String>)

    @Serializable
    private data class HasBoxKeys(val byBox: Map<@Contextual Box<String>, Int>)

    private object ContentChosenSerializer : JsonContentPolymorphicSerializer<Payload>(Payload::class) {
        override fun selectDeserializer(element: JsonElement) = Payload.Text.serializer()
    }

    @Serializable
    private data class HasContentChosen(@Serializable(with = ContentChosenSerializer::class) val payload: Payload)
}
