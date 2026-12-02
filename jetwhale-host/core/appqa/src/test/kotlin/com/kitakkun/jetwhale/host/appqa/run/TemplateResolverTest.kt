package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TemplateResolverTest {
    @Test
    fun `an account field that refers back to itself is an unresolved reference, not a stack overflow`() {
        val resolver = TemplateResolver(
            environmentVariables = emptyMap(),
            accounts = mapOf("alice" to mapOf("email" to TemplatedText("\${accounts.alice.login}"), "login" to TemplatedText("\${accounts.alice.email}"))),
        )

        val exception = assertFailsWith<UnresolvedReferenceException> { resolver.resolve(TemplatedText("\${accounts.alice.email}"), ResolutionScope.Scenario) }

        assertEquals("account field 'alice.email' refers back to itself", exception.message)
    }

    @Test
    fun `an account field may use another field of the same account`() {
        val resolver = TemplateResolver(
            environmentVariables = emptyMap(),
            accounts = mapOf("alice" to mapOf("name" to TemplatedText("alice"), "email" to TemplatedText("\${accounts.alice.name}@example.com"))),
        )

        assertEquals("alice@example.com", resolver.resolve(TemplatedText("\${accounts.alice.email}"), ResolutionScope.Scenario))
    }
}
