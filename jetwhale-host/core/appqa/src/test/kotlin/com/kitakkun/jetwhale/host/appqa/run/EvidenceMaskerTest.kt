package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class EvidenceMaskerTest {
    private val resolver = TemplateResolver(environmentVariables = mapOf("API_TOKEN" to "s3cr3t-token"), accounts = emptyMap())
    private val masker = EvidenceMasker(
        MaskingRules(
            headers = setOf("authorization"),
            jsonFields = setOf("password"),
            jsonPointers = listOf("com.example.store#/session/id"),
            patterns = listOf(Regex("\\b\\d{4}-\\d{4}-\\d{4}-\\d{4}\\b")),
        ),
        resolver::resolvedSecrets,
    )

    @Test
    fun `a secret the run resolved is masked wherever it appears`() {
        resolver.resolve(TemplatedText("Bearer \${env.API_TOKEN}"), ResolutionScope.Scenario)

        assertEquals("typed *** into the field", masker.maskText("typed s3cr3t-token into the field"))
    }

    @Test
    fun `a secret that appears as a JSON number is masked, and other numbers keep their type`() {
        val pinResolver = TemplateResolver(environmentVariables = mapOf("PIN" to "734921"), accounts = emptyMap())
        val pinMasker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList()), pinResolver::resolvedSecrets)
        pinResolver.resolve(TemplatedText("\${env.PIN}"), ResolutionScope.Scenario)

        val masked = pinMasker.maskJson(Json.parseToJsonElement("""{"code": 734921, "attempts": 3}"""), providerId = null)

        assertEquals("""{"code":"***","attempts":3}""", masked.toString())
    }

    @Test
    fun `a secret or a pattern in a JSON key is masked, two keys that mask alike both stay, and a field rule still sees the key as it was`() {
        val emailResolver = TemplateResolver(environmentVariables = mapOf("ALICE_EMAIL" to "alice@example.com", "BOB_EMAIL" to "bob@example.com"), accounts = emptyMap())
        val fieldMasker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = setOf("alice@example.com"), jsonPointers = emptyList(), patterns = listOf(Regex("\\d{4}-\\d{4}"))), emailResolver::resolvedSecrets)
        emailResolver.resolve(TemplatedText("\${env.ALICE_EMAIL} \${env.BOB_EMAIL}"), ResolutionScope.Scenario)

        val masked = fieldMasker.maskJson(
            Json.parseToJsonElement("""{"users": {"alice@example.com": "admin", "bob@example.com": "viewer"}, "body": "{\"1234-5678\": 1}"}"""),
            providerId = null,
        )

        assertEquals("""{"users":{"***":"***","***#2":"viewer"},"body":"{\"***\":1}"}""", masked.toString())
    }

    @Test
    fun `headers, fields, pointers and patterns are masked in JSON, including JSON inside a body string`() {
        val masked = masker.maskJson(
            Json.parseToJsonElement(
                """{"headers": {"Authorization": "Bearer x", "Accept": "json"}, "body": "{\"password\": \"hunter2\", \"card\": \"1234-5678-9012-3456\"}", "session": {"id": "abc"}}""",
            ),
            providerId = "com.example.store",
        )

        assertEquals(
            """{"headers":{"Authorization":"***","Accept":"json"},"body":"{\"password\":\"***\",\"card\":\"***\"}","session":{"id":"***"}}""",
            masked.toString(),
        )
    }

    @Test
    fun `a JSON Pointer rule applies only to its own provider`() {
        val masked = masker.maskJson(Json.parseToJsonElement("""{"session": {"id": "abc"}}"""), providerId = "com.example.other")

        assertEquals("""{"session":{"id":"abc"}}""", masked.toString())
    }

    @Test
    fun `a JSON Pointer reaches into headers and can take the whole header object`() {
        val pointerMasker = EvidenceMasker(
            MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = listOf("#/request/headers/X-Session", "#/response/headers"), patterns = emptyList()),
            resolver::resolvedSecrets,
        )

        val masked = pointerMasker.maskJson(
            Json.parseToJsonElement("""{"request": {"headers": {"X-Session": "abc", "Accept": "json"}}, "response": {"headers": {"Set-Cookie": "id=1"}}}"""),
            providerId = "com.example.inspector",
        )

        assertEquals("""{"request":{"headers":{"X-Session":"***","Accept":"json"}},"response":{"headers":"***"}}""", masked.toString())
    }
}
