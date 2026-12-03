package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.SkipReason
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ItemRunnerTest {
    @Test
    fun `a flaky item records each attempt once in the record and in the live view`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-item-runner-test")
        val target = NodeShownOnSecondTapTarget()
        val liveAttemptLists = mutableListOf<List<AttemptRecord>>()

        val runParts = UnconfiguredRunParts(runDirectory)
        val stepExecutor = runParts.stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)

        val itemRun = runParts.itemRunnerWithFlakyRetry(stepExecutor).run(
            item = tapThenExpectDoneItem(),
            actors = BoundActors(targets = mapOf(ACTOR to target), sessionIds = mapOf(ACTOR to "session-1"), bindings = emptyMap(), unboundActors = emptySet(), capabilities = emptyMap()),
            evidenceDirectory = runDirectory.resolve("evidence"),
            onAttemptChanged = { liveAttemptLists += it },
        )

        assertEquals(ItemOutcome.Flaky, itemRun.outcome)
        assertEquals(listOf(1, 2), itemRun.attempts.map(AttemptRecord::attempt))
        assertEquals(listOf(1, 2), liveAttemptLists.last().map(AttemptRecord::attempt))
    }

    @Test
    fun `an item is skipped when an actor it uses lacks a capability its binding requires`() {
        val binding = ActorBinding(appName = null, sessionName = null, deviceName = null, deviceId = null, deviceSerial = null, androidPackage = null, requires = listOf("device"))
        val actors = BoundActors(targets = mapOf(ACTOR to FakeScenarioTarget()), sessionIds = mapOf(ACTOR to "session-1"), bindings = mapOf(ACTOR to binding), unboundActors = emptySet(), capabilities = mapOf(ACTOR to setOf("plugin:com.example.inspector")))

        val precondition = tapThenExpectDoneItem().preconditionIn(actors, declaredCapabilities = emptySet())

        assertEquals(ItemOutcome.Skipped, precondition?.outcome)
        assertEquals("device, which the environment lacks", precondition?.reason)
    }

    @Test
    fun `an item of an actor no session matches is skipped as needing a session that matches it`() {
        val actors = BoundActors(targets = emptyMap(), sessionIds = emptyMap(), bindings = emptyMap(), unboundActors = setOf(ACTOR), capabilities = emptyMap())

        val precondition = tapThenExpectDoneItem().preconditionIn(actors, declaredCapabilities = emptySet())

        assertEquals(SkipReason.DevicesUnavailable to "a session that matches actor $ACTOR", precondition?.skipReason to precondition?.reason)
    }

    @Test
    fun `an app whose session ends during an item fails it, saying the session ended`() = runBlocking<Unit> {
        val itemRun = runTapThenExpectDone(SessionEndedByTapTarget(connectedAtStart = true))

        assertEquals(ItemOutcome.Failed, itemRun.outcome)
        val failures = itemRun.attempts.first().steps.flatMap(StepRecord::failures)
        assertTrue(failures.any { it.startsWith("$SESSION_ENDED: ") }, failures.toString())
    }

    @Test
    fun `an item whose app's session ended is not retried as flaky`() = runBlocking<Unit> {
        val itemRun = runTapThenExpectDone(SessionEndedByTapTarget(connectedAtStart = true))

        assertEquals(listOf(1), itemRun.attempts.map(AttemptRecord::attempt))
    }

    @Test
    fun `an item that starts after the app's session ended is blocked`() = runBlocking<Unit> {
        val itemRun = runTapThenExpectDone(SessionEndedByTapTarget(connectedAtStart = false))

        assertEquals(ItemOutcome.Blocked, itemRun.outcome)
    }

    @Test
    fun `an item's record carries its hypothesis`() {
        val itemRecord = pendingItemRecord("s", tapThenExpectDoneItem().copy(hypothesis = "A double tap shows Done twice."), plan = emptyList(), itemSha256 = "", sourceFileSha256 = emptyMap())

        assertEquals("A double tap shows Done twice.", itemRecord.hypothesis)
    }

    @Test
    fun `the platform an actor's app reports decides an item's platform requirement over a declared one`() {
        val item = tapThenExpectDoneItem().copy(requires = listOf("platform:android"))
        fun actorsWithCapabilities(capabilities: Set<String>) = BoundActors(targets = mapOf(ACTOR to FakeScenarioTarget()), sessionIds = mapOf(ACTOR to "session-1"), bindings = emptyMap(), unboundActors = emptySet(), capabilities = mapOf(ACTOR to capabilities))

        val desktopPrecondition = item.preconditionIn(actorsWithCapabilities(setOf("platform:desktop")), declaredCapabilities = setOf("platform:android"))
        val unknownPlatformPrecondition = item.preconditionIn(actorsWithCapabilities(emptySet()), declaredCapabilities = setOf("platform:android"))

        assertEquals(SkipReason.PlatformUnavailable, desktopPrecondition?.skipReason)
        assertEquals(null, unknownPlatformPrecondition)
    }

    private suspend fun runTapThenExpectDone(target: ScenarioTarget): ItemRunner.ItemRun {
        val runDirectory = Files.createTempDirectory("jetwhale-item-runner-test")
        val runParts = UnconfiguredRunParts(runDirectory)
        val stepExecutor = runParts.stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)
        return runParts.itemRunnerWithFlakyRetry(stepExecutor).run(
            item = tapThenExpectDoneItem(),
            actors = BoundActors(targets = mapOf(ACTOR to target), sessionIds = mapOf(ACTOR to "session-1"), bindings = emptyMap(), unboundActors = emptySet(), capabilities = emptyMap()),
            evidenceDirectory = runDirectory.resolve("evidence"),
            onAttemptChanged = {},
        )
    }

    /** An app that is gone once tapped: its session ends and its UI tree can no longer be read. */
    private class SessionEndedByTapTarget(connectedAtStart: Boolean) : FakeScenarioTarget() {
        private var isConnected = connectedAtStart

        override suspend fun isSessionConnected(): Boolean = isConnected

        override suspend fun tap(x: Int, y: Int): TargetResult {
            isConnected = false
            return super.tap(x, y)
        }

        override suspend fun captureNodeTree(): NodeTreeCapture = if (isConnected) super.captureNodeTree() else NodeTreeCapture.Unavailable("'getNodeTree' is not offered in session 'session-1'")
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
        hypothesis = null,
        sources = emptyList(),
        given = emptyList(),
        requires = emptyList(),
        skip = null,
        steps = listOf(
            ScenarioStep(
                on = ACTOR,
                action = StepAction.TapPoint(x = 10, y = 10),
                actionRunCount = 1,
                until = null,
                expectations = listOf(Expectation(Condition.Node(on = ACTOR, selector = testTagSelector(DONE_TAG), absent = false, has = null), holdMillis = null)),
                captures = emptyList(),
                timeoutMillis = 300,
                note = null,
            ),
        ),
        cleanup = emptyList(),
    )

    private fun testTagSelector(testTag: String) = NodeSelector(testTag = testTag, text = null, textContains = null, contentDescription = null, role = null, resourceId = null, within = null, nth = null)

    private companion object {
        const val ACTOR = "app"
        const val DONE_TAG = "done"
    }
}
