package com.kitakkun.jetwhale.host.appqa.scenario

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScenarioReaderTest {
    private val reader = ScenarioReader(
        ProjectVocabulary(
            states = mapOf("loggedIn" to setOf("account")),
            ops = mapOf("advanceOrder" to setOf("orderId")),
            accounts = mapOf("alice" to setOf("email", "password")),
            nodeActions = ScenarioReader.APP_NODE_ACTIONS,
        ),
    )

    @Test
    fun `a valid scenario reads into its model`() {
        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = validItem())))

        assertEquals(emptyList(), reading.errors)
        assertEquals("cancel-order", assertNotNull(reading.value).items.single().id)
    }

    @Test
    fun `an item with a hypothesis reads as a probe, and a blank hypothesis is refused`() {
        val probe = validItem().replace("\"intent\": \"Cancelling shows Cancelled.\",", "\"intent\": \"Cancelling shows Cancelled.\", \"hypothesis\": \"A second cancel tap charges a fee.\",")
            .replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1000")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = probe)))
        val blankHypothesisReading = reader.read(Json.parseToJsonElement(scenarioJson(items = probe.replace("A second cancel tap charges a fee.", " "))))

        assertEquals("A second cancel tap charges a fee.", assertNotNull(reading.value).items.single().hypothesis)
        assertEquals(listOf("/items/0/hypothesis"), blankHypothesisReading.errors.map(DocumentProblem::at))
    }

    @Test
    fun `a scenario's actor cannot have a launch of its own`() {
        val scenarioWithActorLaunchJson = scenarioJson(items = validItem()).replace("{\"formatVersion\": 1,", "{\"formatVersion\": 1, \"actors\": {\"app\": {\"appName\": \"Demo\", \"launch\": [{\"command\": [\"./run\"]}]}},")

        val errors = reader.read(Json.parseToJsonElement(scenarioWithActorLaunchJson)).errors

        assertEquals(listOf("/actors/app/launch"), errors.map(DocumentProblem::at))
    }

    @Test
    fun `an op call without 'op' is refused, naming the defined ops`() {
        val item = validItem().replace("\"given\": []", "\"given\": [], \"cleanup\": [{\"args\": {\"orderId\": \"1\"}}]")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        val error = reading.errors.single { it.at == "/items/0/cleanup/0/op" }
        assertEquals("an op call names its op in 'op'; defined ops: advanceOrder", error.message)
    }

    @Test
    fun `every problem is reported with a JSON Pointer, not just the first`() {
        val item = validItem().replace("\"intent\": \"Cancelling shows Cancelled.\",", "\"intnet\": \"typo\",")
            .replace("\"action\": \"Click\"", "\"action\": \"Tap\"")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertNull(reading.value)
        val pointers = reading.errors.map(DocumentProblem::at)
        assertTrue("/items/0/intnet" in pointers, pointers.toString())
        assertTrue("/items/0/intent" in pointers, pointers.toString())
        assertTrue("/items/0/steps/0/do/action" in pointers, pointers.toString())
    }

    @Test
    fun `an unknown key is a syntax error with a suggestion`() {
        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = validItem().replace("\"source\"", "\"sources\""))))

        val error = reading.errors.first { it.at == "/items/0/sources" }
        assertEquals("unknown key 'sources'; did you mean 'source'?", error.message)
    }

    @Test
    fun `an undefined state is a vocabulary error that names the config section`() {
        val item = validItem().replace("\"given\": []", "\"given\": [{\"state\": \"logedIn\", \"args\": {\"account\": \"alice\"}}]")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        val error = reading.errors.first { it.at == "/items/0/given/0/state" }
        assertEquals("state 'logedIn' is not defined; add it under 'states' in config.json; did you mean 'loggedIn'?", error.message)
    }

    @Test
    fun `a reserved name that is not a built-in is rejected as such`() {
        val item = validItem().replace("\"given\": []", "\"given\": [\"jetwhale.resetEverything\"]")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertTrue(reading.errors.any { it.message.startsWith("state 'jetwhale.resetEverything' is not a built-in") }, reading.errors.toString())
    }

    @Test
    fun `a built-in state is accepted`() {
        val item = validItem().replace("\"given\": []", "\"given\": [\"jetwhale.clearAppData\"]")

        assertEquals(emptyList(), reader.read(Json.parseToJsonElement(scenarioJson(items = item))).errors)
    }

    @Test
    fun `another format version is refused with how to migrate`() {
        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = validItem()).replace("\"formatVersion\": 1", "\"formatVersion\": 0")))

        val error = reading.errors.single { it.at == "/formatVersion" }
        assertTrue(error.message.contains("run the app-qa-setup skill again to migrate it"), error.message)
    }

    @Test
    fun `a reference to a variable no earlier step captured is an error`() {
        val item = validItem().replace("\"action\": \"Click\"", "\"action\": \"SetText\", \"text\": \"\${vars.orderId}\"")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertTrue(reading.errors.any { it.message.startsWith("variable 'orderId' is not captured by an earlier step") }, reading.errors.toString())
    }

    @Test
    fun `an item without any expect is refused, since expectations alone decide it`() {
        val item = validItem().replace(", \"expect\": [{\"node\": {\"testTag\": \"status\"}, \"has\": {\"text\": \"Cancelled\"}}]", "")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertTrue(reading.errors.any { it.at == "/items/0/steps" && it.message.contains("at least one 'expect'") }, reading.errors.toString())
    }

    @Test
    fun `a selector on text is accepted with a locale warning`() {
        val item = validItem().replace("{\"testTag\": \"cancel\"}", "{\"text\": \"Cancel\", \"role\": \"Button\"}")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertEquals(emptyList(), reading.errors)
        assertTrue(reading.warnings.any { it.at == "/items/0/steps/0/do/node" }, reading.warnings.toString())
    }

    @Test
    fun `a repeat outside 2 to 20 and a hold below 1 ms are refused`() {
        val item = validItem().replace("\"action\": \"Click\"", "\"action\": \"Click\", \"repeat\": 1").replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 0")
        val inRangeItem = validItem().replace("\"action\": \"Click\"", "\"action\": \"Click\", \"repeat\": 20").replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))
        val inRangeReading = reader.read(Json.parseToJsonElement(scenarioJson(items = inRangeItem)))

        assertEquals(listOf("/items/0/steps/0/do/repeat", "/items/0/steps/0/expect/0/hold"), reading.errors.map(DocumentProblem::at))
        assertEquals(emptyList(), inRangeReading.errors)
    }

    @Test
    fun `a repeated action and a held expectation read into the step and show in its plan`() {
        val item = validItem().replace("\"action\": \"Click\"", "\"action\": \"Click\", \"repeat\": 2").replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1000")

        val step = assertNotNull(reader.read(Json.parseToJsonElement(scenarioJson(items = item))).value).items.single().steps.single()

        assertEquals(2 to 1_000L, step.actionRunCount to step.expectations.single().holdMillis)
        assertEquals(listOf("clicks [tag=cancel] 2 times", "expect [tag=status] shows \"Cancelled\", held for 1 s"), ScenarioPlanRenderer(includesActorNames = false).renderStep(step))
        assertEquals("clicks [tag=cancel] 2 times", ScenarioPlanRenderer(includesActorNames = false).actionSentence(step))
    }

    @Test
    fun `a probe's expectation without a hold is refused, and one with a hold is read`() {
        val probe = validItem().replace("\"intent\": \"Cancelling shows Cancelled.\",", "\"intent\": \"Cancelling shows Cancelled.\", \"hypothesis\": \"A second cancel tap charges a fee.\",")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = probe)))
        val heldReading = reader.read(Json.parseToJsonElement(scenarioJson(items = probe.replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1000"))))

        assertNull(reading.value)
        assertEquals(listOf("/items/0/steps/0/expect/0"), reading.errors.map(DocumentProblem::at))
        assertEquals(emptyList(), heldReading.errors)
    }

    @Test
    fun `an until on an item's last step is refused as a check that belongs in expect, and one on an earlier step is read`() {
        val itemWithUntilOnLastStep = validItem().replace("\"expect\": [", "\"until\": {\"node\": {\"testTag\": \"status\"}}, \"expect\": [")
        val itemWithUntilOnEarlierStep = validItem().replace("\"steps\": [", "\"steps\": [{\"do\": {\"node\": {\"testTag\": \"open\"}, \"action\": \"Click\"}, \"until\": {\"node\": {\"testTag\": \"cancel\"}}}, ")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = itemWithUntilOnLastStep)))
        val earlierStepReading = reader.read(Json.parseToJsonElement(scenarioJson(items = itemWithUntilOnEarlierStep)))

        val error = reading.errors.single()
        assertEquals("/items/0/steps/0/until", error.at)
        assertContains(error.message, "put it in 'expect'")
        assertEquals(emptyList(), earlierStepReading.errors)
    }

    @Test
    fun `an until in a probe is a warning, not an error, and an item that confirms the change gets none`() {
        val itemWithUntil = validItem().replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1000")
            .replace("\"steps\": [", "\"steps\": [{\"do\": {\"node\": {\"testTag\": \"open\"}, \"action\": \"Click\"}, \"until\": {\"node\": {\"testTag\": \"cancel\"}}}, ")
        val probeWithUntil = itemWithUntil.replace("\"intent\": \"Cancelling shows Cancelled.\",", "\"intent\": \"Cancelling shows Cancelled.\", \"hypothesis\": \"A second cancel tap charges a fee.\",")

        val probeReading = reader.read(Json.parseToJsonElement(scenarioJson(items = probeWithUntil)))
        val confirmingReading = reader.read(Json.parseToJsonElement(scenarioJson(items = itemWithUntil)))

        assertNotNull(probeReading.value)
        val warning = probeReading.warnings.single()
        assertEquals("/items/0/steps/0/until", warning.at)
        assertContains(warning.message, "stops the item instead of failing it")
        assertEquals(emptyList(), confirmingReading.warnings)
    }

    @Test
    fun `an until on a probe's last step is only the error that puts it in expect`() {
        val probeWithUntilOnLastStep = validItem().replace("\"intent\": \"Cancelling shows Cancelled.\",", "\"intent\": \"Cancelling shows Cancelled.\", \"hypothesis\": \"A second cancel tap charges a fee.\",")
            .replace("\"expect\": [", "\"until\": {\"node\": {\"testTag\": \"status\"}}, \"expect\": [")
            .replace("\"has\": {\"text\": \"Cancelled\"}", "\"has\": {\"text\": \"Cancelled\"}, \"hold\": 1000")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = probeWithUntilOnLastStep)))

        assertEquals(listOf("/items/0/steps/0/until"), reading.errors.map(DocumentProblem::at))
        assertEquals(emptyList(), reading.warnings)
    }

    @Test
    fun `a code source reads as a whole file or lines of it`() {
        val item = validItem().replace("[{\"diff\": \"app/src/Order.kt:10-20\"}]", "[{\"code\": \"app/src/Order.kt\"}, {\"code\": \"app/src/Order.kt:12-20\"}, {\"code\": \"app/src/Order.kt:7\"}]")

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertEquals(
            listOf(ScenarioSource.CodeLocation("app/src/Order.kt", null), ScenarioSource.CodeLocation("app/src/Order.kt", 12..20), ScenarioSource.CodeLocation("app/src/Order.kt", 7..7)),
            assertNotNull(reading.value).items.single().sources,
        )
    }

    @Test
    fun `a code source without a path, with a line 0, a dangling colon or a range that ends before it starts is refused`() {
        val item = validItem().replace(
            "[{\"diff\": \"app/src/Order.kt:10-20\"}]",
            "[{\"code\": \"\"}, {\"code\": \" \"}, {\"code\": \":12\"}, {\"code\": \"app/src/Order.kt:0\"}, {\"code\": \"app/src/Order.kt:\"}, {\"code\": \"app/src/Order.kt:20-12\"}]",
        )

        val reading = reader.read(Json.parseToJsonElement(scenarioJson(items = item)))

        assertEquals((0..5).map { "/items/0/source/$it/code" }, reading.errors.map(DocumentProblem::at))
    }

    private fun scenarioJson(items: String) = """{"formatVersion": 1, "id": "orders", "title": "Orders", "items": [$items]}"""

    private fun validItem() = """
        {"id": "cancel-order", "title": "Cancel an order", "intent": "Cancelling shows Cancelled.",
         "source": [{"diff": "app/src/Order.kt:10-20"}], "given": [],
         "steps": [{"do": {"node": {"testTag": "cancel"}, "action": "Click"}, "expect": [{"node": {"testTag": "status"}, "has": {"text": "Cancelled"}}]}]}
    """.trimIndent()
}
