package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import kotlin.test.Test
import kotlin.test.assertEquals

class RunObservationTest {
    @Test
    fun `an action that drew an observation in several items and attempts is one observation, counted, with each item once`() {
        val addToCartStep = stepRecord(index = 0, actionSentence = "clicks [tag=add]", noVisibleResponseWithinMillis = 500)
        val placeOrderStep = stepRecord(index = 1, actionSentence = "clicks [tag=place-order]", noVisibleResponseWithinMillis = 500)
        val runRecord = runRecord(
            itemRecord("total", ItemOutcome.Failed, attemptRecord(1, addToCartStep), attemptRecord(2, addToCartStep)),
            itemRecord("order", ItemOutcome.Passed, attemptRecord(1, addToCartStep, placeOrderStep)),
            itemRecord("quiet", ItemOutcome.Passed, attemptRecord(1, addToCartStep.copy(noVisibleResponseWithinMillis = null))),
        )

        val observations = runRecord.observations()

        assertEquals(
            listOf(
                RunObservation(id = "obs-1", scenarioId = "cart", actor = "app", actionSentence = "clicks [tag=add]", noVisibleResponseWithinMillis = 500, occurrenceCount = 3, qualifiedItemIds = listOf("cart/total", "cart/order")),
                RunObservation(id = "obs-2", scenarioId = "cart", actor = "app", actionSentence = "clicks [tag=place-order]", noVisibleResponseWithinMillis = 500, occurrenceCount = 1, qualifiedItemIds = listOf("cart/order")),
            ),
            observations,
        )
    }

    @Test
    fun `one action followed by different waits and checks is one observation, named by the action alone`() {
        val addToCartStepWaitingForLine = stepRecord(index = 0, actionSentence = "clicks [tag=add]", noVisibleResponseWithinMillis = 500).copy(sentence = "clicks [tag=add]; wait until [tag=cart-line] is shown")
        val addToCartStepExpectingTotal = addToCartStepWaitingForLine.copy(sentence = "clicks [tag=add]; expect [tag=total] is shown")
        val runRecord = runRecord(
            itemRecord("line", ItemOutcome.Passed, attemptRecord(1, addToCartStepWaitingForLine)),
            itemRecord("total", ItemOutcome.Passed, attemptRecord(1, addToCartStepExpectingTotal)),
        )

        assertEquals(listOf(Triple("obs-1", "clicks [tag=add]", listOf("cart/line", "cart/total"))), runRecord.observations().map { Triple(it.id, it.actionSentence, it.qualifiedItemIds) })
    }

    @Test
    fun `the same action in another scenario is another observation`() {
        val addToCartStep = stepRecord(index = 0, actionSentence = "clicks [tag=add]", noVisibleResponseWithinMillis = 500)
        val runRecord = runRecord(
            itemRecord("total", ItemOutcome.Passed, attemptRecord(1, addToCartStep)),
            itemRecord("total", ItemOutcome.Passed, attemptRecord(1, addToCartStep)).copy(scenarioId = "wishlist"),
        )

        assertEquals(listOf("obs-1" to listOf("cart/total"), "obs-2" to listOf("wishlist/total")), runRecord.observations().map { it.id to it.qualifiedItemIds })
    }

    private fun runRecord(vararg items: ItemRecord) = RunRecord(
        schemaVersion = 1,
        runId = "r",
        phase = RunPhase.Done,
        startedAtEpochMillis = 0,
        finishedAtEpochMillis = 1,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "0", actors = emptyMap(), capabilities = emptyList(), guard = ""),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = items.toList(),
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )

    private fun itemRecord(id: String, outcome: ItemOutcome, vararg attempts: AttemptRecord) = ItemRecord(
        scenarioId = "cart",
        id = id,
        title = id,
        intent = id,
        hypothesis = null,
        sources = emptyList(),
        actors = emptyList(),
        platforms = emptyList(),
        plan = emptyList(),
        outcome = outcome,
        attempts = attempts.toList(),
        cleanup = emptyList(),
        skipReason = null,
        skipNeeds = null,
        blockedReason = null,
        itemSha256 = "",
        sourceFileSha256 = emptyMap(),
    )

    private fun attemptRecord(number: Int, vararg steps: StepRecord) = AttemptRecord(attempt = number, startedAtEpochMillis = 0, endedAtEpochMillis = 1, states = emptyList(), steps = steps.toList())

    private fun stepRecord(index: Int, actionSentence: String, noVisibleResponseWithinMillis: Long?) = StepRecord(
        index = index,
        on = "app",
        sentence = actionSentence,
        actionSentence = actionSentence,
        startedAtEpochMillis = 0,
        endedAtEpochMillis = 1,
        outcome = StepOutcome.Passed,
        failures = emptyList(),
        stop = null,
        captured = emptyMap(),
        operations = emptyList(),
        evidence = emptyList(),
        judgedByCoordinates = false,
        localeSensitive = false,
        uiSettle = null,
        noVisibleResponseWithinMillis = noVisibleResponseWithinMillis,
    )
}
