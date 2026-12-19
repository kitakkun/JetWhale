package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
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

    @Test
    fun `a captured value is used as written, even when it reads like a reference`() {
        val resolver = TemplateResolver(environmentVariables = mapOf("API_TOKEN" to "s3cr3t"), accounts = emptyMap())
        resolver.capture("echo", "\${vars.echo}", fromSecret = false)
        resolver.capture("label", "\${env.API_TOKEN}", fromSecret = false)

        assertEquals("\${vars.echo}", resolver.resolve(TemplatedText("\${vars.echo}"), ResolutionScope.Scenario))
        assertEquals("typed \${env.API_TOKEN}", resolver.resolve(TemplatedText("typed \${vars.label}"), ResolutionScope.Scenario))
    }

    @Test
    fun `the resolved secrets can be read on another thread while new ones are resolved`() {
        val environmentVariables = (0 until SECRET_COUNT).associate { "SECRET_$it" to "value-$it" }
        val resolver = TemplateResolver(environmentVariables = environmentVariables, accounts = emptyMap())
        val readerFailures = mutableListOf<Throwable>()
        val resolving = AtomicBoolean(true)

        val reader = thread {
            while (resolving.get()) runCatching { resolver.resolvedSecrets }.onFailure { synchronized(readerFailures) { readerFailures += it } }
        }
        environmentVariables.keys.forEach { variableName -> resolver.resolve(TemplatedText("\${env.$variableName}"), ResolutionScope.Scenario) }
        resolving.set(false)
        reader.join()

        assertEquals(emptyList(), readerFailures)
        assertEquals(SECRET_COUNT, resolver.resolvedSecrets.size)
    }

    @Test
    fun `a reference can still name another, innermost first`() {
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = mapOf("alice" to mapOf("email" to TemplatedText("alice@example.com"))))
        resolver.capture("who", "alice", fromSecret = false)

        assertEquals("alice@example.com", resolver.resolve(TemplatedText("\${accounts.\${vars.who}.email}"), ResolutionScope.Scenario))
    }
}

private const val SECRET_COUNT = 20_000
