package com.kitakkun.jetwhale.host.appqa.scenario

import com.kitakkun.jetwhale.host.appqa.json.JsonDocumentReader
import com.kitakkun.jetwhale.host.appqa.json.pointer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The project's vocabulary that a scenario or config refers to by name. Built-ins carry the
 * `jetwhale.` prefix; every other name is the project's own.
 */
data class ProjectVocabulary(
    val states: Map<String, Set<String>>,
    val ops: Map<String, Set<String>>,
    val accounts: Map<String, Set<String>>,
    val nodeActions: Set<String>,
)

/**
 * Where a step is written, which decides the names it may refer to.
 *
 * @property actors The actors a step may run on; null inside a state's recipe, which runs on
 *   whichever actor the state is reached on and names none.
 * @property namespaces The reference namespaces its text may use.
 */
class StepContext(
    val actors: Set<String>?,
    val defaultActor: String,
    val namespaces: Set<String>,
    val vocabulary: ProjectVocabulary,
) {
    /** Variables captured by earlier steps, in order. */
    val capturedVariables: Set<String>
        field = mutableSetOf()

    fun addCapturedVariable(name: String) {
        capturedVariables += name
    }
}

/**
 * Parses the parts of the format that scenarios and the config share: steps, conditions,
 * selectors, op calls and text with references. Our syntax is the keys; the project's names are
 * values of reference fields (`on`, `state`, `op`), defined only in the config's sections.
 */
class StepSyntax(private val reader: JsonDocumentReader) {

    fun readStep(element: JsonElement, at: String, context: StepContext): ScenarioStep? = with(reader) {
        val step = objectAt(element, at, "a step") ?: return null
        checkKeys(step, at, setOf("on", "do", "until", "expect", "capture", "timeoutMillis", "note"))
        if (step["do"] == null && step["until"] == null && step["expect"] == null) addError(at, "a step does, waits for or checks something")
        val on = readActorReference(step, at, context)
        val actionAt = pointer(at, "do")
        val actionObject = step["do"] as? JsonObject
        val action = step["do"]?.let { readAction(actionObject?.let { JsonObject(it - "repeat") } ?: it, actionAt, context) }
        return ScenarioStep(
            on = on,
            action = action,
            actionRunCount = actionObject?.let { int(it, "repeat", actionAt) }?.also {
                if (it !in 2..MAX_ACTION_RUN_COUNT) addError(pointer(actionAt, "repeat"), "'repeat' is 2..$MAX_ACTION_RUN_COUNT; leave it out to act once")
            } ?: 1,
            until = step["until"]?.let { readCondition(it, pointer(at, "until"), context, on) },
            expectations = arrayAt(step["expect"], pointer(at, "expect"), "'expect'").orEmpty()
                .mapIndexedNotNull { index, expectation -> readExpectation(expectation, "${pointer(at, "expect")}/$index", context, on) },
            captures = arrayAt(step["capture"], pointer(at, "capture"), "'capture'").orEmpty()
                .mapIndexedNotNull { index, capture -> readCapture(capture, "${pointer(at, "capture")}/$index", context, on, action) }
                .onEach { context.addCapturedVariable(it.name) },
            timeoutMillis = long(step, "timeoutMillis", at)?.also {
                if (it !in 1..MAX_STEP_TIMEOUT_MILLIS) addError(pointer(at, "timeoutMillis"), "a step timeout is 1..$MAX_STEP_TIMEOUT_MILLIS ms")
            },
            note = string(step, "note", at),
        )
    }

    private fun readExpectation(element: JsonElement, at: String, context: StepContext, defaultActor: String): Expectation? = with(reader) {
        val expectation = element as? JsonObject
        val holdMillis = expectation?.let { long(it, "hold", at) }?.also {
            if (it !in 1..MAX_STEP_TIMEOUT_MILLIS) addError(pointer(at, "hold"), "'hold' is 1..$MAX_STEP_TIMEOUT_MILLIS ms")
        }
        val condition = readCondition(expectation?.let { JsonObject(it - "hold") } ?: element, at, context, defaultActor) ?: return null
        return Expectation(condition, holdMillis)
    }

