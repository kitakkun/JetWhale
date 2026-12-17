package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What a prop accepts. Every type but [Choice], [Children], [Child], [ObjectList] and [Object] also accepts a path. */
internal sealed interface PropType {
    data object Text : PropType

    data object Number : PropType

    data object Bool : PropType

    /** A `visible` or `enabled` value: true, false, a path read by truthiness, `{"not": …}` or `{"equals": [a, b]}`. */
    data object Condition : PropType

    /** Any JSON value. */
    data object Value : PropType

    /** A `$local.<name>` path that an input writes back to. */
    data object LocalTarget : PropType

    /** An action, a list of actions, or a `$params` path to an action parameter. */
    data object Action : PropType

    data object Child : PropType

    data object Children : PropType

    /** One of [values], written literally. */
    data class Choice(val values: List<String>) : PropType

    /** One of [values], written literally or read from a path, which is checked when it is shown. */
    data class ChoiceOrPath(val values: List<String>) : PropType

    /** An array of objects, each with [fields]. */
    data class ObjectList(val fields: List<PropSpec>) : PropType

    /** An object with [fields]. */
    data class Object(val fields: List<PropSpec>) : PropType
}

/**
 * @property perItem The prop is evaluated once per item of a repeating component, where `$.` is that item.
 */
internal data class PropSpec(
    val name: String,
    val type: PropType,
    val required: Boolean,
    val description: String,
    val perItem: Boolean,
)

/**
 * A component a view can use.
 *
 * @property itemsPropName For a component that repeats, the prop holding the array it repeats over.
 * @property fillsSpace The component takes the space its parent leaves rather than its content's size.
 */
internal data class ComponentSpec(
    val name: String,
    val description: String,
    val props: List<PropSpec>,
    val itemsPropName: String?,
    val fillsSpace: Boolean,
) {
    fun prop(name: String): PropSpec? = props.firstOrNull { it.name == name }
}

/** The JSON Schema of a component's props, with `x-binding`, `x-condition`, `x-action` and `x-perItem` marking what is not plain JSON. */
internal fun ComponentSpec.propsSchema(): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        put("type", buildJsonObject { put("const", name) })
        props.forEach { put(it.name, it.schema()) }
    }
    putJsonArray("required") {
        add("type")
        props.filter(PropSpec::required).forEach { add(it.name) }
    }
}

private fun PropSpec.schema(): JsonObject = buildJsonObject {
    when (val type = type) {
        is PropType.Text -> put("type", "string")

        is PropType.Number -> put("type", "number")

        is PropType.Bool -> put("type", "boolean")

        is PropType.Condition -> {
            put("type", "boolean")
            put("x-condition", true)
        }

        is PropType.Value -> Unit

        is PropType.LocalTarget -> {
            put("type", "string")
            put("pattern", "^\\\$local\\.[^.\\[]+\$")
        }

        is PropType.Action -> put("x-action", true)

        is PropType.Child -> put("x-component", true)

        is PropType.Children -> {
            put("type", "array")
            putJsonObject("items") { put("x-component", true) }
        }

        is PropType.Choice -> {
            put("type", "string")
            putJsonArray("enum") { type.values.forEach { add(it) } }
        }

        is PropType.ChoiceOrPath -> {
            put("type", "string")
            putJsonArray("x-values") { type.values.forEach { add(it) } }
        }

        is PropType.ObjectList -> {
            put("type", "array")
            put("items", fieldsSchema(type.fields))
        }

        is PropType.Object -> fieldsSchema(type.fields).forEach { (key, value) -> put(key, value) }
    }
    if (type.acceptsPath) put("x-binding", true)
    if (perItem) put("x-perItem", true)
    put("description", description)
}

private fun fieldsSchema(fields: List<PropSpec>): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") { fields.forEach { put(it.name, it.schema()) } }
    putJsonArray("required") { fields.filter(PropSpec::required).forEach { add(it.name) } }
}

/** Whether a prop of this type can be a path. */
internal val PropType.acceptsPath: Boolean
    get() = when (this) {
        is PropType.Text, is PropType.Number, is PropType.Bool, is PropType.Condition, is PropType.Value, is PropType.LocalTarget, is PropType.ChoiceOrPath -> true
        is PropType.Action, is PropType.Child, is PropType.Children, is PropType.Choice, is PropType.ObjectList, is PropType.Object -> false
    }
