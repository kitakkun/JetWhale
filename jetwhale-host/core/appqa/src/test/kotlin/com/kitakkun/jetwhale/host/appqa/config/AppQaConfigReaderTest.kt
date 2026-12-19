package com.kitakkun.jetwhale.host.appqa.config

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppQaConfigReaderTest {
    @Test
    fun `runs to keep, supervisor attempts and the wall and rebind budgets below 1 are refused`() {
        val configDocument = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "runs": {"keep": 0}, "supervisor": {"maxAttemptsPerItem": 0},
             "budgets": {"itemWallMillis": 0, "runWallMillis": -1, "rebindMillis": 0}}
            """.trimIndent(),
        )

        val errors = AppQaConfigReader().read(configDocument).errors

        assertEquals(setOf("/runs/keep", "/supervisor/maxAttemptsPerItem", "/budgets/itemWallMillis", "/budgets/runWallMillis", "/budgets/rebindMillis"), errors.map(DocumentProblem::at).toSet())
    }

    @Test
    fun `a launch is read as its actor's, and the config has none of its own`() {
        val configDocument = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "actors": {"app": {"appName": "Demo", "launch": [{"command": ["./gradlew", ":app:run"], "background": true, "readyLine": "connected"}]}, "admin": {"appName": "Admin"}}}
            """.trimIndent(),
        )
        val topLevelLaunchDocument = Json.parseToJsonElement("""{"formatVersion": 1, "launch": [{"command": ["./gradlew", ":app:run"]}]}""")

        val config = assertNotNull(AppQaConfigReader().read(configDocument).value)

        assertEquals(mapOf("app" to listOf(listOf("./gradlew", ":app:run"))), config.launchCommandsByActor.mapValues { (_, commands) -> commands.map { command -> command.arguments.map(TemplatedText::template) } })
        assertEquals("Demo", config.actors.getValue("app").appName)
        assertEquals(listOf("/launch"), AppQaConfigReader().read(topLevelLaunchDocument).errors.map(DocumentProblem::at))
    }

    @Test
    fun `references in account fields and in tool arguments are checked when the config is read`() {
        val configDocument = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "accounts": {"alice": {"email": "a@example.com", "password": "${'$'}{vars.password}"}},
             "states": {"home": {"recipe": [{"tool": "com.example.app.reset", "arguments": {"user": "${'$'}{accounts.bob.email}"}}]}},
             "ops": {"seed": {"tool": "com.example.app.seed", "arguments": {"pin": "${'$'}{accounts.alice.pin}"}}}}
            """.trimIndent(),
        )

        val errors = AppQaConfigReader().read(configDocument).errors

        assertEquals(setOf("/accounts/alice/password", "/states/home/recipe/0/arguments/user", "/ops/seed/arguments/pin"), errors.map(DocumentProblem::at).toSet())
        assertTrue(errors.single { it.at == "/states/home/recipe/0/arguments/user" }.message.startsWith("account 'bob' is not defined; add it under 'accounts'"))
    }

    @Test
    fun `background and readyLine are refused where a command runs to its end`() {
        val configDocument = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "setup": [{"command": ["./server"], "background": true, "readyLine": "ready"}],
             "teardown": [{"command": ["./stop"], "background": true}],
             "states": {"home": {"recipe": [{"command": ["./reset"], "readyLine": "done"}]}}}
            """.trimIndent(),
        )

        val errors = AppQaConfigReader().read(configDocument).errors

        assertEquals(setOf("/teardown/0/background", "/states/home/recipe/0/readyLine"), errors.map(DocumentProblem::at).toSet())
    }

    @Test
    fun `prComment is not a config key`() {
        val errors = AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "prComment": {"enabled": false}}""")).errors

        assertEquals(listOf("/prComment"), errors.map(DocumentProblem::at))
    }

    @Test
    fun `probes are on with up to 5 items unless the config says otherwise`() {
        val defaults = assertNotNull(AppQaConfigReader().read(null).value)
        val configured = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "probes": {"enabled": false, "maxItems": 2}}""")).value)

        assertEquals(true to 5, defaults.features.probes to defaults.budgets.maxProbeItems)
        assertEquals(false to 2, configured.features.probes to configured.budgets.maxProbeItems)
        assertTrue("probes: off (config)" in configured.disabledFeatures)
    }

    @Test
    fun `a negative probe item count is refused`() {
        val errors = AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "probes": {"maxItems": -1}}""")).errors

        assertEquals(listOf("/probes/maxItems"), errors.map(DocumentProblem::at))
    }

    @Test
    fun `the UI quiet period after an action is 300 ms unless the config sets it, and never negative`() {
        val defaults = assertNotNull(AppQaConfigReader().read(null).value)
        val configured = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "steps": {"uiQuietMillis": 0}}""")).value)
        val errors = AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "steps": {"uiQuietMillis": -1}}""")).errors

        assertEquals(300L to 0L, defaults.uiQuietMillis to configured.uiQuietMillis)
        assertEquals(listOf("/steps/uiQuietMillis"), errors.map(DocumentProblem::at))
    }

    @Test
    fun `an action's feedback time is 500 ms unless the config sets it, and at least 1 ms`() {
        val defaults = assertNotNull(AppQaConfigReader().read(null).value)
        val configured = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "steps": {"feedbackMillis": 1}}""")).value)
        val errors = AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "steps": {"feedbackMillis": 0}}""")).errors

        assertEquals(500L to 1L, defaults.feedbackMillis to configured.feedbackMillis)
        assertEquals(listOf("/steps/feedbackMillis"), errors.map(DocumentProblem::at))
    }

    @Test
    fun `a preflight budget or a session wait below 1 ms is refused`() {
        val errors = AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "preflight": {"timeoutMillis": 0}, "session": {"waitMillis": 0}}""")).errors

        assertEquals(setOf("/preflight/timeoutMillis", "/session/waitMillis"), errors.map(DocumentProblem::at).toSet())
    }

    @Test
    fun `a process or op timeout below 1 ms is refused`() {
        val configDocument = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "setup": [{"command": ["true"], "timeoutMillis": 0}],
             "ops": {"seed": {"command": ["true"], "timeoutMillis": -5}}}
            """.trimIndent(),
        )

        val errors = AppQaConfigReader().read(configDocument).errors

        assertEquals(setOf("/setup/0/timeoutMillis", "/ops/seed/timeoutMillis"), errors.map(DocumentProblem::at).toSet())
    }
}