    fun readCondition(element: JsonElement, at: String, context: StepContext, defaultActor: String): Condition? = with(reader) {
        val condition = objectAt(element, at, "a condition") ?: return null
        return when {
            "op" in condition -> readOpCondition(condition, at, context)
            "tool" in condition -> readToolCondition(condition, at, context, defaultActor)
            "evidence" in condition -> readEvidenceCondition(condition, at, context, defaultActor)
            "request" in condition -> readRequestCondition(condition, at, context, defaultActor)
            "node" in condition -> readNodeCondition(condition, at, context, defaultActor)
            else -> null.also { addError(at, "a condition is about a 'node', a 'request', an 'op', a 'tool' or 'evidence'") }
        }
    }

    fun readOpCall(call: JsonObject, at: String, context: StepContext, extraKeys: Set<String>): OpCall? = with(reader) {
        checkKeys(call, at, setOf("op", "args") + extraKeys)
        val op = string(call, "op", at)
        if (op == null) {
            if ("op" !in call) addError(pointer(at, "op"), "an op call names its op in 'op'; defined ops: ${context.vocabulary.ops.keys.sorted().joinToString().ifEmpty { "none" }}")
            return null
        }
        val declaredParamNames = context.vocabulary.ops[op]
        if (declaredParamNames == null) {
            addError(pointer(at, "op"), undefinedNameMessage(kind = "op", name = op, definedNames = context.vocabulary.ops.keys, section = "ops"))
        }
        val args = readArgs(call, at, context, declaredParamNames)
        return OpCall(op = op, args = args)
    }

    fun readArgs(parent: JsonObject, at: String, context: StepContext, declaredParamNames: Set<String>?): Map<String, TemplatedText> = with(reader) {
        val args = objectAt(parent["args"], pointer(at, "args"), "'args'") ?: JsonObject(emptyMap())
        val values = args.mapNotNull { (name, value) ->
            val argAt = pointer(pointer(at, "args"), name)
            if (declaredParamNames != null && name !in declaredParamNames) addError(argAt, "no parameter '$name'; it takes ${declaredParamNames.sorted().joinToString().ifEmpty { "none" }}")
            if (value !is JsonPrimitive || !value.isString) {
                addError(argAt, "an argument is a string")
                null
            } else {
                name to readTemplatedText(value.content, argAt, context)
            }
        }.toMap()
        declaredParamNames.orEmpty().filterNot(values::containsKey).forEach { missing -> addError(pointer(at, "args"), "argument '$missing' is required") }
        return values
    }

    fun readTemplatedText(text: String, at: String, context: StepContext): TemplatedText {
        checkReferences(text, at, context)
        return TemplatedText(text)
    }

    /** Checks every `${namespace.name}` in [text], innermost first, against what [context] allows. */
    fun checkReferences(text: String, at: String, context: StepContext) {
        var remaining = text
        while (true) {
            val reference = INNERMOST_REFERENCE_PATTERN.find(remaining) ?: break
            checkReference(reference.groupValues[1], at, context)
            remaining = remaining.replaceRange(reference.range, UNRESOLVED_PLACEHOLDER)
        }
        if ("\${" in remaining) reader.addError(at, "an unclosed '\${' reference")
    }

    private fun checkReference(body: String, at: String, context: StepContext) {
        val namespace = body.substringBefore('.', missingDelimiterValue = "")
        val path = body.substringAfter('.', missingDelimiterValue = "")
        if (namespace !in setOf("env", "vars", "args", "accounts") || path.isEmpty()) {
            reader.addError(at, "'\${$body}' is not a reference; write \${env.NAME}, \${vars.name}, \${args.name} or \${accounts.name.field}")
            return
        }
        if (namespace !in context.namespaces) {
            reader.addError(at, "\${$namespace.…} is not available here; available: ${context.namespaces.sorted().joinToString { "\${$it.…}" }}")
            return
        }
        if (UNRESOLVED_PLACEHOLDER in path) return
        when (namespace) {
            "vars" -> if (path !in context.capturedVariables) {
                reader.addError(at, "variable '$path' is not captured by an earlier step; capture it with \"capture\": [{\"as\": \"$path\", …}]")
            }

            "accounts" -> {
                val account = path.substringBefore('.')
                val field = path.substringAfter('.', missingDelimiterValue = "")
                val fields = context.vocabulary.accounts[account]
                when {
                    fields == null -> reader.addError(at, undefinedNameMessage(kind = "account", name = account, definedNames = context.vocabulary.accounts.keys, section = "accounts"))
                    field.isEmpty() -> reader.addError(at, "name the account's field: \${accounts.$account.<field>}")
                    field !in fields -> reader.addError(at, "account '$account' has no field '$field'; it has ${fields.sorted().joinToString()}")
                }
            }
        }
    }

