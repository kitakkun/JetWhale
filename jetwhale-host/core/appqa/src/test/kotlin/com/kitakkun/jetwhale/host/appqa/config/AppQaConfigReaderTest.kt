package com.kitakkun.jetwhale.host.appqa.config

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class AppQaConfigReaderTest {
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
