package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.scenario.HttpRequestTemplate
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class OperationRunnerTest {
    @Test
    fun `a request the guard refuses records its refusal with the secrets in its URL masked`() = runBlocking<Unit> {
        val resolver = TemplateResolver(environmentVariables = mapOf("API_TOKEN" to "token-123"), accounts = emptyMap())
        val masker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList()), resolver::resolvedSecrets)
        val operationRunner = OperationRunner(
            ops = emptyMap(),
            services = ExternalServices(Files.createTempDirectory("jetwhale-operation-runner-test").toFile()),
            resolver = resolver,
            masker = masker,
            guard = EnvironmentGuard(allowedHosts = listOf("localhost"), enabled = true),
            commandsAllowed = false,
            defaultTimeoutMillis = 1_000,
        )
        val request = HttpRequestTemplate(method = "GET", url = TemplatedText("localhost/api?token=\${env.API_TOKEN}"), headers = emptyMap(), body = null, timeoutMillis = null)

        val outcome = operationRunner.sendHttp(request, ResolutionScope.Scenario, label = "GET", timeoutMillis = 1_000)

        assertEquals("'localhost/api?token=***' names no host", outcome.blockedReason)
        assertFalse("token-123" in outcome.record.output.toString(), outcome.record.output.toString())
    }
}
