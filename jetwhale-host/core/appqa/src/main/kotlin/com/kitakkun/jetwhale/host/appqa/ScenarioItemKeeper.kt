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
 *
 * A revision of an item `scenarios/` already holds is written the same way, when the run passed it or
 * skipped it where it cannot run, and only while it changes no more than the item's selectors against
 * the file it goes into.
 */
class ScenarioItemKeeper(private val project: AppQaProject) {
    /**
     * @param itemIds `scenario/item` ids, or plain item ids that one item of the run has.
     * @param appliesRevisions Whether to also write each item of `scenarios/` that the run's revision
     *   changed, as its `revision.changedItems` lists them.
     */
    fun keepItems(runDirectory: Path, itemIds: List<String>, appliesRevisions: Boolean): ItemKeepingOutcome {
        val runRecord = ScenarioReportWriter.readRunRecord(runDirectory)
        val refusals = linkedMapOf<String, String>()
        val revisedQualifiedItemIds = if (appliesRevisions) runRecord.revision?.changedItems.orEmpty().filter { isItemHeldInScenariosDirectory(runDirectory, it) } else emptyList()
        val revisedItems = revisedQualifiedItemIds.mapNotNull { revisedId ->
            val item = runRecord.items.firstOrNull { it.qualifiedId == revisedId }
            when {
                item == null -> null.also { refusals[revisedId] = "the run's revision changed it, but this run did not run it" }
                item.outcome != ItemOutcome.Passed && item.outcome != ItemOutcome.Skipped -> null.also { refusals[revisedId] = "its outcome in this run is ${item.outcome.name.lowercase()}; a revision of a kept item is written only when the item passed, or was skipped where it cannot run" }
                else -> item
            }
        }
        val passedItems = itemIds.distinct().mapNotNull { requestedId ->
            val matches = runRecord.items.filter { it.qualifiedId == requestedId || it.id == requestedId }
            val item = matches.singleOrNull()
            when {
                matches.isEmpty() -> null.also { refusals[requestedId] = "this run has no item '$requestedId'" }
                item == null -> null.also { refusals[requestedId] = "${matches.size} scenarios of this run have an item '$requestedId'; give it as scenario/item" }
                item.qualifiedId in revisedQualifiedItemIds -> null
                item.outcome != ItemOutcome.Passed -> null.also { refusals[requestedId] = "its outcome in this run is ${item.outcome.name.lowercase()}; only an item that passed is kept, so that a kept check starts out passing" }
                else -> item
            }
        }
        val keptFiles = linkedMapOf<String, Path>()
        (passedItems + revisedItems).groupBy(ItemRecord::scenarioId).forEach { (scenarioId, items) ->
            val revisedItemIdsOfScenario = items.filter { it.qualifiedId in revisedQualifiedItemIds }.map(ItemRecord::id)
            when (val keeping = mergeItemsIntoScenarioFile(runDirectory, scenarioId, items.map(ItemRecord::id), revisedItemIdsOfScenario)) {
                is ScenarioKeeping.Kept -> {
                    items.filter { it.id !in keeping.revisionRefusals }.forEach { keptFiles[it.qualifiedId] = keeping.file }
                    keeping.revisionRefusals.forEach { (itemId, reason) -> refusals["$scenarioId/$itemId"] = reason }
                }

                is ScenarioKeeping.Refused -> items.forEach { refusals[it.qualifiedId] = keeping.reason }
            }
        }
        return ItemKeepingOutcome(keptFiles, refusals)
    }

    private sealed interface ScenarioKeeping {
        /** @property revisionRefusals Each revised item left as `scenarios/` has it, by item id, with why. */
        data class Kept(val file: Path, val revisionRefusals: Map<String, String>) : ScenarioKeeping

        data class Refused(val reason: String) : ScenarioKeeping
    }

    /** Whether the `scenarios/` file of the same name as the run's copy of [qualifiedItemId]'s scenario holds that item. */
    private fun isItemHeldInScenariosDirectory(runDirectory: Path, qualifiedItemId: String): Boolean {
        val scenarioId = qualifiedItemId.substringBefore('/')
        val (copyFile, _) = scenarioCopyOf(runDirectory, scenarioId) ?: return false
        val committedScenario = project.scenariosDirectory.resolve(copyFile.name).takeIf { it.isRegularFile() }?.let(::readJsonObject) ?: return false
        return (committedScenario["id"] as? JsonPrimitive)?.content == scenarioId &&
            (committedScenario["items"] as? JsonArray).orEmpty().any { itemIdOf(it) == qualifiedItemId.substringAfter('/') }
    }