    private fun readActorReference(parent: JsonObject, at: String, context: StepContext): String = with(reader) {
        val on = string(parent, "on", at)
        val actors = context.actors
        when {
            on == null -> context.defaultActor

            actors == null -> {
                addError(pointer(at, "on"), "a state's steps run on the actor the state is reached on; remove 'on'")
                context.defaultActor
            }

            on !in actors -> {
                addError(pointer(at, "on"), "actor '$on' is not declared; add it under 'actors' in the scenario (declared: ${actors.sorted().joinToString()})")
                on
            }

            else -> on
        }
    }

    private fun readAction(element: JsonElement, at: String, context: StepContext): StepAction? = with(reader) {
        val action = objectAt(element, at, "'do'") ?: return null
        val kinds = ACTION_KINDS.filter { it in action }
        if (kinds.size != 1) {
            addError(at, "'do' has exactly one of ${ACTION_KINDS.joinToString { "'$it'" }}")
            return null
        }
        return when (kinds.single()) {
            "node" -> readNodeAction(action, at, context)

            "tap" -> readTap(action, at)

            "swipe" -> readSwipe(action, at)

            "typeText" -> {
                checkKeys(action, at, setOf("typeText"))
                string(action, "typeText", at)?.let { StepAction.TypeText(readTemplatedText(it, pointer(at, "typeText"), context)) }
            }

            "pressButton" -> {
                checkKeys(action, at, setOf("pressButton"))
                string(action, "pressButton", at)?.let(StepAction::PressButton)
            }

            "op" -> readOpCall(action, at, context, extraKeys = emptySet())?.let(StepAction::RunOp)

            "http" -> {
                checkKeys(action, at, setOf("http"))
                objectAt(action["http"], pointer(at, "http"), "'http'")?.let { readHttpRequest(it, pointer(at, "http"), context) }?.let(StepAction::Http)
            }

            else -> {
                checkKeys(action, at, setOf("tool", "arguments"))
                val tool = string(action, "tool", at)
                val arguments = objectAt(action["arguments"], pointer(at, "arguments"), "'arguments'") ?: JsonObject(emptyMap())
                checkReferencesIn(arguments, pointer(at, "arguments"), context)
                tool?.let { StepAction.CallTool(tool = it, arguments = arguments) }
            }
        }
    }

    fun readHttpRequest(request: JsonObject, at: String, context: StepContext): HttpRequestTemplate = with(reader) {
        checkKeys(request, at, setOf("method", "url", "headers", "body", "timeoutMillis"))
        val httpMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        val method = (string(request, "method", at) ?: "GET").uppercase()
        if (method !in httpMethods) addError(pointer(at, "method"), "an HTTP method is one of ${httpMethods.joinToString()}")
        return HttpRequestTemplate(
            method = method,
            url = readTemplatedText(requiredString(request, "url", at, what = "a URL"), pointer(at, "url"), context),
            headers = readHeaders(request, at, context),
            body = request["body"]?.also { checkReferencesIn(it, pointer(at, "body"), context) },
            timeoutMillis = long(request, "timeoutMillis", at),
        )
    }

    private fun readHeaders(request: JsonObject, at: String, context: StepContext): Map<String, TemplatedText> = with(reader) {
        objectAt(request["headers"], pointer(at, "headers"), "'headers'").orEmpty().mapNotNull { (name, value) ->
            val headerAt = pointer(pointer(at, "headers"), name)
            if (value is JsonPrimitive && value.isString) name to readTemplatedText(value.content, headerAt, context) else null.also { addError(headerAt, "a header value is a string") }
        }.toMap()
    }

