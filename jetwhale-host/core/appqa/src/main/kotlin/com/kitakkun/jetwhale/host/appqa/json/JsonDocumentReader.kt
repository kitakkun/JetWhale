package com.kitakkun.jetwhale.host.appqa.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** One problem in a JSON document, located by a JSON Pointer into it. */
@Serializable
data class DocumentProblem(val at: String, val message: String)

/**
 * Reads a JSON document into typed values while collecting every problem it finds, instead of
 * stopping at the first: an agent that wrote the document fixes them all in one pass.
 */
class JsonDocumentReader {
    val collectedErrors: List<DocumentProblem>
        field = mutableListOf()

    val collectedWarnings: List<DocumentProblem>
        field = mutableListOf()

    fun addError(at: String, message: String) {
        collectedErrors += DocumentProblem(at, message)
    }

    fun addWarning(at: String, message: String) {
        collectedWarnings += DocumentProblem(at, message)
    }

    /** Reports every key of [element] outside [known], with the closest known key when one is near. */
    fun checkKeys(element: JsonObject, at: String, known: Set<String>) {
        element.keys.filterNot(known::contains).forEach { key ->
            val suggestion = known.minByOrNull { editDistance(it, key) }?.takeIf { editDistance(it, key) <= 2 }
            addError(pointer(at, key), "unknown key '$key'" + (suggestion?.let { "; did you mean '$it'?" } ?: ""))
        }
    }

    fun objectAt(element: JsonElement?, at: String, what: String): JsonObject? = when (element) {
        null -> null
        is JsonObject -> element
        else -> null.also { addError(at, "$what is an object") }
    }

    fun arrayAt(element: JsonElement?, at: String, what: String): JsonArray? = when (element) {
        null -> null
        is JsonArray -> element
        else -> null.also { addError(at, "$what is an array") }
    }

    fun string(parent: JsonObject, key: String, at: String): String? {
        val value = parent[key] ?: return null
        if (value is JsonPrimitive && value.isString) return value.content
        addError(pointer(at, key), "'$key' is a string")
        return null
    }

    /**
     * Reads a string that has to be there and not be blank. A missing one is reported and read as
     * empty: a document with errors is never used, so the placeholder never escapes.
     */
    fun requiredString(parent: JsonObject, key: String, at: String, what: String): String {
        val value = string(parent, key, at)
        if (value.isNullOrBlank() && (parent[key] == null || value != null)) addError(pointer(at, key), "$what is required")
        return value.orEmpty()
    }

    fun int(parent: JsonObject, key: String, at: String): Int? {
        val value = parent[key] ?: return null
        val number = (value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
        if (number == null) addError(pointer(at, key), "'$key' is a whole number")
        return number
    }

    fun long(parent: JsonObject, key: String, at: String): Long? {
        val value = parent[key] ?: return null
        val number = (value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull
        if (number == null) addError(pointer(at, key), "'$key' is a whole number")
        return number
    }

    fun boolean(parent: JsonObject, key: String, at: String): Boolean? {
        val value = parent[key] ?: return null
        val flag = (value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
        if (flag == null) addError(pointer(at, key), "'$key' is true or false")
        return flag
    }

    fun stringList(parent: JsonObject, key: String, at: String): List<String>? {
        val array = arrayAt(parent[key], pointer(at, key), "'$key'") ?: return null
        return array.mapIndexedNotNull { index, entry ->
            if (entry is JsonPrimitive && entry.isString) {
                entry.content
            } else {
                null.also { addError(pointer(pointer(at, key), index.toString()), "each entry of '$key' is a string") }
            }
        }
    }

    /** Checks `formatVersion`: a document in another version is migrated, never read as is. */
    fun checkFormatVersion(root: JsonObject) {
        val version = int(root, "formatVersion", "")
        when {
            root["formatVersion"] == null -> addError("/formatVersion", "'formatVersion' is required; this host reads version $FORMAT_VERSION")

            version != null && version != FORMAT_VERSION -> addError(
                "/formatVersion",
                "this file is format version $version and this host reads version $FORMAT_VERSION; run the app-qa-setup skill again to migrate it",
            )
        }
    }
}

/** The version of the scenario and config formats this host reads. */
const val FORMAT_VERSION = 1

/** Appends [token] to the JSON Pointer [base], escaping it as RFC 6901 requires. */
fun pointer(base: String, token: String): String = "$base/${token.replace("~", "~0").replace("/", "~1")}"

private fun editDistance(a: String, b: String): Int {
    val previous = IntArray(b.length + 1) { it }
    val current = IntArray(b.length + 1)
    for (i in 1..a.length) {
        current[0] = i
        for (j in 1..b.length) {
            val substitution = previous[j - 1] + if (a[i - 1].equals(b[j - 1], ignoreCase = true)) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
        }
        current.copyInto(previous)
    }
    return previous[b.length]
}
