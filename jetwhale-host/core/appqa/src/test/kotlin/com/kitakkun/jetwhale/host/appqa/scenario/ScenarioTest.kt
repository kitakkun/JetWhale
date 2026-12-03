package com.kitakkun.jetwhale.host.appqa.scenario

import kotlin.test.Test
import kotlin.test.assertEquals

class ScenarioTest {
    @Test
    fun `a scenario's actor keeps what it binds and takes the rest from the config's actor of the same name`() {
        val scenario = scenarioWithActors(mapOf(DEFAULT_ACTOR to binding(appName = null, deviceName = "Pixel 9", requires = listOf("platform:android"))))
        val configActors = mapOf(
            DEFAULT_ACTOR to binding(appName = "Demo", deviceName = "Pixel 8", requires = listOf("plugin:com.example.inspector")),
            "admin" to binding(appName = "Admin console", deviceName = null, requires = emptyList()),
        )

        val bindings = scenario.actorBindingsOver(configActors)

        assertEquals(binding(appName = "Demo", deviceName = "Pixel 9", requires = listOf("plugin:com.example.inspector", "platform:android")), bindings[DEFAULT_ACTOR])
    }

    @Test
    fun `a config actor the scenario does not declare is not bound with it`() {
        val scenario = scenarioWithActors(mapOf("desktop" to binding(appName = "Demo", deviceName = null, requires = emptyList())))
        val configActors = mapOf(DEFAULT_ACTOR to binding(appName = "Demo", deviceName = null, requires = emptyList()))

        assertEquals(setOf("desktop"), scenario.actorBindingsOver(configActors).keys)
    }

    @Test
    fun `an item uses the actors its expectations and captures look at, not only the one it acts on`() {
        val selector = NodeSelector(testTag = "status", text = null, textContains = null, contentDescription = null, role = null, resourceId = null, within = null, nth = null)
        val step = ScenarioStep(
            on = "alice",
            action = StepAction.TapPoint(x = 10, y = 10),
            actionRunCount = 1,
            until = null,
            expectations = listOf(Expectation(Condition.Node(on = "bob", selector = selector, absent = false, has = null), holdMillis = null)),
            captures = listOf(Capture.FromNode(name = "status", on = "carol", selector = selector, regex = null)),
            timeoutMillis = null,
            note = null,
        )
        val item = ScenarioItem(id = "share", title = "Sharing", intent = "Bob sees what Alice shares.", hypothesis = null, sources = emptyList(), given = emptyList(), requires = emptyList(), skip = null, steps = listOf(step), cleanup = emptyList())

        assertEquals(setOf("alice", "bob", "carol"), item.actorsUsed)
    }

    private fun binding(appName: String?, deviceName: String?, requires: List<String>) = ActorBinding(
        appName = appName,
        sessionName = null,
        deviceName = deviceName,
        deviceId = null,
        deviceSerial = null,
        androidPackage = null,
        requires = requires,
    )

    private fun scenarioWithActors(actors: Map<String, ActorBinding>) = Scenario(
        id = "demo",
        title = "Demo",
        actors = actors,
        items = emptyList(),
        coveredByTests = emptyList(),
        unitTestCandidates = emptyList(),
    )
}
