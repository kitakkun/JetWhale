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
 * (each `until`) and what it checks (each `expect`: its kind of condition and every value it expects)
 * stay as written and in the order they run; only the node an `expect` looks at may be selected
 * differently, except for one that expects the node `absent`, whose selector is what it expects gone.
 * So do where that came from (`source`), where it starts (`given`), whether it runs at all
 * (`requires`, `skip`), the items themselves and the scenario's `actors`, which say which app and
 * device each actor drives.
 */
class ScenarioRevisionCheck {
    fun problemsOf(original: JsonElement, revised: JsonElement): List<DocumentProblem> {
        val originalItems = itemsById(original)
        val revisedItems = itemsById(revised)
        val added = revisedItems.keys - originalItems.keys
        val removed = originalItems.keys - revisedItems.keys
        val actorsProblem = DocumentProblem("/actors", "a revision cannot change 'actors': which app or device an actor drives is the project's setting, so a wrong binding is fixed in config.json or the committed scenario")
            .takeIf { (original as? JsonObject)?.get("actors") != (revised as? JsonObject)?.get("actors") }
        return listOfNotNull(actorsProblem) +
            added.map { DocumentProblem("/items", "a revision cannot add item '$it'") } +
            removed.map { DocumentProblem("/items", "a revision cannot remove item '$it'") } +
            (originalItems.keys intersect revisedItems.keys).flatMap { id -> itemProblems(id, originalItems.getValue(id), revisedItems.getValue(id)) }
    }

    /** The ids of the items [revised] changes in any way from [original], a selector alone included. */
    fun changedItemIds(original: JsonElement, revised: JsonElement): List<String> {
        val originalItems = itemsById(original)
        return itemsById(revised).filter { (id, revisedItem) -> originalItems[id]?.item != revisedItem.item }.keys.toList()
    }

    private fun itemProblems(id: String, original: IndexedItem, revised: IndexedItem): List<DocumentProblem> = UNREVISABLE_ITEM_KEYS.filter { original.item[it] != revised.item[it] }.map { key ->
        DocumentProblem("/items/${revised.index}/$key", "a revision cannot change '$key' of item '$id'")
    } + stepProblems(id, original, revised)

    /** What the revision changed in the item's actions, waits and expectations; a change of their order only when nothing else changed. */
    private fun stepProblems(id: String, original: IndexedItem, revised: IndexedItem): List<DocumentProblem> {
        val at = "/items/${revised.index}/steps"
        val changeProblems = listOfNotNull(
            DocumentProblem(at, "a revision cannot change, add or remove an 'expect' of item '$id', only the selector of a node it expects shown; report a wrong expectation as disputed instead")
                .takeIf { expectationsOf(original) != expectationsOf(revised) },
            DocumentProblem(at, "a revision cannot change what an 'until' of item '$id' waits for, only its selector; an inserted step without 'expect' may wait for something new")
                .takeUnless { keepsOriginalPartsInOrder(original, revised, IndexedItem::waitedForBy) },
            DocumentProblem(at, "a revision cannot remove or change an action ('do') of item '$id', only its selector; an inserted step without 'expect' may act")
                .takeUnless { keepsOriginalPartsInOrder(original, revised, IndexedItem::actionOf) },
        )
        return changeProblems.ifEmpty {
            listOfNotNull(
                DocumentProblem(at, "a revision cannot move an 'expect' of item '$id' before or after a 'do' or 'until' it followed or preceded")
                    .takeUnless { keepsOrderOfActionsWaitsAndExpectations(original, revised) },
            )
        }
    }

    /**
     * Each action, wait and expectation of the original keeps its place relative to the others in the
     * revision, so an expectation still checks what follows the same actions.
     */
    private fun keepsOrderOfActionsWaitsAndExpectations(original: IndexedItem, revised: IndexedItem): Boolean {
        val originalParts = original.steps.flatMap(original::orderedPartsOf)
        var matchedPartCount = 0
        revised.steps.flatMap(revised::orderedPartsOf).forEach { part ->
            if (matchedPartCount < originalParts.size && part == originalParts[matchedPartCount]) matchedPartCount++
        }
        return matchedPartCount == originalParts.size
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

        /**
         * What [expectation] of [step] checks and on which actor: its kind of condition and what it
         * expects, with the selector of the node it looks at left out unless it expects that node
         * absent.
         */
        fun checkedBy(step: JsonObject, expectation: JsonElement): JsonElement {
            val condition = conditionWithActorOf(step, expectation)
            val expectsNodeAbsent = condition is JsonObject && condition["absent"] == JsonPrimitive(true)
            return if (condition is JsonObject && "node" in condition && !expectsNodeAbsent) JsonObject(condition + ("node" to JsonObject(emptyMap()))) else condition
        }

        /** [step]'s action, wait and expectations in the order they run, each keyed by its kind. */
        fun orderedPartsOf(step: JsonObject): List<JsonElement> = listOfNotNull(
            actionOf(step)?.let { JsonObject(mapOf("do" to it)) },
            waitedForBy(step)?.let { JsonObject(mapOf("until" to it)) },
        ) + (step["expect"] as? JsonArray).orEmpty().map { JsonObject(mapOf("expect" to checkedBy(step, it))) }
    }

    private fun itemsById(document: JsonElement): Map<String, IndexedItem> {
        val defaultActor = JsonPrimitive(((document as? JsonObject)?.get("actors") as? JsonObject)?.keys?.singleOrNull() ?: DEFAULT_ACTOR)
        return ((document as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapIndexedNotNull { index, element ->
            val item = element as? JsonObject ?: return@mapIndexedNotNull null
            ((item["id"] as? JsonPrimitive)?.content ?: return@mapIndexedNotNull null) to IndexedItem(index, item, defaultActor)
        }.toMap()
    }

    /**
     * What each expectation checks, with the actor it checks spelled out, since one that names none
     * checks its step's actor; so does an op, when it calls a tool.
     */
    private fun expectationsOf(indexedItem: IndexedItem): List<JsonElement> = indexedItem.steps.flatMap { step ->
        (step["expect"] as? JsonArray).orEmpty().map { indexedItem.checkedBy(step, it) }
    }
}

private val UNREVISABLE_ITEM_KEYS = listOf("source", "given", "requires", "skip")
