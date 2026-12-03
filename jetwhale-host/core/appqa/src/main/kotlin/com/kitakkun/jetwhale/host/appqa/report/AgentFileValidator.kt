package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.FileProblem
import com.kitakkun.jetwhale.host.appqa.config.FINDING_CATEGORIES
import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.json.JsonDocumentReader
import com.kitakkun.jetwhale.host.appqa.json.pointer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Checks the files the evaluator, the judge and the orchestrator write into a run directory against
 * their formats and the run: every key known, every required key there, each value of a fixed list one
 * of its values, and each item id one the run has. The report folds in what it can read regardless;
 * the problems are for the agent that wrote the file to fix.
 *
 * @param runItemIds The run's items, as `scenario/item`.
 */
class AgentFileValidator(private val runItemIds: Set<String>) {
    fun problemsIn(runDirectory: Path): List<FileProblem> = problemsOf(runDirectory.resolve(EVALUATION_FILE_NAME)) { checkEvaluation(it) } +
        problemsOf(runDirectory.resolve(JUDGMENT_FILE_NAME)) { checkJudgment(it) } +
        problemsOf(runDirectory.resolve(DISPUTES_FILE_NAME)) { checkDisputes(it) }

    private fun problemsOf(file: Path, checkDocument: JsonDocumentReader.(JsonObject) -> Unit): List<FileProblem> {
        if (!file.isRegularFile()) return emptyList()
        val document = try {
            Json.parseToJsonElement(Files.readString(file))
        } catch (e: SerializationException) {
            return listOf(FileProblem(file.toString(), DocumentProblem("", "not JSON: ${e.message}")))
        }
        val reader = JsonDocumentReader()
        reader.objectAt(document, "", "the file")?.let { reader.checkDocument(it) }
        return reader.collectedErrors.map { FileProblem(file.toString(), it) }
    }

    private fun JsonDocumentReader.checkEvaluation(root: JsonObject) {
        checkKeys(root, "", setOf("\$schema", "items", "assumptions"))
        arrayAt(root["items"], "/items", "'items'").orEmpty().forEachIndexed { index, element ->
            val at = "/items/$index"
            val item = objectAt(element, at, "an item") ?: return@forEachIndexed
            checkKeys(item, at, setOf("id", "category", "severity", "summary", "basis", "confidence"))
            checkItemId(item, at)
            checkOneOf(item, "category", at, FINDING_CATEGORIES, required = true)
            checkOneOf(item, "severity", at, SEVERITIES, required = false)
            checkOneOf(item, "confidence", at, CONFIDENCES, required = false)
            requiredString(item, "summary", at, what = "a summary")
            val basis = stringList(item, "basis", at)
            if (item["basis"] == null || basis?.isEmpty() == true) addError(pointer(at, "basis"), "a basis names at least one spec section, PR quote, issue, commit or test the decision rests on")
        }
        stringList(root, "assumptions", "")
    }

    private fun JsonDocumentReader.checkJudgment(root: JsonObject) {
        checkKeys(root, "", setOf("\$schema", "summary", "risks", "keptItems"))
        requiredString(root, "summary", "", what = "a summary")
        stringList(root, "risks", "")
        stringList(root, "keptItems", "")
        (root["keptItems"] as? JsonArray).orEmpty().forEachIndexed { index, element ->
            (element as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.let { checkRunHasItem(it.content, "/keptItems/$index") }
        }
    }

    private fun JsonDocumentReader.checkDisputes(root: JsonObject) {
        checkKeys(root, "", setOf("\$schema", "items"))
        if (root["items"] == null) addError("/items", "'items' is required; an empty list when nothing is disputed")
        arrayAt(root["items"], "/items", "'items'").orEmpty().forEachIndexed { index, element ->
            val at = "/items/$index"
            val item = objectAt(element, at, "an item") ?: return@forEachIndexed
            checkKeys(item, at, setOf("id", "reason", "attempt"))
            checkItemId(item, at)
            requiredString(item, "reason", at, what = "the supervisor's reason")
            int(item, "attempt", at)?.let { if (it < 1) addError(pointer(at, "attempt"), "an attempt counts from 1") }
        }
    }

    private fun JsonDocumentReader.checkItemId(item: JsonObject, at: String) {
        val id = requiredString(item, "id", at, what = "the item's id, as scenario/item")
        if (id.isNotEmpty()) checkRunHasItem(id, pointer(at, "id"))
    }

    private fun JsonDocumentReader.checkRunHasItem(id: String, at: String) {
        if (id !in runItemIds) addError(at, "this run has no item '$id'; ids are scenario/item, as run.json lists its items")
    }

    private fun JsonDocumentReader.checkOneOf(parent: JsonObject, key: String, at: String, allowedValues: List<String>, required: Boolean) {
        val value = string(parent, key, at)
        when {
            value == null -> if (required && parent[key] == null) addError(pointer(at, key), "'$key' is required; one of ${allowedValues.joinToString()}")
            value !in allowedValues -> addError(pointer(at, key), "'$value' is not a $key; one of ${allowedValues.joinToString()}")
        }
    }
}

private val SEVERITIES = listOf("blocker", "major", "minor")
private val CONFIDENCES = listOf("high", "medium", "low")
