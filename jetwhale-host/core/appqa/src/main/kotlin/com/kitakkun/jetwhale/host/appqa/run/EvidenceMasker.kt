package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MASK = "***"

/**
 * Masks what a run writes down: the secrets it resolved, the config's header names, JSON keys and
 * JSON Pointers, and its patterns. Masking cannot be turned off.
 *
 * A string that holds JSON, such as an HTTP body, is masked as JSON and written back as text. Secrets
 * and patterns are masked in JSON keys as well as values; the config's names and JSON Pointers are
 * matched against the keys as they were.
 */
class EvidenceMasker(
    private val rules: MaskingRules,
    private val secrets: () -> List<String>,
) {
    fun maskText(text: String): String {
        var masked = text
        secrets().forEach { secret -> if (secret.isNotEmpty()) masked = masked.replace(secret, MASK) }
        rules.patterns.forEach { pattern -> masked = pattern.replace(masked, MASK) }
        return masked
    }

    /**
     * @param providerId The provider the JSON came from, which selects the config's JSON Pointers
     *   written as `providerId#/pointer`.
     */
    fun maskJson(element: JsonElement, providerId: String?): JsonElement {
        val pointers = rules.jsonPointers.mapNotNull { rule ->
            val provider = rule.substringBefore('#', missingDelimiterValue = "")
            rule.substringAfter('#').takeIf { provider.isEmpty() || provider == providerId }
        }.toSet()
        return mask(element, "", pointers)
    }

    private fun mask(element: JsonElement, at: String, pointers: Set<String>): JsonElement {
        if (at in pointers) return JsonPrimitive(MASK)
        return when (element) {
            is JsonObject -> maskEntries(element) { key, value ->
                val childAt = "$at/${pointerTokenOf(key)}"
                when {
                    key in rules.jsonFields || childAt in pointers -> JsonPrimitive(MASK)
                    key == "headers" && value is JsonObject -> maskHeaders(value, childAt, pointers)
                    else -> mask(value, childAt, pointers)
                }
            }

            is JsonArray -> JsonArray(element.mapIndexed { index, value -> mask(value, "$at/$index", pointers) })

            is JsonPrimitive -> when {
                element.isString -> JsonPrimitive(maskStringValue(element.content))
                else -> maskText(element.content).let { masked -> if (masked == element.content) element else JsonPrimitive(masked) }
            }
        }
    }

    private fun maskHeaders(headers: JsonObject, at: String, pointers: Set<String>): JsonObject = maskEntries(headers) { name, value ->
        if (name.lowercase() in rules.headers) JsonPrimitive(MASK) else mask(value, "$at/${pointerTokenOf(name)}", pointers)
    }

    /**
     * [jsonObject] with each key masked as text and each value as [maskValue] gives it for the key as it
     * was. A masked key that another entry already took gets a `#2`, `#3`… suffix, so no entry is lost.
     */
    private fun maskEntries(jsonObject: JsonObject, maskValue: (key: String, value: JsonElement) -> JsonElement): JsonObject {
        val maskedEntries = linkedMapOf<String, JsonElement>()
        jsonObject.forEach { (key, value) ->
            val maskedKey = maskText(key)
            var freeKey = maskedKey
            var suffix = 2
            while (freeKey in maskedEntries) freeKey = "$maskedKey#${suffix++}"
            maskedEntries[freeKey] = maskValue(key, value)
        }
        return JsonObject(maskedEntries)
    }

    private fun maskStringValue(text: String): String {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            if (parsed != null) return mask(parsed, "", emptySet()).toString()
        }
        return maskText(text)
    }
}

private fun pointerTokenOf(key: String): String = key.replace("~", "~0").replace("/", "~1")
