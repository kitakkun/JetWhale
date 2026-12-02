package com.kitakkun.jetwhale.host.appqa

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppQaProjectTest {
    @Test
    fun `a run's copies of the committed scenarios read as scenarios, not as duplicates of them`() {
        val projectDirectory = Files.createTempDirectory("jetwhale-app-qa-project-test")
        val project = AppQaProject(projectDirectory)
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), SCENARIO_JSON)
        val copiesDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1/scenarios"))
        Files.writeString(copiesDirectory.resolve("orders.json"), SCENARIO_JSON)
        val config = assertNotNull(project.readConfig().config)

        val copies = project.readScenarioCopies(copiesDirectory, config)

        assertEquals(emptyList(), copies.problems)
        assertEquals(listOf("orders"), copies.scenarios.map { it.scenario.id })
        assertTrue(project.readScenarios(copiesDirectory, config).problems.any { it.problem.message.contains("ids are unique across the project's scenarios") })
    }
}

private val SCENARIO_JSON = """
    {"formatVersion": 1, "id": "orders", "title": "Orders", "items": [
      {"id": "cancel-order", "title": "Cancel an order", "intent": "Cancelling shows Cancelled.",
       "source": [{"diff": "app/src/Order.kt:10-20"}], "given": [],
       "steps": [{"do": {"node": {"testTag": "cancel"}, "action": "Click"}, "expect": [{"node": {"testTag": "status"}, "has": {"text": "Cancelled"}}]}]}
    ]}
""".trimIndent()
