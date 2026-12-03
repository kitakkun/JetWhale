package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * @property keptFiles Each kept item's `scenario/item` id, with the scenario file it went into.
 * @property refusals Each item not kept, by the id it was asked for, with why.
 */
data class ItemKeepingOutcome(val keptFiles: Map<String, Path>, val refusals: Map<String, String>)

/**
 * Keeps items of a run as regression checks in the project's `scenarios/`: each is copied, as the
 * run's copy of its scenario has it, into the file of the same name there. A file that does not exist
 * yet starts as that copy with only the kept items, referring to its schema as the files already there
 * do; in one that does, the item replaces one of the same id or is added at the end, and the rest of
 * the file stays as it is. Only an item that passed is kept, so a kept check starts out passing.
 */
class ScenarioItemKeeper(private val project: AppQaProject) {
    /** @param itemIds `scenario/item` ids, or plain item ids that one item of the run has. */
    fun keepItems(runDirectory: Path, itemIds: List<String>): ItemKeepingOutcome {
        val runRecord = ScenarioReportWriter.readRunRecord(runDirectory)
        val refusals = linkedMapOf<String, String>()
        val passedItems = itemIds.distinct().mapNotNull { requestedId ->
            val matches = runRecord.items.filter { it.qualifiedId == requestedId || it.id == requestedId }
            val item = matches.singleOrNull()
            when {
                matches.isEmpty() -> null.also { refusals[requestedId] = "this run has no item '$requestedId'" }
                item == null -> null.also { refusals[requestedId] = "${matches.size} scenarios of this run have an item '$requestedId'; give it as scenario/item" }
                item.outcome != ItemOutcome.Passed -> null.also { refusals[requestedId] = "its outcome in this run is ${item.outcome.name.lowercase()}; only an item that passed is kept, so that a kept check starts out passing" }
                else -> item
            }
        }
        val keptFiles = linkedMapOf<String, Path>()
        passedItems.groupBy(ItemRecord::scenarioId).forEach { (scenarioId, items) ->
            when (val keeping = mergeItemsIntoScenarioFile(runDirectory, scenarioId, items.map(ItemRecord::id))) {
                is ScenarioKeeping.Written -> items.forEach { keptFiles[it.qualifiedId] = keeping.file }
                is ScenarioKeeping.Refused -> items.forEach { refusals[it.qualifiedId] = keeping.reason }
            }
        }
        return ItemKeepingOutcome(keptFiles, refusals)
    }

    private sealed interface ScenarioKeeping {
        data class Written(val file: Path) : ScenarioKeeping

        data class Refused(val reason: String) : ScenarioKeeping
    }

    private fun mergeItemsIntoScenarioFile(runDirectory: Path, scenarioId: String, itemIds: List<String>): ScenarioKeeping {
        val copiesDirectory = runDirectory.resolve("scenarios")
        val scenarioCopyFiles = if (copiesDirectory.isDirectory()) Files.list(copiesDirectory).use { stream -> stream.filter { it.extension == "json" }.sorted().toList() } else emptyList()
        val (copyFile, copy) = scenarioCopyFiles.firstNotNullOfOrNull { file -> (readJsonObject(file)?.takeIf { (it["id"] as? JsonPrimitive)?.content == scenarioId })?.let { file to it } }
            ?: return ScenarioKeeping.Refused("the run directory has no copy of scenario '$scenarioId'")
        val keptItems = (copy["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { itemIdOf(it) in itemIds }
        val destination = project.scenariosDirectory.resolve(copyFile.name)
        val mergedScenario = if (destination.isRegularFile()) {
            val existingScenario = readJsonObject(destination) ?: return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} is not a JSON object")
            val existingScenarioId = (existingScenario["id"] as? JsonPrimitive)?.content
            if (existingScenarioId != scenarioId) return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} holds scenario '$existingScenarioId', not '$scenarioId'")
            val existingItems = (existingScenario["items"] as? JsonArray).orEmpty()
            val updatedExistingItems = existingItems.map { item -> keptItems.firstOrNull { itemIdOf(it) == itemIdOf(item) } ?: item }
            val addedItems = keptItems.filter { kept -> existingItems.none { itemIdOf(it) == itemIdOf(kept) } }
            JsonObject(existingScenario + ("items" to JsonArray(updatedExistingItems + addedItems)))
        } else {
            JsonObject(withSchemaReferenceOfCommittedScenarios(copy) + ("items" to JsonArray(keptItems)))
        }
        val config = project.readConfig().config ?: return ScenarioKeeping.Refused("the project's config.json has problems, so the kept scenario cannot be checked; jetwhale.validateScenario lists them")
        ScenarioReader(project.vocabularyOf(config)).read(mergedScenario).errors.firstOrNull()?.let { error ->
            return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} would not be a valid scenario: ${error.at}: ${error.message}")
        }
        Files.createDirectories(project.scenariosDirectory)
        Files.writeString(destination, KEPT_SCENARIO_JSON.encodeToString(JsonElement.serializer(), mergedScenario) + "\n")
        return ScenarioKeeping.Written(destination)
    }

    /**
     * [scenario] with the `$schema` most of the files already in `scenarios/` have, or without one
     * when most have none, so that a new file refers to the schema as they do; [scenario] as it is
     * when there are none yet.
     */
    private fun withSchemaReferenceOfCommittedScenarios(scenario: JsonObject): JsonObject {
        val committedScenarios = if (project.scenariosDirectory.isDirectory()) {
            Files.list(project.scenariosDirectory).use { stream -> stream.filter { it.extension == "json" }.sorted().toList() }.mapNotNull(::readJsonObject)
        } else {
            emptyList()
        }
        if (committedScenarios.isEmpty()) return scenario
        val schemaReference = committedScenarios.groupingBy { it[SCHEMA_KEY] }.eachCount().maxBy { it.value }.key
        val scenarioWithoutSchemaReference = JsonObject(scenario - SCHEMA_KEY)
        return if (schemaReference == null) scenarioWithoutSchemaReference else JsonObject(mapOf(SCHEMA_KEY to schemaReference) + scenarioWithoutSchemaReference)
    }

    private fun readJsonObject(file: Path): JsonObject? = runCatching { Json.parseToJsonElement(Files.readString(file)) as? JsonObject }.getOrNull()

    private fun itemIdOf(item: JsonElement): String? = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.content
}

private const val SCHEMA_KEY = "\$schema"

/** Writes a scenario file as the committed ones are written: indented by two spaces. */
@OptIn(ExperimentalSerializationApi::class)
private val KEPT_SCENARIO_JSON = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}
