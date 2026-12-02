package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.scenario.HttpRequestTemplate
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StepExecutorTest {
    @Test
    fun `evidence written to a file is recorded relative to the run directory`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = true, disabledProviderIds = emptySet(), disabledKinds = emptySet()))
        val step = ScenarioStep(on = ACTOR, action = StepAction.TapPoint(x = 10, y = 10), until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to UiTreeEvidenceTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence/demo/item/step-00"))

        val path = assertNotNull(result.record.evidence.single().path)
        assertEquals("evidence/demo/item/step-00/$ACTOR/com.example.inspector-ui-tree.json", path)
        assertTrue(Files.isRegularFile(runDirectory.resolve(path)))
    }

    @Test
    fun `a step whose request does not succeed stops, even with no expectation left to fail`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-step-executor-test")
        val stepExecutor = UnconfiguredRunParts(runDirectory).stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()))
        val request = HttpRequestTemplate(method = "POST", url = TemplatedText("http://127.0.0.1:1/orders"), headers = emptyMap(), body = null, timeoutMillis = 2_000)
        val step = ScenarioStep(on = ACTOR, action = StepAction.Http(request), until = null, expectations = emptyList(), captures = emptyList(), timeoutMillis = 1_000, note = null)

        val result = stepExecutor.runStep(step, index = 0, binding = StepBinding(mapOf(ACTOR to FakeScenarioTarget())) { it }, scope = ResolutionScope.Scenario, evidenceDirectory = runDirectory.resolve("evidence"))

        assertEquals(StepOutcome.Stopped, result.record.outcome)
        assertEquals(StopReason.ActionRefused, result.record.stop?.reason)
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
    }
}