    /** Checks every `${namespace.name}` in the strings inside [element], as [checkReferences] does. */
    fun checkReferencesIn(element: JsonElement, at: String, context: StepContext) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) -> checkReferencesIn(value, pointer(at, key), context) }
            is JsonArray -> element.forEachIndexed { index, value -> checkReferencesIn(value, "$at/$index", context) }
            is JsonPrimitive -> if (element.isString) checkReferences(element.content, at, context)
        }
    }

    private fun readNodeAction(action: JsonObject, at: String, context: StepContext): StepAction? = with(reader) {
        checkKeys(action, at, setOf("node", "action", "text", "index", "scrollX", "scrollY"))
        val selector = readSelector(action["node"], pointer(at, "node"))
        val actionName = requiredString(action, "action", at, what = "the node action ('action')")
        if (actionName.isNotEmpty() && actionName !in context.vocabulary.nodeActions) {
            addError(pointer(at, "action"), "unknown node action '$actionName'; one of ${context.vocabulary.nodeActions.sorted().joinToString()}")
        }
        val text = string(action, "text", at)?.let { readTemplatedText(it, pointer(at, "text"), context) }
        if (actionName in setOf("SetText", "InsertText") && text == null) addError(pointer(at, "text"), "$actionName needs 'text'")
        val index = int(action, "index", at)
        if (actionName == "ScrollToIndex" && index == null) addError(pointer(at, "index"), "ScrollToIndex needs 'index'")
        return StepAction.NodeAction(
            actionName = actionName,
            selector = selector ?: return null,
            text = text,
            index = index,
            scrollX = int(action, "scrollX", at),
            scrollY = int(action, "scrollY", at),
        )
    }

    private fun readTap(action: JsonObject, at: String): StepAction? = with(reader) {
        checkKeys(action, at, setOf("tap"))
        val tapAt = pointer(at, "tap")
        val tap = objectAt(action["tap"], tapAt, "'tap'") ?: return null
        if ("node" in tap) {
            checkKeys(tap, tapAt, setOf("node"))
            return readSelector(tap["node"], pointer(tapAt, "node"))?.let(StepAction::TapNode)
        }
        checkKeys(tap, tapAt, setOf("x", "y"))
        if (tap["x"] == null || tap["y"] == null) {
            addError(tapAt, "a tap is {\"node\": selector} or {\"x\", \"y\"} in screenshot pixels")
            return null
        }
        val x = int(tap, "x", tapAt)
        val y = int(tap, "y", tapAt)
        addWarning(tapAt, "a tap at fixed coordinates; the report marks this step as judged by coordinates")
        return StepAction.TapPoint(x = x ?: return null, y = y ?: return null)
    }

    private fun readSwipe(action: JsonObject, at: String): StepAction? = with(reader) {
        checkKeys(action, at, setOf("swipe"))
        val swipeAt = pointer(at, "swipe")
        val swipe = objectAt(action["swipe"], swipeAt, "'swipe'") ?: return null
        checkKeys(swipe, swipeAt, setOf("fromX", "fromY", "toX", "toY", "durationMillis"))
        val coordinates = listOf("fromX", "fromY", "toX", "toY").map { key ->
            if (swipe[key] == null) addError(pointer(swipeAt, key), "a swipe needs '$key'")
            int(swipe, key, swipeAt)
        }
        addWarning(swipeAt, "a swipe at fixed coordinates; the report marks this step as judged by coordinates")
        return StepAction.Swipe(
            fromX = coordinates[0] ?: return null,
            fromY = coordinates[1] ?: return null,
            toX = coordinates[2] ?: return null,
            toY = coordinates[3] ?: return null,
            durationMillis = int(swipe, "durationMillis", swipeAt),
        )
    }

    private fun readOpCondition(condition: JsonObject, at: String, context: StepContext): Condition? = with(reader) {
        val call = readOpCall(condition, at, context, extraKeys = setOf("path", "equals", "contains", "exists"))
        val check = readOutputCheck(condition, at, context)
        return Condition.Op(call = call ?: return null, check = check ?: return null)
    }

    private fun readToolCondition(condition: JsonObject, at: String, context: StepContext, defaultActor: String): Condition? = with(reader) {
        checkKeys(condition, at, setOf("on", "tool", "arguments", "path", "equals", "contains", "exists"))
        val on = readActorReference(condition, at, context).takeIf { "on" in condition } ?: defaultActor
        val tool = string(condition, "tool", at)
        val arguments = objectAt(condition["arguments"], pointer(at, "arguments"), "'arguments'") ?: JsonObject(emptyMap())
        checkReferencesIn(arguments, pointer(at, "arguments"), context)
        val check = readOutputCheck(condition, at, context)
        return Condition.Tool(on = on, tool = tool ?: return null, arguments = arguments, check = check ?: return null)
    }

    private fun readEvidenceCondition(condition: JsonObject, at: String, context: StepContext, defaultActor: String): Condition? = with(reader) {
        checkKeys(condition, at, setOf("on", "evidence", "kind", "path", "equals", "contains", "exists"))
        val on = readActorReference(condition, at, context).takeIf { "on" in condition } ?: defaultActor
        val providerId = string(condition, "evidence", at)
        val check = readOutputCheck(condition, at, context)
        return Condition.Evidence(on = on, providerId = providerId ?: return null, kind = string(condition, "kind", at), check = check ?: return null)
    }

    private fun readOutputCheck(condition: JsonObject, at: String, context: StepContext): OutputCheck? = with(reader) {
        val path = string(condition, "path", at)
        if (path == null) addError(pointer(at, "path"), "a JSON Pointer into the output ('path') is required, e.g. \"/body/status\" or \"/exitCode\"; \"\" for the whole output")
        if (path != null && path.isNotEmpty() && !path.startsWith("/")) addError(pointer(at, "path"), "a path is a JSON Pointer and starts with '/'")
        val equalTo = condition["equals"]
        val contains = string(condition, "contains", at)?.let { readTemplatedText(it, pointer(at, "contains"), context) }
        val exists = boolean(condition, "exists", at)
        if (listOfNotNull(equalTo, contains, exists).size != 1) addError(at, "a check has exactly one of 'equals', 'contains' or 'exists'")
        equalTo?.let { checkReferencesIn(it, pointer(at, "equals"), context) }
        return OutputCheck(path = path ?: return null, equalTo = equalTo, contains = contains, exists = exists)
    }

    private fun readRequestCondition(condition: JsonObject, at: String, context: StepContext, defaultActor: String): Condition? = with(reader) {
        checkKeys(condition, at, setOf("on", "request", "status", "count", "absent"))
        val on = readActorReference(condition, at, context).takeIf { "on" in condition } ?: defaultActor
        val requestAt = pointer(at, "request")
        val request = objectAt(condition["request"], requestAt, "'request'") ?: return null
        checkKeys(request, requestAt, setOf("method", "urlContains"))
        val method = string(request, "method", requestAt)
        val urlContains = string(request, "urlContains", requestAt)
        if (method == null && urlContains == null) addError(requestAt, "a request is matched by 'method', 'urlContains' or both")
        val absent = boolean(condition, "absent", at) ?: false
        val status = int(condition, "status", at)
        val count = int(condition, "count", at)?.also { if (it < 0) addError(pointer(at, "count"), "a count is 0 or more") }
        if (absent && (status != null || count != null)) addError(at, "an absent request has no 'status' or 'count'")
        return Condition.Request(on = on, method = method, urlContains = urlContains, status = status, count = count, absent = absent)
    }

    private fun readNodeCondition(condition: JsonObject, at: String, context: StepContext, defaultActor: String): Condition? = with(reader) {
        checkKeys(condition, at, setOf("on", "node", "absent", "has"))
        val on = readActorReference(condition, at, context).takeIf { "on" in condition } ?: defaultActor
        val selector = readSelector(condition["node"], pointer(at, "node"))
        val absent = boolean(condition, "absent", at) ?: false
        val has = objectAt(condition["has"], pointer(at, "has"), "'has'")?.let { readNodeState(it, pointer(at, "has")) }
        if (absent && has != null) addError(at, "an absent node has no 'has'")
        return Condition.Node(on = on, selector = selector ?: return null, absent = absent, has = has)
    }

    private fun readNodeState(state: JsonObject, at: String): NodeState = with(reader) {
        checkKeys(state, at, setOf("text", "textContains", "editableText", "contentDescription", "enabled", "selected", "focused", "toggleableState"))
        if (state.isEmpty()) addError(at, "'has' names at least one attribute")
        return NodeState(
            text = string(state, "text", at),
            textContains = string(state, "textContains", at),
            editableText = string(state, "editableText", at),
            contentDescription = string(state, "contentDescription", at),
            enabled = boolean(state, "enabled", at),
            selected = boolean(state, "selected", at),
            focused = boolean(state, "focused", at),
            toggleableState = string(state, "toggleableState", at),
        )
    }

    private fun readCapture(element: JsonElement, at: String, context: StepContext, defaultActor: String, action: StepAction?): Capture? = with(reader) {
        val capture = objectAt(element, at, "a capture") ?: return null
        val name = requiredString(capture, "as", at, what = "the variable's name ('as')").also {
            if (it.isNotEmpty() && !VARIABLE_NAME_PATTERN.matches(it)) addError(pointer(at, "as"), "a variable name is letters, digits and '_', starting with a letter")
        }
        return when {
            "node" in capture -> {
                checkKeys(capture, at, setOf("as", "on", "node", "regex"))
                val on = readActorReference(capture, at, context).takeIf { "on" in capture } ?: defaultActor
                val selector = readSelector(capture["node"], pointer(at, "node"))
                val regex = string(capture, "regex", at)?.let { pattern ->
                    runCatching { Regex(pattern) }.getOrElse { failure -> null.also { addError(pointer(at, "regex"), "not a regular expression: ${failure.message}") } }
                }
                Capture.FromNode(name = name, on = on, selector = selector ?: return null, regex = regex)
            }

            "path" in capture -> {
                checkKeys(capture, at, setOf("as", "path"))
                if (action !is StepAction.RunOp && action !is StepAction.Http) addError(at, "a capture by 'path' reads the output of the step's 'op' or 'http'")
                val path = string(capture, "path", at)?.also { if (!it.startsWith("/")) addError(pointer(at, "path"), "a path is a JSON Pointer and starts with '/'") }
                Capture.FromOutput(name = name, path = path ?: return null)
            }

            else -> null.also { addError(at, "a capture reads a 'node' or a 'path' into the op's output") }
        }
    }

    fun readSelector(element: JsonElement?, at: String): NodeSelector? = with(reader) {
        if (element == null) {
            addError(at, "a node selector is required")
            return null
        }
        val selector = objectAt(element, at, "a node selector") ?: return null
        checkKeys(selector, at, setOf("testTag", "text", "textContains", "contentDescription", "role", "resourceId", "within", "nth"))
        val identifyingKeys = listOf("testTag", "text", "textContains", "contentDescription", "resourceId").filter { it in selector }
        if (identifyingKeys.isEmpty()) addError(at, "a selector names at least one of testTag, text, textContains, contentDescription or resourceId")
        val within = selector["within"]?.let { readSelector(it, pointer(at, "within")) }
        val nth = int(selector, "nth", at)?.also { if (it < 0) addError(pointer(at, "nth"), "nth counts from 0") }
        val result = NodeSelector(
            testTag = string(selector, "testTag", at),
            text = string(selector, "text", at),
            textContains = string(selector, "textContains", at),
            contentDescription = string(selector, "contentDescription", at),
            role = string(selector, "role", at),
            resourceId = string(selector, "resourceId", at),
            within = within,
            nth = nth,
        )
        if (result.testTag == null && result.isLocaleSensitive) {
            addWarning(at, "matches on text, which changes with the app's language; prefer a testTag")
        }
        return result
    }
}

