package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.ActorRebindRecord
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.record.StopRecord
import com.kitakkun.jetwhale.host.appqa.record.UiSettleRecord
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownReportTest {
    private val report = MarkdownReport(labels = mapOf("bug" to "type: bug", "ux-concern" to "design"))

    @Test
    fun `a stopped item the evaluator categorized is a finding with its category and stop`() {
        val stoppedItem = itemRecord("counts", ItemOutcome.Stopped, attemptRecord(1, stepRecord(StepOutcome.Stopped, failures = emptyList(), stop = StopRecord(StopReason.UntilTimeout, "waited for the count", emptyList()))))
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "s/counts", category = "bug", severity = "major", summary = "Each click counts two.")))

        val markdown = report.render(runRecord(stoppedItem), evaluation, judgment = null, disputes = null)

        val findings = markdown.substringAfter("### Findings").substringBefore("###")
        assertContains(findings, "`s/counts` stopped — bug, major")
        assertContains(findings, "until-timeout: waited for the count")
    }

    @Test
    fun `a label that only repeats its category is left out, and a different one is named as the label`() {
        val bugItem = itemRecord("a", ItemOutcome.Failed, attemptRecord(1, stepRecord(StepOutcome.Failed, failures = listOf("expected x"), stop = null)))
        val uxConcernItem = itemRecord("b", ItemOutcome.Failed, attemptRecord(1, stepRecord(StepOutcome.Failed, failures = listOf("expected y"), stop = null)))
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "s/a", category = "bug"), ItemEvaluation(id = "s/b", category = "ux-concern")))

        val markdown = report.render(runRecord(bugItem, uxConcernItem), evaluation, judgment = null, disputes = null)

        assertFalse("type: bug" in markdown, markdown)
        assertContains(markdown, "`s/a` failed — bug\n")
        assertContains(markdown, "ux-concern (label: design)")
    }

    @Test
    fun `each actor bound to a new session after its session ended is listed, with what its launch did, and so is one that was not`() {
        val successfulRebind = ActorRebindRecord(scenarioId = "s", actor = "app", itemId = "after-crash", endedSessionId = "session-1", sessionId = "session-2", launchSummary = "started sh", failure = null, startedAtEpochMillis = 0, endedAtEpochMillis = 12_000)
        val failedRebind = successfulRebind.copy(itemId = "later", sessionId = null, launchSummary = null, failure = "no other session matches app")

        val markdown = report.render(runRecord().copy(actorRebinds = listOf(successfulRebind, failedRebind)), evaluation = null, judgment = null, disputes = null)

        val section = markdown.substringAfter("### Sessions that ended").substringBefore("###")
        assertContains(section, "- 🔄 `app` before `s/after-crash`: session session-1 ended; launch: started sh; bound to session session-2 (12 s)")
        assertContains(section, "- ❌ `app` before `s/later`: session session-1 ended; not bound again: no other session matches app (12 s)")
    }

    @Test
    fun `a disputed item is a finding with the supervisor's reason`() {
        val stoppedItem = itemRecord("dialog", ItemOutcome.Stopped, attemptRecord(1, stepRecord(StepOutcome.Stopped, failures = emptyList(), stop = StopRecord(StopReason.NotFound, "no close button", emptyList()))))

        val markdown = report.render(runRecord(stoppedItem), evaluation = null, judgment = null, disputes = Disputes(items = listOf(ItemDispute(id = "s/dialog", reason = "the button now reads Dismiss"))))

        assertContains(markdown.substringAfter("### Findings"), "disputed: the button now reads Dismiss")
    }

    @Test
    fun `a flaky item shows the first attempt's failure once, marked with its attempt`() {
        val flakyItem = itemRecord(
            "flaky",
            ItemOutcome.Flaky,
            attemptRecord(1, stepRecord(StepOutcome.Failed, failures = listOf("expected 1 -> saw 2"), stop = null)),
            attemptRecord(2, stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null)),
        )

        val findings = report.render(runRecord(flakyItem), evaluation = null, judgment = null, disputes = null).substringAfter("### Findings").substringBefore("###")

        assertEquals(1, Regex("attempt 1: expected 1 -> saw 2").findAll(findings).count(), findings)
        assertTrue("&gt;" !in findings, findings)
    }

    @Test
    fun `a probe shows what it probes in its finding and in its details`() {
        val probe = itemRecord("double-cancel", ItemOutcome.Failed, attemptRecord(1, stepRecord(StepOutcome.Failed, failures = listOf("expected no fee"), stop = null)))
            .copy(hypothesis = "A second cancel tap charges a fee.")

        val markdown = report.render(runRecord(probe), evaluation = null, judgment = null, disputes = null)

        assertContains(markdown.substringAfter("### Findings").substringBefore("###"), "probes: A second cancel tap charges a fee.")
        assertContains(markdown.substringAfter("<summary>Items"), "Probes: A second cancel tap charges a fee.")
    }

    @Test
    fun `a step that went on while the UI was still changing says so in its item's details`() {
        val settledStep = stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null).copy(uiSettle = UiSettleRecord(quietMillis = 300, waitedMillis = 320, settled = true))
        val unsettledStep = stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null).copy(index = 1, uiSettle = UiSettleRecord(quietMillis = 300, waitedMillis = 5_000, settled = false))

        val details = report.render(runRecord(itemRecord("clock", ItemOutcome.Passed, attemptRecord(1, settledStep, unsettledStep))), evaluation = null, judgment = null, disputes = null).substringAfter("<summary>Items")

        assertContains(details, "step 0: passed in 1 ms\n")
        assertContains(details, "step 1: passed in 1 ms (UI still changing after 5000 ms)")
    }

    @Test
    fun `a step whose action changed nothing in time is an observation, in a passed item too, and is marked in its item's details`() {
        val stepWithNoVisibleResponse = stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null).copy(index = 1, sentence = "clicks [tag=save]", actionSentence = "clicks [tag=save]", noVisibleResponseWithinMillis = 500)
        val stepWithVisibleResponse = stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null)

        val markdown = report.render(runRecord(itemRecord("save", ItemOutcome.Passed, attemptRecord(1, stepWithVisibleResponse, stepWithNoVisibleResponse))), evaluation = null, judgment = null, disputes = null)

        val observations = markdown.substringAfter("### Observations").substringBefore("###")
        assertEquals(listOf("- `obs-1` `s` action (clicks [tag=save]): no visible response; app's UI tree did not change within 500 ms; once, in `s/save`"), observations.lines().filter { it.startsWith("- ") })
        assertContains(markdown.substringAfter("<summary>Items"), "step 1: passed in 1 ms (no visible response within 500 ms)")
    }

    @Test
    fun `an observation the evaluator categorized is a finding by severity and stays among the observations, and one it found no finding in says why`() {
        val addToCartStep = stepRecord(StepOutcome.Passed, failures = emptyList(), stop = null).copy(sentence = "clicks [tag=add]", actionSentence = "clicks [tag=add]", noVisibleResponseWithinMillis = 500)
        val closeDialogStep = addToCartStep.copy(index = 1, sentence = "clicks [tag=close]", actionSentence = "clicks [tag=close]")
        val failedItem = itemRecord("total", ItemOutcome.Failed, attemptRecord(1, stepRecord(StepOutcome.Failed, failures = listOf("expected 3"), stop = null)))
        val evaluation = Evaluation(
            items = listOf(ItemEvaluation(id = "s/total", category = "bug", severity = "minor", summary = "The total is off.")),
            observations = listOf(
                ObservationEvaluation(id = "obs-1", category = "ux-concern", severity = "major", summary = "Add to cart gives no feedback.", basis = listOf("cart.md#add")),
                ObservationEvaluation(id = "obs-2", summary = "The dialog finding covers it.", basis = listOf("s/dialog")),
            ),
        )

        val markdown = report.render(runRecord(failedItem, itemRecord("add", ItemOutcome.Passed, attemptRecord(1, addToCartStep)), itemRecord("again", ItemOutcome.Passed, attemptRecord(1, addToCartStep, closeDialogStep))), evaluation, judgment = null, disputes = null)

        val findings = markdown.substringAfter("### Findings").substringBefore("###").lines().filter { it.startsWith("- ") }
        assertEquals(listOf("- **clicks [tag=add]** `obs-1` observed 2 times — ux-concern (label: design), major", "- **total** `s/total` failed — bug, minor"), findings)
        val observations = markdown.substringAfter("### Observations").substringBefore("###")
        assertContains(observations, "- `obs-1` `s` action (clicks [tag=add]): no visible response; app's UI tree did not change within 500 ms; 2 times, in `s/add`, `s/again`\n  - evaluated: ux-concern (label: design), under Findings")
        assertContains(observations, "  - evaluated: no finding — The dialog finding covers it.")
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
        scenarioId = "s",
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

    private fun stepRecord(outcome: StepOutcome, failures: List<String>, stop: StopRecord?) = StepRecord(
        index = 0,
        on = "app",
        sentence = "",
        actionSentence = null,
        startedAtEpochMillis = 0,
        endedAtEpochMillis = 1,
        outcome = outcome,
        failures = failures,
        stop = stop,
        captured = emptyMap(),
        operations = emptyList(),
        evidence = emptyList(),
        judgedByCoordinates = false,
        localeSensitive = false,
        uiSettle = null,
        noVisibleResponseWithinMillis = null,
    )
}
