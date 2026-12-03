package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import java.nio.file.Files
import java.nio.file.Path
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
        assertTrue(project.readScenarios(listOf(copiesDirectory), config, previousRunDirectory = null).problems.any { it.problem.message.contains("ids are unique across the project's scenarios") })
    }

    @Test
    fun `two scenarios with one id are refused even when their item ids differ`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        val scenariosDirectory = Files.createDirectories(project.scenariosDirectory)
        Files.writeString(scenariosDirectory.resolve("orders.json"), SCENARIO_JSON)
        Files.writeString(scenariosDirectory.resolve("orders-copy.json"), SCENARIO_JSON.replace("cancel-order", "cancel-order-again"))
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(scenariosDirectory), config, previousRunDirectory = null)

        assertTrue(readings.problems.any { it.problem.message.startsWith("scenario id 'orders' is also used in") }, readings.problems.toString())
        assertEquals(emptyList(), readings.scenarios)
    }

    @Test
    fun `several paths read as one set of scenarios`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        val workDirectory = Files.createDirectories(project.appQaDirectory.resolve("work"))
        Files.writeString(workDirectory.resolve("labels.json"), SCENARIO_JSON.replace("\"orders\"", "\"labels\"").replace("cancel-order", "new-label"))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), SCENARIO_JSON)
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(workDirectory, project.scenariosDirectory), config, previousRunDirectory = null)

        assertEquals(emptyList(), readings.problems)
        assertEquals(listOf("labels", "orders"), readings.scenarios.map { it.scenario.id })
    }

    @Test
    fun `an item id used in two of the paths is refused`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        val workFile = Files.writeString(Files.createDirectories(project.appQaDirectory.resolve("work")).resolve("labels.json"), SCENARIO_JSON.replace("\"orders\"", "\"labels\""))
        val draftFile = Files.writeString(Files.createDirectories(project.appQaDirectory.resolve("drafts")).resolve("orders.json"), SCENARIO_JSON)
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(workFile, draftFile), config, previousRunDirectory = null)

        assertTrue(readings.problems.any { it.problem.message.startsWith("item id 'cancel-order' is also used in") }, readings.problems.toString())
    }

    @Test
    fun `two scenario files with one name in two paths are refused`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        val workDirectory = Files.createDirectories(project.appQaDirectory.resolve("work"))
        Files.writeString(workDirectory.resolve("orders.json"), SCENARIO_JSON.replace("\"orders\"", "\"labels\"").replace("cancel-order", "new-label"))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), SCENARIO_JSON)
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(workDirectory, project.scenariosDirectory), config, previousRunDirectory = null)

        assertTrue(readings.problems.any { it.problem.message.startsWith("orders.json is also the name of") }, readings.problems.toString())
    }

    @Test
    fun `a revision outside scenarios stands in for the committed scenario it revises, only given the run it follows`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), SCENARIO_JSON)
        val previousRunDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))
        Files.writeString(Files.createDirectories(previousRunDirectory.resolve("scenarios")).resolve("orders.json"), SCENARIO_JSON)
        val revisionFile = Files.writeString(Files.createDirectories(project.appQaDirectory.resolve("work/revisions")).resolve("orders.json"), SCENARIO_JSON.replace("\"testTag\": \"cancel\"", "\"testTag\": \"cancel-button\""))
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(revisionFile, project.scenariosDirectory), config, previousRunDirectory)
        val readingsWithoutPreviousRun = project.readScenarios(listOf(revisionFile, project.scenariosDirectory), config, previousRunDirectory = null)

        assertEquals(emptyList(), readings.problems)
        assertEquals(listOf(revisionFile.toAbsolutePath().normalize()), readings.scenarios.map(LoadedScenario::path))
        assertTrue(readingsWithoutPreviousRun.problems.isNotEmpty())
    }

    @Test
    fun `a file that two paths reach is read once`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        val scenariosDirectory = Files.createDirectories(project.scenariosDirectory)
        Files.writeString(scenariosDirectory.resolve("orders.json"), SCENARIO_JSON)
        val config = assertNotNull(project.readConfig().config)

        val readings = project.readScenarios(listOf(scenariosDirectory, scenariosDirectory.resolve("../scenarios/orders.json")), config, previousRunDirectory = null)

        assertEquals(emptyList(), readings.problems)
        assertEquals(listOf("orders"), readings.scenarios.map { it.scenario.id })
    }

    @Test
    fun `a run's copy of the config is under the config's file name`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1}""")
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))

        project.copyConfigInto(runDirectory)

        assertTrue(Files.isRegularFile(runDirectory.resolve(AppQaProject.CONFIG_FILE_NAME)))
    }

    @Test
    fun `the vocabulary tells a writer whether to add probes, and how many`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "probes": {"maxItems": 3}}""")

        val vocabulary = project.describeVocabulary(assertNotNull(project.readConfig().config))

        assertEquals("""{"enabled":true,"maxItems":3}""", vocabulary["probes"].toString())
    }

    @Test
    fun `this repository's own app QA config and scenarios validate`() {
        val project = assertNotNull(AppQaProject.containing(Path.of("").toAbsolutePath()))
        val configReading = project.readConfig()
        val config = assertNotNull(configReading.config, configReading.problems.toString())

        val readings = project.readScenarios(listOf(project.scenariosDirectory), config, previousRunDirectory = null)

        assertEquals(emptyList(), readings.problems)
        assertTrue(readings.scenarios.isNotEmpty())
    }

    @Test
    fun `a run's scenario copies read against the config the run copied, after the project's config changed`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-project-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "states": {"signedIn": {"recipe": [{"steps": [{"until": {"node": {"testTag": "home"}}}]}]}}}""")
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))
        val copiesDirectory = Files.createDirectories(runDirectory.resolve("scenarios"))
        Files.writeString(copiesDirectory.resolve("orders.json"), SCENARIO_JSON.replace("\"given\": []", "\"given\": [{\"state\": \"signedIn\"}]"))
        project.copyConfigInto(runDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1}""")

        val configTheRunUsed = assertNotNull(project.readConfigCopiedInto(runDirectory)?.config)

        assertEquals(emptyList(), project.readScenarioCopies(copiesDirectory, configTheRunUsed).problems)
        assertTrue(project.readScenarioCopies(copiesDirectory, assertNotNull(project.readConfig().config)).problems.isNotEmpty())
    }
}

private val SCENARIO_JSON = """
    {"formatVersion": 1, "id": "orders", "title": "Orders", "items": [
      {"id": "cancel-order", "title": "Cancel an order", "intent": "Cancelling shows Cancelled.",
       "source": [{"diff": "app/src/Order.kt:10-20"}], "given": [],
       "steps": [{"do": {"node": {"testTag": "cancel"}, "action": "Click"}, "expect": [{"node": {"testTag": "status"}, "has": {"text": "Cancelled"}}]}]}
    ]}
""".trimIndent()
