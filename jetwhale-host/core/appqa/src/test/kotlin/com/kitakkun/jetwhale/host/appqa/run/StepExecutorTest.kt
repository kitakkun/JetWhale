package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.config.OpDefinition
import com.kitakkun.jetwhale.host.appqa.config.OpImplementation
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.HttpRequestTemplate
import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector
import com.kitakkun.jetwhale.host.appqa.scenario.NodeState
import com.kitakkun.jetwhale.host.appqa.scenario.OpCall
import com.kitakkun.jetwhale.host.appqa.scenario.OutputCheck
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.NodeActionRequest
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StepExecutorTest {
    @Test
    fun `a screenshot of a kind the config turns off is neither recorded nor left in the run directory`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = true, disabledProviderIds = emptySet(), disabledKinds = setOf("screenshot")), uiQuietMillis = 0, feedbackMillis = 1)
        val step = ScenarioStep(on = ACTOR, action = StepAction.TapPoint(x = 10, y = 10), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)
        val target = ScreenshotWritingTarget()

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to target)) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(emptyList(), result.record.evidence)
        assertFalse(Files.exists(assertNotNull(target.writtenScreenshot)))
    }

    @Test
    fun `what the providers write while an evidence condition is checked is not left in the run directory`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)
        val countEvidenceIsOne = Condition.Evidence(on = ACTOR, providerId = "com.example.inspector", kind = "count", check = OutputCheck(path = "/count", equalTo = JsonPrimitive(1), contains = null, exists = null))
        val step = ScenarioStep(on = ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(countEvidenceIsOne, holdMillis = null)), captures = emptyList(), timeoutMillis = 1_000, note = null)
        val target = CountAndScreenshotTarget()

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to target)) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Passed, result.record.outcome)
        assertFalse(Files.exists(assertNotNull(target.writtenScreenshot)))
    }

    @Test
    fun `evidence written to a file is recorded relative to the run directory`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = true, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)
        val step = ScenarioStep(on = ACTOR, action = StepAction.TapPoint(x = 10, y = 10), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to UiTreeEvidenceTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence/demo/item/step-00"))

        val path = assertNotNull(result.record.evidence.single().path)
        assertEquals("evidence/demo/item/step-00/$ACTOR/com.example.inspector-ui-tree.json", path)
        assertTrue(Files.isRegularFile(runDirectory.resolve(path)))
    }

    @Test
    fun `a step whose request does not succeed stops, even with no expectation left to fail`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)
        val request = HttpRequestTemplate(method = "POST", url = TemplatedText("http://127.0.0.1:1/orders"), headers = emptyMap(), body = null, timeoutMillis = 2_000)
        val step = ScenarioStep(on = ACTOR, action = StepAction.Http(request), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to FakeScenarioTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Stopped, result.record.outcome)
        assertEquals(StopReason.ActionRefused, result.record.stop?.reason)
    }

    @Test
    fun `an op that calls a tool, checked as an expectation, calls it on the step's actor`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = stepExecutorWithOps(runDirectory, ITEM_COUNT_OPS, environmentVariables = emptyMap())
        val expectation = Condition.Op(OpCall(op = "itemCount", args = emptyMap()), OutputCheck(path = "/count", equalTo = JsonPrimitive(2), contains = null, exists = null))
        val step = ScenarioStep(on = ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(expectation, holdMillis = null)), captures = emptyList(), timeoutMillis = 1_000, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to ItemCountTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Passed, result.record.outcome, result.record.failures.toString())
    }

    @Test
    fun `a failing expectation records no secret it was compared against`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = stepExecutorWithOps(runDirectory, ITEM_COUNT_OPS, environmentVariables = mapOf("API_TOKEN" to "token-123"))
        val expectation = Condition.Op(OpCall(op = "itemCount", args = emptyMap()), OutputCheck(path = "/count", equalTo = JsonPrimitive("\${env.API_TOKEN}"), contains = null, exists = null))
        val step = ScenarioStep(on = ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(expectation, holdMillis = null)), captures = emptyList(), timeoutMillis = 300, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to ItemCountTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Failed, result.record.outcome)
        assertTrue(result.record.failures.none { "token-123" in it }, result.record.failures.toString())
    }

    @Test
    fun `an expectation is first checked once the UI an action changes a moment later has settled`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = UI_QUIET_MILLIS, feedbackMillis = 1)
        val noSecondRow = Expectation(Condition.Node(on = ACTOR, selector = testTagSelector("row", nth = 1), absent = true, has = null), holdMillis = null)
        val step = ScenarioStep(on = ACTOR, action = clickAction("add", nth = null), actionRunCount = 1, until = null, expectations = listOf(noSecondRow), captures = emptyList(), timeoutMillis = 600, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to RowAddedLateTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Failed, result.record.outcome)
        assertEquals(UI_QUIET_MILLIS to true, result.record.uiSettle?.let { it.quietMillis to it.settled })
    }

    @Test
    fun `the next step finds its node on the screen the previous action left, not the one before it`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = UI_QUIET_MILLIS, feedbackMillis = 1)
        val target = RowDeletedLateTarget(deleteDelayMillis = UI_CHANGE_DELAY_MILLIS)
        val deleteFirstRow = ScenarioStep(on = ACTOR, action = clickAction("delete", nth = 0), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 600, note = null)

        repeat(2) { index -> stepExecutor.runStep(deleteFirstRow, index, binding = StepBinding(mapOf(ACTOR to target)) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence")) }

        assertEquals(listOf("r/a", "r/b"), target.clickedNodeIds)
    }

    @Test
    fun `a repeated action runs back to back on the node it found once`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = 0, feedbackMillis = 1)
        val target = RowDeletedLateTarget(deleteDelayMillis = 0)
        val step = ScenarioStep(on = ACTOR, action = clickAction("delete", nth = 0), actionRunCount = 3, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 600, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to target)) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(listOf("r/a", "r/a", "r/a"), target.clickedNodeIds)
        assertEquals("clicks [tag=delete #0] 3 times", result.record.sentence)
    }

    @Test
    fun `an expectation with a hold fails when it stops holding, saying after how long, and one without passes`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = 0, feedbackMillis = 1)
        val countShowsOne = Condition.Node(on = ACTOR, selector = testTagSelector("count", nth = null), absent = false, has = NodeState(text = "1 item", textContains = null, editableText = null, contentDescription = null, enabled = null, selected = null, focused = null, toggleableState = null))

        val results = listOf(1_000L, null).map { holdMillis ->
            val step = ScenarioStep(on = ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(countShowsOne, holdMillis)), captures = emptyList(), timeoutMillis = 600, note = null)
            stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to CountChangingLaterTarget(changeAfterMillis = 300))) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))
        }

        assertEquals(listOf(StepOutcome.Failed, StepOutcome.Passed), results.map { it.record.outcome })
        assertContains(results.first().record.failures.single(), "to hold for 1000 ms; it stopped holding after ")
    }

    @Test
    fun `an action on the UI that changes nothing in the actor's UI tree within the feedback time is recorded as showing no visible response`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = 0, feedbackMillis = FEEDBACK_MILLIS)
        val clickSave = ScenarioStep(on = ACTOR, action = clickAction("save", nth = null), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)
        val tapAtPoint = clickSave.copy(action = StepAction.TapPoint(x = 10, y = 10))

        val results = listOf(clickSave, tapAtPoint).map { step ->
            stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to UnchangingSaveButtonTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))
        }

        assertEquals(listOf(FEEDBACK_MILLIS, FEEDBACK_MILLIS), results.map { it.record.noVisibleResponseWithinMillis })
    }

    @Test
    fun `an action whose UI change shows before the step first looks, or a moment later, or that is not on the UI, records no missing response`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(NO_EVIDENCE, uiQuietMillis = 0, feedbackMillis = FEEDBACK_MILLIS)
        val deleteRowAtOnce = ScenarioStep(on = ACTOR, action = clickAction("delete", nth = 0), actionRunCount = 1, until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)
        val addRowLater = deleteRowAtOnce.copy(action = clickAction("add", nth = null))
        val callTool = deleteRowAtOnce.copy(action = StepAction.CallTool(tool = "com.example.app.itemCount", arguments = JsonObject(emptyMap())))

        val results = listOf(deleteRowAtOnce to RowDeletedLateTarget(deleteDelayMillis = 0), addRowLater to RowAddedLateTarget(), callTool to ItemCountTarget()).map { (step, target) ->
            stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to target)) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))
        }

        assertEquals(listOf(StepOutcome.Passed, StepOutcome.Passed, StepOutcome.Passed), results.map { it.record.outcome })
        assertEquals(listOf(null, null, null), results.map { it.record.noVisibleResponseWithinMillis })
    }

    private fun clickAction(testTag: String, nth: Int?) = StepAction.NodeAction(actionName = "Click", selector = testTagSelector(testTag, nth), text = null, index = null, scrollX = null, scrollY = null)

    private fun testTagSelector(testTag: String, nth: Int?) = NodeSelector(testTag = testTag, text = null, textContains = null, contentDescription = null, role = null, resourceId = null, within = null, nth = nth)

    /** Writes a screenshot into the evidence directory it is given, as Mirror does, and gives it as evidence. */
    private class ScreenshotWritingTarget : FakeScenarioTarget() {
        var writtenScreenshot: Path? = null

        override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> {
            val screenshot = Files.write(outputDirectory.resolve("screen.png"), byteArrayOf(1, 2, 3)).also { writtenScreenshot = it }
            return listOf(
                CollectedEvidence(providerId = "com.example.mirror", providerVersion = "1.0.0", kind = "screenshot", title = "Screen", description = "The device's screen.", mediaType = "image/png", json = null, text = null, file = screenshot),
            )
        }
    }

    /** Gives a count as JSON evidence, and writes a screenshot beside it as Mirror does. */
    private class CountAndScreenshotTarget : FakeScenarioTarget() {
        var writtenScreenshot: Path? = null

        override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> {
            val screenshot = Files.write(Files.createDirectories(outputDirectory).resolve("screen.png"), byteArrayOf(1, 2, 3)).also { writtenScreenshot = it }
            return listOf(
                CollectedEvidence(providerId = "com.example.inspector", providerVersion = "1.0.0", kind = "count", title = "Count", description = "The count.", mediaType = "application/json", json = JsonObject(mapOf("count" to JsonPrimitive(1))), text = null, file = null),
                CollectedEvidence(providerId = "com.example.mirror", providerVersion = "1.0.0", kind = "screenshot", title = "Screen", description = "The device's screen.", mediaType = "image/png", json = null, text = null, file = screenshot),
            )
        }
    }

    /** An add button whose row appears a moment after the click, as in an app that recomposes on a later frame. */
    private class RowAddedLateTarget : FakeScenarioTarget() {
        private val rowShownAtEpochMillis = mutableListOf<Long>()

        override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult {
            rowShownAtEpochMillis += System.currentTimeMillis() + UI_CHANGE_DELAY_MILLIS
            return TargetResult.Done(output = null)
        }

        override suspend fun captureNodeTree(): NodeTreeCapture {
            val rowCount = 1 + rowShownAtEpochMillis.count { it <= System.currentTimeMillis() }
            val nodes = listOf(targetNode(id = "r/add", testTag = "add")) + (0 until rowCount).map { targetNode(id = "r/row-$it", testTag = "row") }
            return NodeTreeCapture.Captured(roots = nodes, json = JsonArray(emptyList()))
        }
    }

    /** Rows a, b and c, each a delete button whose row goes [deleteDelayMillis] after its click. */
    private class RowDeletedLateTarget(private val deleteDelayMillis: Long) : FakeScenarioTarget() {
        private val deletedAtEpochMillis = mutableMapOf<String, Long>()
        val clickedNodeIds = mutableListOf<String>()

        override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult {
            clickedNodeIds += node.id
            deletedAtEpochMillis.putIfAbsent(node.id, System.currentTimeMillis() + deleteDelayMillis)
            return TargetResult.Done(output = null)
        }

        override suspend fun captureNodeTree(): NodeTreeCapture {
            val now = System.currentTimeMillis()
            val shownNodeIds = listOf("r/a", "r/b", "r/c").filterNot { id -> deletedAtEpochMillis[id]?.let { it <= now } == true }
            return NodeTreeCapture.Captured(roots = shownNodeIds.map { targetNode(id = it, testTag = "delete") }, json = JsonArray(emptyList()))
        }
    }

    /** A save button that changes nothing on the screen when it is clicked. */
    private class UnchangingSaveButtonTarget : FakeScenarioTarget() {
        override suspend fun captureNodeTree(): NodeTreeCapture = NodeTreeCapture.Captured(roots = listOf(targetNode(id = "r/save", testTag = "save")), json = JsonArray(emptyList()))
    }

    /** A count that shows "1 item", then "2 items" from [changeAfterMillis] after it is first read. */
    private class CountChangingLaterTarget(private val changeAfterMillis: Long) : FakeScenarioTarget() {
        private var firstReadAtEpochMillis: Long? = null

        override suspend fun captureNodeTree(): NodeTreeCapture {
            val firstReadAt = firstReadAtEpochMillis ?: System.currentTimeMillis().also { firstReadAtEpochMillis = it }
            val text = if (System.currentTimeMillis() - firstReadAt < changeAfterMillis) "1 item" else "2 items"
            return NodeTreeCapture.Captured(roots = listOf(targetNode(id = "r/count", testTag = "count").copy(text = text)), json = JsonArray(emptyList()))
        }
    }

    private fun stepExecutorWithOps(runDirectory: Path, ops: Map<String, OpDefinition>, environmentVariables: Map<String, String>): StepExecutor {
        val resolver = TemplateResolver(environmentVariables = environmentVariables, accounts = emptyMap())
        val masker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList()), resolver::resolvedSecrets)
        val guard = EnvironmentGuard(allowedHosts = null, enabled = false)
        return StepExecutor(
            operationRunner = OperationRunner(ops = ops, services = ExternalServices(runDirectory.toFile()), resolver = resolver, masker = masker, guard = guard, commandsAllowed = false, defaultTimeoutMillis = 1_000),
            resolver = resolver,
            masker = masker,
            plan = ScenarioPlanRenderer(includesActorNames = false),
            guard = guard,
            evidenceSettings = EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()),
            defaultTimeoutMillis = 1_000,
            uiQuietMillis = 0,
            feedbackMillis = 1,
            runDirectory = runDirectory,
        )
    }

    private class ItemCountTarget : FakeScenarioTarget() {
        override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult = if (tool == "com.example.app.itemCount") TargetResult.Done(JsonObject(mapOf("count" to JsonPrimitive(2)))) else super.callTool(tool, arguments)
    }

    private class UiTreeEvidenceTarget : FakeScenarioTarget() {
        override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = listOf(
            CollectedEvidence(
                providerId = "com.example.inspector",
                providerVersion = "1.0.0",
                kind = "ui-tree",
                title = "UI tree",
                description = "The UI tree as the step left it.",
                mediaType = "application/json",
                json = JsonObject(emptyMap()),
                text = null,
                file = null,
            ),
        )
    }

    private companion object {
        const val ACTOR = "app"
        const val UI_QUIET_MILLIS = 100L
        const val UI_CHANGE_DELAY_MILLIS = 40L
        const val FEEDBACK_MILLIS = 200L
        val NO_EVIDENCE = EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet())
        val ITEM_COUNT_OPS = mapOf("itemCount" to OpDefinition(description = null, params = emptyMap(), implementation = OpImplementation.Tool(tool = "com.example.app.itemCount", arguments = JsonObject(emptyMap())), timeoutMillis = null))
    }
}
