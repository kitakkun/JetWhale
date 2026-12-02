package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ItemRunnerTest {
    @Test
    fun `a flaky item records each attempt once in the record and in the live view`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-item-runner-test")
        val target = NodeShownOnSecondTapTarget()
        val liveAttemptLists = mutableListOf<List<AttemptRecord>>()

        val itemRun = itemRunner(runDirectory).run(
            item = tapThenExpectDoneItem(),
            actors = BoundActors(targets = mapOf(ACTOR to target), sessionIds = mapOf(ACTOR to "session-1"), bindings = emptyMap(), unboundActors = emptySet(), capabilities = emptyMap()),
            evidenceDirectory = runDirectory.resolve("evidence"),
            onAttemptChanged = { liveAttemptLists += it },
        )

        assertEquals(ItemOutcome.Flaky, itemRun.outcome)
        assertEquals(listOf(1, 2), itemRun.attempts.map(AttemptRecord::attempt))
        assertEquals(listOf(1, 2), liveAttemptLists.last().map(AttemptRecord::attempt))
    }

    private class NodeShownOnSecondTapTarget : FakeScenarioTarget() {
        private var tapCount = 0

        override suspend fun tap(x: Int, y: Int): TargetResult {
            tapCount++
            return super.tap(x, y)
        }

        override suspend fun captureNodeTree(): NodeTreeCapture = if (tapCount >= 2) {
            NodeTreeCapture.Captured(roots = listOf(targetNode(id = "1", testTag = DONE_TAG)), json = JsonArray(emptyList()))
        } else {
            super.captureNodeTree()
        }
    }

    private fun tapThenExpectDoneItem() = ScenarioItem(
        id = "tap-shows-done",
        title = "Tapping shows Done",
        intent = "A tap shows the Done label.",
        sources = emptyList(),
        given = emptyList(),
        requires = emptyList(),
        skip = null,
        steps = listOf(
            ScenarioStep(
                on = ACTOR,
                action = StepAction.TapPoint(x = 10, y = 10),
                until = null,
                expectations = listOf(Condition.Node(on = ACTOR, selector = testTagSelector(DONE_TAG), absent = false, has = null)),
                captures = emptyList(),
                timeoutMillis = 300,
                note = null,
            ),
        ),
        cleanup = emptyList(),
    )

    private fun testTagSelector(testTag: String) = NodeSelector(testTag = testTag, text = null, textContains = null, contentDescription = null, role = null, resourceId = null, within = null, nth = null)

    private fun itemRunner(runDirectory: Path): ItemRunner {
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = emptyMap())
        val masker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList()), resolver::resolvedSecrets)
        val guard = EnvironmentGuard(allowedHosts = null, enabled = false)
        val services = ExternalServices(runDirectory.toFile())
        val operationRunner = OperationRunner(ops = emptyMap(), services = services, resolver = resolver, masker = masker, guard = guard, commandsAllowed = false, defaultTimeoutMillis = 1_000)
        val stepExecutor = StepExecutor(
            operationRunner = operationRunner,
            resolver = resolver,
            masker = masker,
            plan = ScenarioPlanRenderer(includesActorNames = false),
            guard = guard,
            evidenceSettings = EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()),
            defaultTimeoutMillis = 1_000,
        )
        return ItemRunner(
            stepExecutor = stepExecutor,
            stateReacher = StateReacher(states = emptyMap(), operationRunner = operationRunner, stepExecutor = stepExecutor, resolver = resolver, services = services),
            operationRunner = operationRunner,
            flakyRetry = true,
            supervisorEnabled = true,
            itemWallMillis = 60_000,
        )
    }

    private companion object {
        const val ACTOR = "app"
        const val DONE_TAG = "done"
    }
}
