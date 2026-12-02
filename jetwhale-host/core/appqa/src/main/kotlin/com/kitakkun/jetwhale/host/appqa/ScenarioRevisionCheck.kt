package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Checks that a supervisor's revision of a scenario changes only how an item is reached: its
 * selectors, waits, timeouts and inserted navigation steps. What it checks (`expect`), where that
 * came from (`source`) and where it starts (`given`) stay as written, as do the items themselves.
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
        if (original.item["source"] != revised.item["source"]) add(DocumentProblem("/items/${revised.index}/source", "a revision cannot change 'source' of item '$id'"))
        if (original.item["given"] != revised.item["given"]) add(DocumentProblem("/items/${revised.index}/given", "a revision cannot change 'given' of item '$id'"))
        if (expectationsOf(original.item) != expectationsOf(revised.item)) {
            add(DocumentProblem("/items/${revised.index}/steps", "a revision cannot change, add or remove an 'expect' of item '$id'; report a wrong expectation as disputed instead"))
        }
    }

    private class IndexedItem(val index: Int, val item: JsonObject)

    private fun itemsById(document: JsonElement): Map<String, IndexedItem> = ((document as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapIndexedNotNull { index, element ->
        val item = element as? JsonObject ?: return@mapIndexedNotNull null
        ((item["id"] as? JsonPrimitive)?.content ?: return@mapIndexedNotNull null) to IndexedItem(index, item)
    }.toMap()

    private fun expectationsOf(item: JsonObject): List<JsonElement> = (item["steps"] as? JsonArray).orEmpty().flatMap { step -> ((step as? JsonObject)?.get("expect") as? JsonArray).orEmpty() }
}
