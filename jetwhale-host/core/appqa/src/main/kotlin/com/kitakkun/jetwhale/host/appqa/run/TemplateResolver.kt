package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.ParamKind
import com.kitakkun.jetwhale.host.appqa.scenario.INNERMOST_REFERENCE_PATTERN
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/** A reference that could not be filled in: an unset environment variable, say. */
class UnresolvedReferenceException(message: String) : Exception(message)

/**
 * Fills in `${namespace.name}` references, innermost first, and remembers every value that came from
 * a secret so the run can mask it wherever it shows up.
 *
 * Environment variables and account fields count as secrets; a variable captured from one does
 * too. Arguments are filled in by the caller of a state or op as [ResolutionScope.args].
 */
class TemplateResolver(
    private val environmentVariables: Map<String, String>,
    private val accounts: Map<String, Map<String, TemplatedText>>,
) {
    /** Read by the log threads of the run's background processes while the run adds to it. */
    private val secretValues: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val capturedVariables = mutableMapOf<String, String>()
    private val accountFieldReferencesBeingResolved = mutableSetOf<String>()

    /** Every secret value resolved so far, longest first so a masked value never leaves a tail. */
    val resolvedSecrets: List<String> get() = secretValues.sortedByDescending(String::length)

    fun capture(name: String, value: String, fromSecret: Boolean) {
        capturedVariables[name] = value
        if (fromSecret && value.isNotEmpty()) secretValues += value
    }

    fun containsSecret(value: String): Boolean = resolvedSecrets.any { it.isNotEmpty() && it in value }

    /**
     * Fills in the references in [text], innermost first, so a reference can name another. A filled-in
     * value is taken as written: a `${...}` inside it, such as one in a captured text, is not a reference.
     */
    fun resolve(text: TemplatedText, scope: ResolutionScope): String {
        var result = text.template
        while (true) {
            val reference = INNERMOST_REFERENCE_PATTERN.find(result) ?: return result.replace(FILLED_IN_DOLLAR_PLACEHOLDER, '$')
            result = result.replaceRange(reference.range, valueOf(reference.groupValues[1], scope).replace('$', FILLED_IN_DOLLAR_PLACEHOLDER))
        }
    }

    /** Fills in the references in every string inside [element]. */
    fun resolve(element: JsonElement, scope: ResolutionScope): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (_, value) -> resolve(value, scope) })
        is JsonArray -> JsonArray(element.map { resolve(it, scope) })
        is JsonPrimitive -> if (element.isString) JsonPrimitive(resolve(TemplatedText(element.content), scope)) else element
    }

    private fun valueOf(reference: String, scope: ResolutionScope): String {
        val namespace = reference.substringBefore('.')
        val path = reference.substringAfter('.')
        return when (namespace) {
            "env" -> (environmentVariables[path] ?: throw UnresolvedReferenceException("environment variable '$path' is not set")).also { secretValues += it }
            "vars" -> capturedVariables[path] ?: throw UnresolvedReferenceException("variable '$path' was not captured")
            "accounts" -> accountField(path.substringBefore('.'), path.substringAfter('.'), scope)
            "args" -> argument(path, scope)
            else -> throw UnresolvedReferenceException("'\${$reference}' is not a reference")
        }
    }

    private fun argument(path: String, scope: ResolutionScope): String {
        val name = path.substringBefore('.')
        val value = scope.args[name] ?: throw UnresolvedReferenceException("argument '$name' was not given")
        return when (scope.paramKinds[name]) {
            ParamKind.Account -> if ('.' in path) accountField(value, path.substringAfter('.'), scope) else value
            else -> value
        }
    }

    private fun accountField(account: String, field: String, scope: ResolutionScope): String {
        val template = accounts[account]?.get(field) ?: throw UnresolvedReferenceException("account '$account' has no field '$field'")
        val accountFieldReference = "$account.$field"
        if (!accountFieldReferencesBeingResolved.add(accountFieldReference)) throw UnresolvedReferenceException("account field '$accountFieldReference' refers back to itself")
        try {
            return resolve(template, scope).also { if (it.isNotEmpty()) secretValues += it }
        } finally {
            accountFieldReferencesBeingResolved.remove(accountFieldReference)
        }
    }
}

/**
 * @property args A state's or op's arguments, already resolved in its caller's scope.
 * @property paramKinds What each argument names, so `${args.account.email}` reads an account.
 */
data class ResolutionScope(
    val args: Map<String, String>,
    val paramKinds: Map<String, ParamKind>,
) {
    companion object {
        val Scenario = ResolutionScope(args = emptyMap(), paramKinds = emptyMap())
    }
}

/** Stands in for a `$` of a filled-in value while the rest of a template is resolved; a private-use character. */
private const val FILLED_IN_DOLLAR_PLACEHOLDER = '\uE000'