    private fun scenarioCopyOf(runDirectory: Path, scenarioId: String): Pair<Path, JsonObject>? {
        val copiesDirectory = runDirectory.resolve("scenarios")
        val scenarioCopyFiles = if (copiesDirectory.isDirectory()) Files.list(copiesDirectory).use { stream -> stream.filter { it.extension == "json" }.sorted().toList() } else emptyList()
        return scenarioCopyFiles.firstNotNullOfOrNull { file -> (readJsonObject(file)?.takeIf { (it["id"] as? JsonPrimitive)?.content == scenarioId })?.let { file to it } }
    }

    /**
     * @param revisedItemIds Those of [itemIds] that are revisions of items the file holds; each is
     *   written only while [ScenarioRevisionCheck] finds nothing but selectors changed against it.
     */
    private fun mergeItemsIntoScenarioFile(runDirectory: Path, scenarioId: String, itemIds: List<String>, revisedItemIds: List<String>): ScenarioKeeping {
        val (copyFile, copy) = scenarioCopyOf(runDirectory, scenarioId) ?: return ScenarioKeeping.Refused("the run directory has no copy of scenario '$scenarioId'")
        val destination = project.scenariosDirectory.resolve(copyFile.name)
        val existingScenario = if (destination.isRegularFile()) {
            readJsonObject(destination) ?: return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} is not a JSON object")
        } else {
            null
        }
        val itemsOfCopy = (copy["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val revisionRefusals = existingScenario?.let { revisionRefusalsAgainst(it, itemsOfCopy.filter { item -> itemIdOf(item) in revisedItemIds }, destination) }.orEmpty()
        val keptItems = itemsOfCopy.filter { itemIdOf(it) in itemIds && itemIdOf(it) !in revisionRefusals }
        if (keptItems.isEmpty()) return ScenarioKeeping.Kept(destination, revisionRefusals)
        val mergedScenario = if (existingScenario != null) {
            val existingScenarioId = (existingScenario["id"] as? JsonPrimitive)?.content
            if (existingScenarioId != scenarioId) return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} holds scenario '$existingScenarioId', not '$scenarioId'")
            withItemsReplacedOrAdded(existingScenario, keptItems)
        } else {
            JsonObject(withSchemaReferenceOfCommittedScenarios(copy) + ("items" to JsonArray(keptItems)))
        }
        val config = project.readConfig().config ?: return ScenarioKeeping.Refused("the project's config.json has problems, so the kept scenario cannot be checked; jetwhale.validateScenario lists them")
        ScenarioReader(project.vocabularyOf(config)).read(mergedScenario).errors.firstOrNull()?.let { error ->
            return ScenarioKeeping.Refused("${project.projectDirectory.relativize(destination)} would not be a valid scenario: ${error.at}: ${error.message}")
        }
        Files.createDirectories(project.scenariosDirectory)
        Files.writeString(destination, KEPT_SCENARIO_JSON.encodeToString(JsonElement.serializer(), mergedScenario) + "\n")
        return ScenarioKeeping.Kept(destination, revisionRefusals)
    }

    /**
     * Each of [revisedItems] that [ScenarioRevisionCheck] finds changing more than selectors against the
     * item of its id in [existingScenario], the content of [destination], by item id, with why.
     */
    private fun revisionRefusalsAgainst(existingScenario: JsonObject, revisedItems: List<JsonObject>, destination: Path): Map<String, String> = revisedItems.mapNotNull { revisedItem ->
        ScenarioRevisionCheck().problemsOf(original = existingScenario, revised = withItemsReplacedOrAdded(existingScenario, listOf(revisedItem))).firstOrNull()?.let { problem ->
            itemIdOf(revisedItem).orEmpty() to "its revision changes more than selectors against ${project.projectDirectory.relativize(destination)}: ${problem.at}: ${problem.message}"
        }
    }.toMap()

    /** [scenario] with each of [items] in place of the item of its id, or added at the end when it has none. */
    private fun withItemsReplacedOrAdded(scenario: JsonObject, items: List<JsonObject>): JsonObject {
        val existingItems = (scenario["items"] as? JsonArray).orEmpty()
        val updatedExistingItems = existingItems.map { item -> items.firstOrNull { itemIdOf(it) == itemIdOf(item) } ?: item }
        val addedItems = items.filter { kept -> existingItems.none { itemIdOf(it) == itemIdOf(kept) } }
        return JsonObject(scenario + ("items" to JsonArray(updatedExistingItems + addedItems)))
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
