package com.kitakkun.jetwhale.host.appqa.mcp

import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ValidateScenarioCommandTest {
    private val projectDirectory = Files.createTempDirectory("jetwhale-validate-scenario-test").also { Files.createDirectories(it.resolve(".jetwhale/app-qa")) }

    @Test
    fun `an inline scenario is checked against the project's config`() = runBlocking {
        val validScenarioResponse = validateInlineScenario(SCENARIO_JSON)
        val undefinedStateScenarioResponse = validateInlineScenario(SCENARIO_JSON.replace("\"given\": []", "\"given\": [{\"state\": \"signedIn\"}]"))

        assertTrue(validScenarioResponse.getValue("valid").jsonPrimitive.boolean, validScenarioResponse.toString())
        assertFalse(undefinedStateScenarioResponse.getValue("valid").jsonPrimitive.boolean)
        assertEquals("<inline scenario>", undefinedStateScenarioResponse.getValue("errors").jsonArray.first().jsonObject.getValue("file").jsonPrimitive.content)
    }

    private suspend fun validateInlineScenario(scenario: String): JsonObject {
        val arguments = JsonObject(mapOf("scenario" to Json.parseToJsonElement(scenario), "project" to JsonPrimitive(projectDirectory.toString())))
        return Json.parseToJsonElement(ValidateScenarioCommand().execute(JetWhaleMcpArguments(arguments))).jsonObject
    }
}

private val SCENARIO_JSON = """
    {"formatVersion": 1, "id": "orders", "title": "Orders", "items": [
      {"id": "cancel-order", "title": "Cancel an order", "intent": "Cancelling shows Cancelled.",
       "source": [{"diff": "app/src/Order.kt:10-20"}], "given": [],
       "steps": [{"do": {"node": {"testTag": "cancel"}, "action": "Click"}, "expect": [{"node": {"testTag": "status"}, "has": {"text": "Cancelled"}}]}]}
    ]}
""".trimIndent()
