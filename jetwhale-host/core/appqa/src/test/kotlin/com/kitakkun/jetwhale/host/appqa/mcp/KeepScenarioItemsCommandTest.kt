package com.kitakkun.jetwhale.host.appqa.mcp

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.record.RevisionRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class KeepScenarioItemsCommandTest {
    private val project = AppQaProject(Files.createTempDirectory("jetwhale-keep-items-test").also { Files.createDirectories(it.resolve(".jetwhale/app-qa")) })
    private val runDirectory: Path = Files.createDirectories(project.runsDirectory.resolve("run-1"))

    @Test
    fun `a kept item replaces the one of its id or joins the end of the same-named scenario file, and one that did not pass is refused`() = runBlocking<Unit> {
        writeRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Failed, "track" to ItemOutcome.Passed))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(listOf("cancel" to "An old title", "archive" to "Archive an order"), testTagSuffix = ""))

        val response = keepItems(listOf("orders/cancel", "refund", "orders/track"), writeRevisions = null)

        assertEquals(listOf("orders/cancel", "orders/track"), response.getValue("kept").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        val refusal = response.getValue("refused").jsonArray.single().jsonObject
        assertEquals("refund", refusal.getValue("id").jsonPrimitive.content)
        assertContains(refusal.getValue("reason").jsonPrimitive.content, "failed")
        assertEquals(listOf("cancel" to "Cancel the order", "archive" to "Archive an order", "track" to "Track the order"), readItemIdsAndTitlesOfKeptFile())
    }

    @Test
    fun `a scenario file that does not exist yet starts as the run's copy with only the kept items`() = runBlocking<Unit> {
        writeRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Passed, "track" to ItemOutcome.Passed))

        keepItems(listOf("orders/refund"), writeRevisions = null)

        val keptScenario = Json.parseToJsonElement(Files.readString(project.scenariosDirectory.resolve("orders.json"))).jsonObject
        assertEquals("Orders", keptScenario.getValue("title").jsonPrimitive.content)
        assertEquals(listOf("refund" to "Refund the order"), readItemIdsAndTitlesOfKeptFile())
    }

    @Test
    fun `an existing scenario file keeps its own schema reference`() = runBlocking<Unit> {
        writeRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Passed, "track" to ItemOutcome.Passed))
        rewriteWithSchemaReference(runDirectory.resolve("scenarios/orders.json"), SCHEMA_URL)
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), withSchemaReference(scenarioJson(listOf("cancel" to "An old title"), testTagSuffix = ""), RELATIVE_SCHEMA_PATH))

        keepItems(listOf("orders/cancel"), writeRevisions = null)

        assertEquals(JsonPrimitive(RELATIVE_SCHEMA_PATH), Json.parseToJsonElement(Files.readString(project.scenariosDirectory.resolve("orders.json"))).jsonObject["\$schema"])
    }

    @Test
    fun `a new scenario file refers to the schema as most files already in scenarios do`() = runBlocking<Unit> {
        writeRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Passed, "track" to ItemOutcome.Passed))
        rewriteWithSchemaReference(runDirectory.resolve("scenarios/orders.json"), SCHEMA_URL)
        Files.createDirectories(project.scenariosDirectory)
        Files.writeString(project.scenariosDirectory.resolve("billing.json"), withSchemaReference(scenarioJson(listOf("pay" to "Pay"), testTagSuffix = "").replace("\"orders\"", "\"billing\""), RELATIVE_SCHEMA_PATH))
        Files.writeString(project.scenariosDirectory.resolve("shipping.json"), withSchemaReference(scenarioJson(listOf("ship" to "Ship"), testTagSuffix = "").replace("\"orders\"", "\"shipping\""), RELATIVE_SCHEMA_PATH))
        Files.writeString(project.scenariosDirectory.resolve("returns.json"), scenarioJson(listOf("return" to "Return"), testTagSuffix = "").replace("\"orders\"", "\"returns\""))

        keepItems(listOf("orders/refund"), writeRevisions = null)

        val keptScenario = Json.parseToJsonElement(Files.readString(project.scenariosDirectory.resolve("orders.json"))).jsonObject
        assertEquals("\$schema" to JsonPrimitive(RELATIVE_SCHEMA_PATH), keptScenario.entries.first().toPair())
    }

    @Test
    fun `with writeRevisions, each revised item of a kept scenario that passed or was skipped is written into it, and a failed one is refused`() = runBlocking<Unit> {
        writeRevisionRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Skipped, "track" to ItemOutcome.Failed))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(ORDER_ITEM_IDS_AND_TITLES, testTagSuffix = ""))

        val response = keepItems(emptyList(), writeRevisions = true)

        assertEquals(listOf("orders/cancel", "orders/refund"), response.getValue("kept").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        val refusal = response.getValue("refused").jsonArray.single().jsonObject
        assertEquals("orders/track", refusal.getValue("id").jsonPrimitive.content)
        assertContains(refusal.getValue("reason").jsonPrimitive.content, "failed")
        assertEquals(listOf("cancel-button", "refund-button", "track"), readExpectedTestTagsOfKeptFile())
    }

    @Test
    fun `without writeRevisions, a revised item no one names stays as the kept scenario has it`() = runBlocking<Unit> {
        writeRevisionRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Skipped, "track" to ItemOutcome.Passed))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(ORDER_ITEM_IDS_AND_TITLES, testTagSuffix = ""))

        val response = keepItems(emptyList(), writeRevisions = false)

        assertEquals(0, response.getValue("kept").jsonArray.size)
        assertEquals(listOf("cancel", "refund", "track"), readExpectedTestTagsOfKeptFile())
    }

    @Test
    fun `a revised item that changes more than selectors against the kept scenario is refused`() = runBlocking<Unit> {
        writeRevisionRun(mapOf("cancel" to ItemOutcome.Passed, "refund" to ItemOutcome.Passed, "track" to ItemOutcome.Passed))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(ORDER_ITEM_IDS_AND_TITLES, testTagSuffix = "").replace("\"source\": [{\"pr\": \"x\"}]", "\"source\": [{\"pr\": \"y\"}]"))

        val response = keepItems(emptyList(), writeRevisions = true)

        assertEquals(listOf("orders/cancel", "orders/refund", "orders/track"), response.getValue("refused").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertContains(response.getValue("refused").jsonArray.first().jsonObject.getValue("reason").jsonPrimitive.content, "cannot change 'source'")
        assertEquals(listOf("cancel", "refund", "track"), readExpectedTestTagsOfKeptFile())
    }

    /**
     * Writes a revision run of the orders scenario, with [outcomes] by item id: its copy expects each
     * item's node by a new test tag, `<id>-button`, so the revision changed every item.
     */
    private fun writeRevisionRun(outcomes: Map<String, ItemOutcome>) {
        Files.writeString(Files.createDirectories(runDirectory.resolve("scenarios")).resolve("orders.json"), scenarioJson(ORDER_ITEM_IDS_AND_TITLES, testTagSuffix = "-button"))
        val runRecord = runRecord(outcomes.map { (id, outcome) -> itemRecord(id, outcome) })
            .copy(revision = RevisionRecord(previousRunDirectory = "run-0", changedItems = outcomes.keys.map { "orders/$it" }))
        Files.writeString(runDirectory.resolve(RUN_JSON_FILE_NAME), RUN_RECORD_JSON.encodeToString(runRecord))
    }

    private fun readExpectedTestTagsOfKeptFile(): List<String> = Json.parseToJsonElement(Files.readString(project.scenariosDirectory.resolve("orders.json"))).jsonObject.getValue("items").jsonArray
        .map { item -> item.jsonObject.getValue("steps").jsonArray.single().jsonObject.getValue("expect").jsonArray.single().jsonObject.getValue("node").jsonObject.getValue("testTag").jsonPrimitive.content }

    private fun withSchemaReference(scenarioJson: String, schemaReference: String): String = scenarioJson.replaceFirst("{", "{\"\$schema\": \"$schemaReference\", ")

    private fun rewriteWithSchemaReference(scenarioFile: Path, schemaReference: String) {
        Files.writeString(scenarioFile, withSchemaReference(Files.readString(scenarioFile), schemaReference))
    }

    private suspend fun keepItems(itemIds: List<String>, writeRevisions: Boolean?): JsonObject {
        val arguments = mapOf("runDirectory" to JsonPrimitive(runDirectory.toString()), "items" to JsonArray(itemIds.map(::JsonPrimitive))) +
            listOfNotNull(writeRevisions?.let { "writeRevisions" to JsonPrimitive(it) })
        return Json.parseToJsonElement(KeepScenarioItemsCommand().execute(JetWhaleMcpArguments(JsonObject(arguments)))).jsonObject
    }

    private fun readItemIdsAndTitlesOfKeptFile(): List<Pair<String, String>> = Json.parseToJsonElement(Files.readString(project.scenariosDirectory.resolve("orders.json"))).jsonObject.getValue("items").jsonArray
        .map { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("title").jsonPrimitive.content }

    /** Writes a run of the orders scenario, with [outcomes] by item id, and the scenario copy it keeps. */
    private fun writeRun(outcomes: Map<String, ItemOutcome>) {
        Files.writeString(
            Files.createDirectories(runDirectory.resolve("scenarios")).resolve("orders.json"),
            scenarioJson(ORDER_ITEM_IDS_AND_TITLES, testTagSuffix = ""),
        )
        Files.writeString(runDirectory.resolve(RUN_JSON_FILE_NAME), RUN_RECORD_JSON.encodeToString(runRecord(outcomes.map { (id, outcome) -> itemRecord(id, outcome) })))
    }

    private fun scenarioJson(itemIdsAndTitles: List<Pair<String, String>>, testTagSuffix: String): String {
        val items = itemIdsAndTitles.joinToString { (id, title) ->
            """{"id": "$id", "title": "$title", "intent": "i", "source": [{"pr": "x"}], "steps": [{"expect": [{"node": {"testTag": "$id$testTagSuffix"}}]}]}"""
        }
        return """{"formatVersion": 1, "id": "orders", "title": "Orders", "items": [$items]}"""
    }

    private fun itemRecord(id: String, outcome: ItemOutcome) = ItemRecord(
        scenarioId = "orders",
        id = id,
        title = "t",
        intent = "i",
        hypothesis = null,
        sources = emptyList(),
        actors = emptyList(),
        platforms = emptyList(),
        plan = emptyList(),
        outcome = outcome,
        attempts = emptyList(),
        cleanup = emptyList(),
        skipReason = null,
        skipNeeds = null,
        blockedReason = null,
        itemSha256 = "",
        sourceFileSha256 = emptyMap(),
    )

    private fun runRecord(items: List<ItemRecord>) = RunRecord(
        schemaVersion = 1,
        runId = "run-1",
        phase = RunPhase.Done,
        startedAtEpochMillis = 0,
        finishedAtEpochMillis = 1,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "0", actors = emptyMap(), capabilities = emptyList(), guard = ""),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = items,
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )

    private companion object {
        const val SCHEMA_URL = "https://example.com/schemas/scenario.schema.json"
        const val RELATIVE_SCHEMA_PATH = "../schemas/scenario.schema.json"
        val ORDER_ITEM_IDS_AND_TITLES = listOf("cancel" to "Cancel the order", "refund" to "Refund the order", "track" to "Track the order")
    }
}
