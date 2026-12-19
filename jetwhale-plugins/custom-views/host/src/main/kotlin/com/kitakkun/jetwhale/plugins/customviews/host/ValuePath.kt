package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** Where a path starts: `$data`, `$local`, `$.` (the current item) or `$params`. */
internal enum class PathRoot(val prefix: String) {
    DATA("\$data"),
    LOCAL("\$local"),
    ITEM("\$"),
    PARAMS("\$params"),
}

internal sealed interface PathStep {
    data class Field(val name: String) : PathStep

    data class Index(val index: Int) : PathStep
}

/**
 * A binding path such as `$data.users.items[0].name`.
 *
 * @property name The data source, local value or parameter the path starts from; null for `$.`.
 * @property steps The fields and indexes selected after [name], or after the current item for `$.`.
 */
internal data class ValuePath(
    val root: PathRoot,
    val name: String?,
    val steps: List<PathStep>,
    val text: String,
) {
    companion object {
        /** Parses [text], which starts with a single `$`, or explains why it is not a path. */
        fun parse(text: String): ParsedPath {
            val root = when {
                text == "\$." || text.startsWith("\$.") -> PathRoot.ITEM
                else -> PathRoot.entries.firstOrNull { it != PathRoot.ITEM && (text == it.prefix || text.startsWith(it.prefix + ".") || text.startsWith(it.prefix + "[")) }
            } ?: return ParsedPath.Invalid("'$text' is not a path; a path starts with \$data., \$local., \$params. or \$. (write \$\$ for a literal \$)")
            val rest = if (root == PathRoot.ITEM) text.removePrefix("\$.") else text.removePrefix(root.prefix)
            val steps = parseSteps(if (root == PathRoot.ITEM || rest.isEmpty()) rest else rest.removePrefix("."), allowsLeadingIndex = root == PathRoot.ITEM)
                ?: return ParsedPath.Invalid("'$text' is not a valid path; select fields with .name and items with [index]")
            if (root == PathRoot.ITEM) return ParsedPath.Valid(ValuePath(root, name = null, steps = steps, text = text))
            val name = (steps.firstOrNull() as? PathStep.Field)?.name
                ?: return ParsedPath.Invalid("'$text' names no ${root.prefix} value; write ${root.prefix}.<name>")
            return ParsedPath.Valid(ValuePath(root, name = name, steps = steps.drop(1), text = text))
        }

        private fun parseSteps(text: String, allowsLeadingIndex: Boolean): List<PathStep>? {
            val steps = mutableListOf<PathStep>()
            var position = 0
            var expectField = !text.startsWith("[")
            if (text.isEmpty()) return steps
            if (!allowsLeadingIndex && text.startsWith("[")) return null
            while (position < text.length) {
                if (expectField) {
                    val end = text.indexOfAny(charArrayOf('.', '['), position).let { if (it < 0) text.length else it }
                    val field = text.substring(position, end)
                    if (field.isEmpty() || field.any(Char::isWhitespace)) return null
                    steps += PathStep.Field(field)
                    position = end
                } else {
                    val end = text.indexOf(']', position)
                    if (end < 0) return null
                    steps += PathStep.Index(text.substring(position + 1, end).toIntOrNull()?.takeIf { it >= 0 } ?: return null)
                    position = end + 1
                }
                if (position >= text.length) break
                when (text[position]) {
                    '.' -> {
                        position++
                        expectField = true
                        if (position >= text.length) return null
                    }

                    '[' -> expectField = false

                    else -> return null
                }
            }
            return steps
        }
    }
}

internal sealed interface ParsedPath {
    data class Valid(val path: ValuePath) : ParsedPath

    data class Invalid(val reason: String) : ParsedPath
}

/** What a prop's JSON value means: a literal, a path, or text that looks like a path but is not one. */
internal sealed interface PropValue {
    data class Literal(val value: JsonElement) : PropValue

    data class Bound(val path: ValuePath) : PropValue

    data class BadPath(val reason: String) : PropValue
}

/** A string that starts with `$` is a path, and `$$` starts a literal string that begins with `$`. */
internal fun JsonElement.toPropValue(): PropValue {
    val text = (this as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return PropValue.Literal(this)
    if (!text.startsWith("$")) return PropValue.Literal(this)
    if (text.startsWith("\$\$")) return PropValue.Literal(JsonPrimitive(text.substring(1)))
    return when (val parsed = ValuePath.parse(text)) {
        is ParsedPath.Valid -> PropValue.Bound(parsed.path)
        is ParsedPath.Invalid -> PropValue.BadPath(parsed.reason)
    }
}

/** Selects [steps] from this value; null when a field or an index is not there. */
internal fun JsonElement?.select(steps: List<PathStep>): JsonElement? = steps.fold(this) { value, step ->
    when (step) {
        is PathStep.Field -> (value as? JsonObject)?.get(step.name)
        is PathStep.Index -> (value as? JsonArray)?.getOrNull(step.index)
    } ?: return null
}

/** `null`, `false`, `0`, `""`, `[]`, `{}` and a missing value are false; everything else is true. */
internal fun JsonElement?.isTruthy(): Boolean = when (this) {
    null, is JsonNull -> false

    is JsonArray -> isNotEmpty()

    is JsonObject -> isNotEmpty()

    is JsonPrimitive -> when {
        isString -> content.isNotEmpty()
        booleanOrNull != null -> booleanOrNull == true
        else -> doubleOrNull?.let { it != 0.0 } ?: true
    }
}

/** The text a component shows for a value: a string as it is, anything else as compact JSON. */
internal fun JsonElement?.toDisplayText(): String = when (this) {
    null, is JsonNull -> ""
    is JsonPrimitive -> content
    else -> toString()
}

/** A short name for the JSON type of a value, for messages. */
internal fun JsonElement?.jsonTypeName(): String = when (this) {
    null -> "nothing"

    is JsonNull -> "null"

    is JsonArray -> "an array"

    is JsonObject -> "an object"

    is JsonPrimitive -> when {
        isString -> "a string"
        booleanOrNull != null -> "a boolean"
        else -> "a number"
    }
}
