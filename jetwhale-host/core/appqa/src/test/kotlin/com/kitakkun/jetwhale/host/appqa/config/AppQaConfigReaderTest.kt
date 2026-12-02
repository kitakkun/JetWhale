package com.kitakkun.jetwhale.host.appqa.config

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppQaConfigReaderTest {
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
