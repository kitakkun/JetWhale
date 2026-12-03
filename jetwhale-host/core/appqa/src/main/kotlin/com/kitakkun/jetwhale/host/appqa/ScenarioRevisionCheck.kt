package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Checks that a supervisor's revision of a scenario changes only how an item is reached: its
 * selectors, timeouts and inserted navigation steps. What it does (each `do`), what it waits for
 * (each `until`), what it checks (`expect`), where that came from (`source`), where it starts
 * (`given`) and whether it runs at all (`requires`, `skip`) stay as written, as do the items
 * themselves.
 */
class ScenarioRevisionCheck {
    fun problemsOf(original: JsonElement, revised: JsonElement): List<DocumentProblem> {
        val originalItems = itemsById(original)
        val revisedItems = itemsById(revised)
        val added = revisedItems.keys - originalItems.keys
        val removed = originalItems.keys - revisedItems.keys
        return added.map { DocumentProblem("/items", "a revision cannot add item '$it'") } +
            removed.map { DocumentProblem("/items", "a revision cannot remove item '$it'") } +
            (originalItems.keys intersect revisedItems.keys).flatMap { id -> itemProblems(id, originalItems.getValue(id), revisedItems.getValue(id)) }
    }

    private fun itemProblems(id: String, original: IndexedItem, revised: IndexedItem): List<DocumentProblem> = buildList {
        UNREVISABLE_ITEM_KEYS.filter { original.item[it] != revised.item[it] }.forEach { key ->
            add(DocumentProblem("/items/${revised.index}/$key", "a revision cannot change '$key' of item '$id'"))
        }
        if (expectationsOf(original) != expectationsOf(revised)) {
            add(DocumentProblem("/items/${revised.index}/steps", "a revision cannot change, add or remove an 'expect' of item '$id'; report a wrong expectation as disputed instead"))
        }
        if (!keepsOriginalPartsInOrder(original, revised, IndexedItem::waitedForBy)) {
            add(DocumentProblem("/items/${revised.index}/steps", "a revision cannot change what an 'until' of item '$id' waits for, only its selector; an inserted step without 'expect' may wait for something new"))
        }
        if (!keepsOriginalPartsInOrder(original, revised, IndexedItem::actionOf)) {
            add(DocumentProblem("/items/${revised.index}/steps", "a revision cannot remove or change an action ('do') of item '$id', only its selector; an inserted step without 'expect' may act"))
        }
    }

    /**
     * Each part [partOf] takes from an original step, such as what its `until` waits for, has to
     * appear in the revision in the same order. Any other such part in the revision must belong to an
     * inserted step with no `expect`.
     */
    private fun keepsOriginalPartsInOrder(original: IndexedItem, revised: IndexedItem, partOf: IndexedItem.(JsonObject) -> JsonElement?): Boolean {
        val originalParts = original.steps.mapNotNull { original.partOf(it) }
        var matchedPartCount = 0
        for (step in revised.steps) {
            val part = revised.partOf(step) ?: continue
            when {
                matchedPartCount < originalParts.size && part == originalParts[matchedPartCount] -> matchedPartCount++
                step["expect"] != null -> return false
            }
        }
        return matchedPartCount == originalParts.size
    }

    /** @property defaultActor The actor a step that names none runs on: the scenario's only actor, else [DEFAULT_ACTOR]. */
    private class IndexedItem(val index: Int, val item: JsonObject, val defaultActor: JsonPrimitive) {
        val steps: List<JsonObject> get() = (item["steps"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

        /** [condition] with the actor it is checked on spelled out: when it names none, [step]'s actor. */
        fun conditionWithActorOf(step: JsonObject, condition: JsonElement): JsonElement = if (condition is JsonObject && "on" !in condition) JsonObject(condition + ("on" to (step["on"] ?: defaultActor))) else condition

        /**
         * What [step]'s action does and on which actor, with its node selector left out, whether the
         * action's own or a tap's; null when it has none. A tap at fixed coordinates keeps them.
         */
        fun actionOf(step: JsonObject): JsonElement? = step["do"]?.let { action ->
            if (action is JsonObject) {
                val tap = action["tap"]
                val actionWithoutSelector = if (tap is JsonObject) action + ("tap" to JsonObject(tap - "node")) else action - "node"
                JsonObject(actionWithoutSelector + ("on" to (step["on"] ?: defaultActor)))
            } else {
                action
            }
        }

        /** What [step]'s `until` waits for, with its node selector left out; null when it has none. */
        fun waitedForBy(step: JsonObject): JsonElement? = step["until"]?.let { conditionWithActorOf(step, it) }?.let { until -> if (until is JsonObject) JsonObject(until - "node") else until }
    }

    private fun itemsById(document: JsonElement): Map<String, IndexedItem> {
        val defaultActor = JsonPrimitive(((document as? JsonObject)?.get("actors") as? JsonObject)?.keys?.singleOrNull() ?: DEFAULT_ACTOR)
        return ((document as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapIndexedNotNull { index, element ->
            val item = element as? JsonObject ?: return@mapIndexedNotNull null
            ((item["id"] as? JsonPrimitive)?.content ?: return@mapIndexedNotNull null) to IndexedItem(index, item, defaultActor)
        }.toMap()
    }

    /**
     * Each expectation with the actor it checks spelled out, since one that names none checks its step's
     * actor; so does an op, when it calls a tool.
     */
    private fun expectationsOf(indexedItem: IndexedItem): List<JsonElement> = indexedItem.steps.flatMap { step ->
        (step["expect"] as? JsonArray).orEmpty().map { indexedItem.conditionWithActorOf(step, it) }
    }
}

private val UNREVISABLE_ITEM_KEYS = listOf("source", "given", "requires", "skip")