/** A vocabulary error: names the section the name belongs in, and the closest defined name. */
fun undefinedNameMessage(kind: String, name: String, definedNames: Collection<String>, section: String): String {
    if (name.startsWith(BUILT_IN_PREFIX)) {
        return "$kind '$name' is not a built-in; built-in ${kind}s are ${BuiltIns.namesOf(kind).sorted().joinToString().ifEmpty { "none" }}"
    }
    val suggestion = definedNames.minByOrNull { editDistance(it, name) }?.takeIf { editDistance(it, name) <= 2 }
    return "$kind '$name' is not defined; add it under '$section' in config.json" + (suggestion?.let { "; did you mean '$it'?" } ?: "")
}

/** Names this format reserves for itself, as values of reference fields. */
const val BUILT_IN_PREFIX = "jetwhale."

object BuiltIns {
    const val LAUNCH_APP_STATE = "jetwhale.launchApp"
    const val CLEAR_APP_DATA_STATE = "jetwhale.clearAppData"

    val states: Map<String, Set<String>> = mapOf(LAUNCH_APP_STATE to emptySet(), CLEAR_APP_DATA_STATE to emptySet())
    val ops: Map<String, Set<String>> = emptyMap()

    fun namesOf(kind: String): Set<String> = when (kind) {
        "state" -> states.keys
        "op" -> ops.keys
        else -> emptySet()
    }
}

private fun editDistance(a: String, b: String): Int {
    val previous = IntArray(b.length + 1) { it }
    val current = IntArray(b.length + 1)
    for (i in 1..a.length) {
        current[0] = i
        for (j in 1..b.length) {
            val substitution = previous[j - 1] + if (a[i - 1].equals(b[j - 1], ignoreCase = true)) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
        }
        current.copyInto(previous)
    }
    return previous[b.length]
}

const val MAX_STEP_TIMEOUT_MILLIS = 600_000L
private const val MAX_ACTION_RUN_COUNT = 20
private val ACTION_KINDS = listOf("node", "tap", "swipe", "typeText", "pressButton", "tool", "op", "http")
private val VARIABLE_NAME_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*")

/** Matches a reference with no other reference inside it. */
val INNERMOST_REFERENCE_PATTERN = Regex("\\$\\{([^\${}]*)}")
private const val UNRESOLVED_PLACEHOLDER = "\u0000"
