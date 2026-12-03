package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.ActorRebindRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.record.StopRecord
import com.kitakkun.jetwhale.host.appqa.report.Disputes
import com.kitakkun.jetwhale.host.appqa.report.Evaluation
import com.kitakkun.jetwhale.host.appqa.report.ItemDispute
import com.kitakkun.jetwhale.host.appqa.report.ItemEvaluation
import com.kitakkun.jetwhale.host.appqa.report.ObservationEvaluation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppQaRunUiStatesTest {
    @Test
    fun `a failure shows the evaluator's category, without a label that only repeats it`() {
        val record = runRecord(RunPhase.Done, listOf(itemRecord("cancel", ItemOutcome.Failed, steps = emptyList(), hypothesis = null)))
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "orders/cancel", category = "bug", severity = "major")))

        val run = runSnapshot(record, evaluation, disputes = null).toUiState(selectedItemId = "orders/cancel", nowEpochMillis = 0L)

        assertEquals("bug", run.items.single().category)
        assertEquals("major", run.selectedItem?.severity)
    }

    @Test
    fun `a probe is marked in the list and carries its hypothesis into its details and finding`() {
        val record = runRecord(
            RunPhase.Done,
            listOf(
                itemRecord("cancel", ItemOutcome.Passed, steps = emptyList(), hypothesis = null),
                itemRecord("cancel-twice", ItemOutcome.Failed, steps = emptyList(), hypothesis = "a second tap cancels the order again"),
            ),
        )

        val run = runSnapshot(record, evaluation = null, disputes = null).toUiState(selectedItemId = "orders/cancel-twice", nowEpochMillis = 0L)

        assertEquals(listOf(false, true), run.items.map(AppQaItemRowUiState::isProbe))
        assertEquals("a second tap cancels the order again", run.selectedItem?.hypothesis)
        assertEquals("a second tap cancels the order again", (run.endSections.findings.single() as AppQaItemFindingUiState).hypothesis)
    }

    @Test
    fun `an actor whose session ended is listed with whether it was bound again`() {
        val record = runRecord(RunPhase.Done, listOf(itemRecord("cancel", ItemOutcome.Passed, steps = emptyList(), hypothesis = null))).copy(
            actorRebinds = listOf(
                ActorRebindRecord(scenarioId = "orders", actor = "app", itemId = "cancel", endedSessionId = "s1", sessionId = "s2", launchSummary = null, failure = null, startedAtEpochMillis = 0L, endedAtEpochMillis = 1_000L),
                ActorRebindRecord(scenarioId = "orders", actor = "phone", itemId = "pay", endedSessionId = "s3", sessionId = null, launchSummary = null, failure = "no session within 60 s", startedAtEpochMillis = 0L, endedAtEpochMillis = 60_000L),
            ),
        )

        val rebinds = runSnapshot(record, evaluation = null, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 0L).endSections.actorRebinds

        assertEquals(
            listOf(
                AppQaActorRebindUiState(actor = "app", itemId = "orders/cancel", rebound = true, failure = null),
                AppQaActorRebindUiState(actor = "phone", itemId = "orders/pay", rebound = false, failure = "no session within 60 s"),
            ),
            rebinds,
        )
    }

    @Test
    fun `steps with no visible response are grouped into observations, and a categorized one is a finding among the items`() {
        val stepWithNoVisibleResponse = stepRecord(evidence = emptyList()).copy(outcome = StepOutcome.Passed, noVisibleResponseWithinMillis = 500L)
        val record = runRecord(
            RunPhase.Done,
            listOf(
                itemRecord("save", ItemOutcome.Passed, steps = listOf(stepWithNoVisibleResponse), hypothesis = null),
                itemRecord("save-twice", ItemOutcome.Failed, steps = listOf(stepWithNoVisibleResponse, stepWithNoVisibleResponse.copy(index = 1)), hypothesis = null),
            ),
        )
        val evaluation = Evaluation(
            items = listOf(ItemEvaluation(id = "orders/save-twice", category = "bug", severity = "minor")),
            observations = listOf(ObservationEvaluation(id = "obs-1", category = "ux-concern", severity = "major", summary = "No feedback while saving.", basis = listOf("run.json"))),
        )

        val sections = runSnapshot(record, evaluation, disputes = null).toUiState(selectedItemId = "orders/save", nowEpochMillis = 0L).endSections

        val observation = sections.observations.single()
        assertEquals(3, observation.occurrenceCount)
        assertEquals(listOf("orders/save", "orders/save-twice"), observation.itemIds)
        assertEquals("ux-concern (label: design)", observation.evaluatedCategory)
        assertEquals(listOf("obs-1", "orders/save-twice"), sections.findings.map { if (it is AppQaObservationFindingUiState) it.observation.observationId else (it as AppQaItemFindingUiState).itemId })
    }

    @Test
    fun `an observation the evaluator weighed without a category carries its summary and is no finding`() {
        val record = runRecord(RunPhase.Done, listOf(itemRecord("save", ItemOutcome.Passed, steps = listOf(stepRecord(evidence = emptyList()).copy(noVisibleResponseWithinMillis = 500L)), hypothesis = null)))
        val evaluation = Evaluation(observations = listOf(ObservationEvaluation(id = "obs-1", summary = "The next step waits for it.", basis = listOf("run.json"))))

        val sections = runSnapshot(record, evaluation, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 0L).endSections

        assertEquals("The next step waits for it.", sections.observations.single().noFindingSummary)
        assertTrue(sections.findings.isEmpty())
    }

    @Test
    fun `a label that says more than its category is named as the label`() {
        val record = runRecord(RunPhase.Done, listOf(itemRecord("cancel", ItemOutcome.Failed, steps = emptyList(), hypothesis = null)))
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "orders/cancel", category = "ux-concern")))

        assertEquals("ux-concern (label: design)", runSnapshot(record, evaluation, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 0L).items.single().category)
    }

    @Test
    fun `findings include a stopped item the evaluator categorized and a disputed one, worst first`() {
        val record = runRecord(
            RunPhase.Done,
            listOf(
                itemRecord("passed", ItemOutcome.Passed, steps = emptyList(), hypothesis = null),
                itemRecord("failed", ItemOutcome.Failed, steps = emptyList(), hypothesis = null),
                itemRecord("stopped", ItemOutcome.Stopped, steps = emptyList(), hypothesis = null),
                itemRecord("disputed", ItemOutcome.Stopped, steps = emptyList(), hypothesis = null),
            ),
        )
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "orders/stopped", category = "bug", severity = "major")))
        val disputes = Disputes(items = listOf(ItemDispute(id = "orders/disputed", reason = "the spec moved the button")))

        val run = runSnapshot(record, evaluation, disputes).toUiState(selectedItemId = "orders/disputed", nowEpochMillis = 0L)
        val findings = run.endSections.findings

        assertEquals(listOf("orders/stopped", "orders/failed", "orders/disputed"), findings.filterIsInstance<AppQaItemFindingUiState>().map(AppQaItemFindingUiState::itemId))
        assertEquals("bug", (findings.first() as AppQaItemFindingUiState).category)
        assertEquals("the spec moved the button", (findings.last() as AppQaItemFindingUiState).disputeReason)
        assertTrue(run.items.single { it.itemId == "orders/disputed" }.disputed)
        assertEquals("the spec moved the button", run.selectedItem?.disputeReason)
    }

    @Test
    fun `a stop is spelled as run json spells it`() {
        val step = stepRecord(evidence = emptyList()).copy(stop = StopRecord(reason = StopReason.UntilTimeout, message = "waited 5 s", candidates = emptyList()))
        val record = runRecord(RunPhase.Done, listOf(itemRecord("send", ItemOutcome.Stopped, steps = listOf(step), hypothesis = null)))

        val item = assertNotNull(runSnapshot(record, evaluation = null, disputes = null).toUiState(selectedItemId = "orders/send", nowEpochMillis = 0L).selectedItem)

        assertEquals("until-timeout: waited 5 s", item.steps.single().stop)
    }

    @Test
    fun `the end sections are still to come until the run is done`() {
        val items = listOf(itemRecord("cancel", ItemOutcome.Passed, steps = emptyList(), hypothesis = null))

        assertTrue(runSnapshot(runRecord(RunPhase.Evaluating, items), evaluation = null, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 0L).endSections.evaluating)
        assertFalse(runSnapshot(runRecord(RunPhase.Done, items), evaluation = null, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 0L).endSections.evaluating)
    }

    @Test
    fun `a live run counts its elapsed time up to now`() {
        val record = runRecord(RunPhase.Running, listOf(itemRecord("cancel", ItemOutcome.Running, steps = emptyList(), hypothesis = null)))

        assertEquals(5_000L, runSnapshot(record, evaluation = null, disputes = null).toUiState(selectedItemId = null, nowEpochMillis = 1_005_000L).elapsedMillis)
    }

    @Test
    fun `evidence is grouped by actor and then by provider, with images apart from the rest`() {
        val step = stepRecord(
            evidence = listOf(
                evidenceRecord(actor = "alice", providerId = "mirror", mediaType = "image/png", path = "evidence/alice.png"),
                evidenceRecord(actor = "alice", providerId = "network", mediaType = "text/plain", path = null),
                evidenceRecord(actor = "bob", providerId = "mirror", mediaType = "image/png", path = "/elsewhere/bob.png"),
            ),
        )
        val record = runRecord(RunPhase.Done, listOf(itemRecord("send", ItemOutcome.Failed, steps = listOf(step), hypothesis = null)))

        val item = assertNotNull(runSnapshot(record, evaluation = null, disputes = null).toUiState(selectedItemId = "orders/send", nowEpochMillis = 0L).selectedItem)
        val evidence = item.steps.single().evidence

        assertEquals(listOf("alice", "bob"), evidence.map(AppQaActorEvidenceUiState::actor))
        val aliceProviderEvidence = evidence.first().providerEvidence
        assertEquals(listOf("mirror", "network"), aliceProviderEvidence.map(AppQaProviderEvidenceUiState::providerIdWithVersion))
        assertEquals(FIXTURE_RUN_DIRECTORY.resolve("evidence/alice.png").toString(), aliceProviderEvidence.first().images.single().file)
        assertEquals("log line", aliceProviderEvidence.last().entries.single().body)
        assertEquals("/elsewhere/bob.png", evidence.last().providerEvidence.single().images.single().file)
    }
}
