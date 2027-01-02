package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class StateReacherTest {
    @Test
    fun `a state that fails records no secret its recipe resolved`() = runBlocking<Unit> {
        val runDirectory = Files.createTempDirectory("jetwhale-state-reacher-test")
        val config = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement(CONFIG_JSON)).value)
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = config.accounts)
        val masker = EvidenceMasker(config.masking, resolver::resolvedSecrets)
        val services = ExternalServices(runDirectory.toFile())
        val guard = EnvironmentGuard(allowedHosts = null, enabled = false)
        val operationRunner = OperationRunner(ops = config.ops, services = services, resolver = resolver, masker = masker, guard = guard, commandsAllowed = false, defaultTimeoutMillis = 1_000)
        val stepExecutor = StepExecutor(operationRunner, resolver, masker, ScenarioPlanRenderer(includesActorNames = false), guard, config.evidence, defaultTimeoutMillis = 1_000, uiQuietMillis = 0, feedbackMillis = 1, runDirectory = runDirectory)
        val stateReacher = StateReacher(config.states, operationRunner, stepExecutor, resolver, masker, services, commandsAllowed = false)

        val outcome = stateReacher.reach(StateRef(on = "app", state = "signedIn", args = emptyMap()), mapOf("app" to PasswordEchoingTarget()), emptyMap(), runDirectory)

        assertFalse(outcome.record.reached)
        assertFalse("hunter2" in outcome.record.detail, outcome.record.detail)
    }

    /** Refuses a sign-in and repeats the password it was given, as a careless plugin might. */
    private class PasswordEchoingTarget : FakeScenarioTarget() {
        override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult = TargetResult.Refused("wrong password ${arguments["password"]}")
    }
}

private val CONFIG_JSON = """
    {"formatVersion": 1, "accounts": {"alice": {"password": "hunter2"}},
     "states": {"signedIn": {"recipe": [{"tool": "com.example.app.signIn", "arguments": {"password": "${'$'}{accounts.alice.password}"}}]}}}
""".trimIndent()
