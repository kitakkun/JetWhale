package com.kitakkun.jetwhale.host.appqa.scenario

import com.kitakkun.jetwhale.host.appqa.config.CONFIG_TOP_LEVEL_KEYS
import com.kitakkun.jetwhale.host.appqa.config.MODEL_ROLES
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The JSON Schemas the app-qa skill ships are what editors and agents check files against; the
 * readers are what the host enforces. These keep the two naming the same keys.
 */
class FormatSchemaTest {
    private val scenarioSchema = readSchema("scenario.schema.json")
    private val configSchema = readSchema("config.schema.json")

    @Test
    fun `the scenario schema names the keys the reader accepts`() {
        assertEquals(ScenarioFormatKeys.SCENARIO, scenarioSchema.propertyNamesAt())
        assertEquals(ScenarioFormatKeys.ITEM, scenarioSchema.propertyNamesAt("\$defs", "item"))
        assertEquals(ScenarioFormatKeys.ACTOR, scenarioSchema.propertyNamesAt("\$defs", "actor"))
        assertEquals(ScenarioFormatKeys.STEP, scenarioSchema.propertyNamesAt("\$defs", "step"))
        assertEquals(ScenarioFormatKeys.SELECTOR, scenarioSchema.propertyNamesAt("\$defs", "selector"))
    }

    @Test
    fun `the config schema names the sections the reader accepts`() {
        assertEquals(CONFIG_TOP_LEVEL_KEYS, configSchema.propertyNamesAt())
        assertEquals(MODEL_ROLES, configSchema.propertyNamesAt("properties", "models"))
    }

    @Test
    fun `the scenario schema lists the node actions the app target performs`() {
        val nodeAction = (scenarioSchema.at("\$defs", "action", "oneOf") as JsonArray).first().jsonObject
        val actionEnum = nodeAction.at("properties", "action", "enum") as JsonArray
        assertEquals(ScenarioReader.APP_NODE_ACTIONS, actionEnum.map { it.jsonPrimitive.content }.toSet())
    }

    private fun JsonObject.propertyNamesAt(vararg path: String): Set<String> = (at(*path, "properties") as JsonObject).keys

    private fun JsonElement.at(vararg path: String): JsonElement? = path.fold(this as JsonElement?) { element, key -> (element as? JsonObject)?.get(key) }

    private fun readSchema(fileName: String): JsonObject {
        val file = generateSequence(File("").absoluteFile, File::getParentFile)
            .map { File(it, "plugins/jetwhale/skills/app-qa/schemas/$fileName") }
            .first(File::isFile)
        return Json.parseToJsonElement(file.readText()).jsonObject
    }
}
