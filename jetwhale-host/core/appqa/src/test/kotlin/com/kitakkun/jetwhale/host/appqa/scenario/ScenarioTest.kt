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
        assertEquals(configActors["admin"], bindings["admin"])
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
