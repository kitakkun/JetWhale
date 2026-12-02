package com.kitakkun.jetwhale.host.appqa.scenario

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.json.JsonDocumentReader
import com.kitakkun.jetwhale.host.appqa.json.pointer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The outcome of reading a document: the value when [errors] is empty. */
data class DocumentReading<T : Any>(
    val value: T?,
    val errors: List<DocumentProblem>,
    val warnings: List<DocumentProblem>,
)

/**
 * Reads a scenario document and checks all of it before anything runs, reporting every problem
 * with a JSON Pointer into the document. A syntax error names the key; a vocabulary error names the
 * config section the missing name belongs in.
 *
 * Parts that fail to read are kept as placeholders so the rest is still checked; a document with
 * any error yields no scenario.
 */
class ScenarioReader(private val vocabulary: ProjectVocabulary) {

    fun read(document: JsonElement): DocumentReading<Scenario> {
        val reader = JsonDocumentReader()
        val scenario = (document as? JsonObject)?.let { reader.readScenario(it, StepSyntax(reader)) }
        if (document !is JsonObject) reader.addError("", "a scenario is a JSON object")
        return DocumentReading(value = scenario.takeIf { reader.collectedErrors.isEmpty() }, errors = reader.collectedErrors, warnings = reader.collectedWarnings)
    }

    private fun JsonDocumentReader.readScenario(root: JsonObject, syntax: StepSyntax): Scenario {
        checkKeys(root, "", ScenarioFormatKeys.SCENARIO)
        checkFormatVersion(root)
        val actors = readActors(root)
        val scenario = Scenario(
            id = requiredString(root, "id", "", what = "a scenario id").also { checkIdFormat(it, "/id", what = "scenario") },
            title = requiredString(root, "title", "", what = "a scenario title"),
            actors = actors,
            items = arrayAt(root["items"], "/items", "'items'").orEmpty().mapIndexedNotNull { index, item -> readItem(item, "/items/$index", actors.keys, syntax) },
            coveredByTests = arrayAt(root["coveredByTests"], "/coveredByTests", "'coveredByTests'").orEmpty()
                .mapIndexedNotNull { index, entry -> readTestCitation(entry, "/coveredByTests/$index") },
            unitTestCandidates = arrayAt(root["unitTestCandidates"], "/unitTestCandidates", "'unitTestCandidates'").orEmpty()
                .mapIndexedNotNull { index, entry -> readUnitTestCandidate(entry, "/unitTestCandidates/$index") },
        )
        if (scenario.items.isEmpty()) addError("/items", "a scenario needs at least one item")
        scenario.items.groupBy(ScenarioItem::id).filterValues { it.size > 1 }.keys.forEach { duplicateId ->
            addError("/items", "item id '$duplicateId' is used more than once")
        }
        return scenario
    }

    private fun JsonDocumentReader.readActors(root: JsonObject): Map<String, ActorBinding> {
        val defaultActors = mapOf(
            DEFAULT_ACTOR to ActorBinding(
                appName = null,
                sessionName = null,
                deviceName = null,
                deviceId = null,
                deviceSerial = null,
                androidPackage = null,
                requires = emptyList(),
            ),
        )
        val actorNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*")
        val actorsObject = objectAt(root["actors"], "/actors", "'actors'") ?: return defaultActors
        if (actorsObject.isEmpty()) addError("/actors", "declare at least one actor, or leave 'actors' out for a single app")
        return actorsObject.mapNotNull { (name, element) ->
            val at = pointer("/actors", name)
            if (!actorNamePattern.matches(name)) addError(at, "an actor name is letters, digits and '_', starting with a letter")
            if (name.startsWith(BUILT_IN_PREFIX)) addError(at, "names starting with '$BUILT_IN_PREFIX' are reserved")
            objectAt(element, at, "an actor")?.let { actor ->
                if ("launch" in actor) addError(pointer(at, "launch"), "a scenario runs no commands of its own: give the config's actor '$name' the 'launch', and this actor takes it")
                name to readActorBinding(JsonObject(actor - "launch"), at)
            }
        }.toMap().ifEmpty { defaultActors }
    }

    private fun JsonDocumentReader.readItem(element: JsonElement, at: String, actors: Set<String>, syntax: StepSyntax): ScenarioItem? {
        val item = objectAt(element, at, "an item") ?: return null
        checkKeys(item, at, ScenarioFormatKeys.ITEM)
        val context = StepContext(actors = actors, defaultActor = actors.singleOrNull() ?: DEFAULT_ACTOR, namespaces = SCENARIO_NAMESPACES, vocabulary = vocabulary)
        val result = ScenarioItem(
            id = requiredString(item, "id", at, what = "an item id").also { checkIdFormat(it, pointer(at, "id"), what = "item") },
            title = requiredString(item, "title", at, what = "an item title"),
            intent = requiredString(item, "intent", at, what = "an item intent: one plain sentence of what it shows"),
            hypothesis = string(item, "hypothesis", at)?.also { if (it.isBlank()) addError(pointer(at, "hypothesis"), "a hypothesis is one plain sentence of what might break; leave it out for an item that confirms the change") },
            sources = readSources(item, at),
            given = arrayAt(item["given"], pointer(at, "given"), "'given'").orEmpty().mapIndexedNotNull { index, entry ->
                readStateRef(entry, "${pointer(at, "given")}/$index", context, syntax)
            },
            requires = stringList(item, "requires", at).orEmpty(),
            skip = objectAt(item["skip"], pointer(at, "skip"), "'skip'")?.let { readSkip(it, pointer(at, "skip")) },
            steps = readSteps(item, at, context, syntax),
            cleanup = arrayAt(item["cleanup"], pointer(at, "cleanup"), "'cleanup'").orEmpty().mapIndexedNotNull { index, entry ->
                val cleanupAt = "${pointer(at, "cleanup")}/$index"
                objectAt(entry, cleanupAt, "a cleanup op")?.let { syntax.readOpCall(it, cleanupAt, context, extraKeys = emptySet()) }
            },
        )
        if (result.skip == null && result.steps.isEmpty()) addError(pointer(at, "steps"), "an item needs at least one step")
        if (result.skip == null && result.steps.isNotEmpty() && result.steps.none { it.expectations.isNotEmpty() }) {
            addError(pointer(at, "steps"), "an item needs at least one 'expect': its expectations alone decide whether it passes")
        }
        if (result.hypothesis != null) {
            result.steps.forEachIndexed { stepIndex, step ->
                step.expectations.forEachIndexed { index, expectation ->
                    if (expectation.holdMillis == null) {
                        addError("${pointer(at, "steps")}/$stepIndex/expect/$index", "a probe's expectation needs a 'hold': without one it passes the first time it holds, which can be before the action took effect; give it a 'hold' in ms that it has to keep holding for")
                    }
                }
            }
        }
        return result
    }

    private fun JsonDocumentReader.readSources(item: JsonObject, at: String): List<ScenarioSource> {
        val sourceArray = arrayAt(item["source"], pointer(at, "source"), "'source'")
        if (sourceArray.isNullOrEmpty()) {
            addError(pointer(at, "source"), "an item names where its expectation came from: one or more of {\"diff\": \"path:12-20\"}, {\"code\": \"path:12-20\"}, {\"spec\": \"file#section\"}, {\"pr\": \"quote\"}")
        }
        return sourceArray.orEmpty().mapIndexedNotNull { index, source -> readSource(source, "${pointer(at, "source")}/$index") }
    }

    private fun JsonDocumentReader.readSteps(item: JsonObject, at: String, context: StepContext, syntax: StepSyntax): List<ScenarioStep> {
        val multipleActors = (context.actors?.size ?: 0) > 1
        val stepElements = arrayAt(item["steps"], pointer(at, "steps"), "'steps'").orEmpty()
        val stepIndicesWithUntil = stepElements.indices.filter { (stepElements[it] as? JsonObject)?.containsKey("until") == true }
        if (stepElements.lastIndex in stepIndicesWithUntil) {
            addError("${pointer(at, "steps")}/${stepElements.lastIndex}/until", "the last step has no next step for its 'until' to wait for, so what it waits for is a check: put it in 'expect'")
        }
        if ("hypothesis" in item) {
            (stepIndicesWithUntil - stepElements.lastIndex).forEach { index ->
                addWarning(
                    "${pointer(at, "steps")}/$index/until",
                    "a probe rarely needs an 'until': each step already waits for the UI to settle after its action, and 'expect' waits for what it checks; " +
                        "an 'until' that never holds stops the item instead of failing it, so wait only for what the next step needs, never for the value the hypothesis is about",
                )
            }
        }
        return stepElements.mapIndexedNotNull { index, step ->
            val stepAt = "${pointer(at, "steps")}/$index"
            if (multipleActors && (step as? JsonObject)?.containsKey("on") == false) addError(stepAt, "with several actors, every step names the actor it runs on ('on')")
            syntax.readStep(step, stepAt, context)
        }
    }

    private fun JsonDocumentReader.readStateRef(element: JsonElement, at: String, context: StepContext, syntax: StepSyntax): StateRef? {
        val entry = when {
            element is JsonPrimitive && element.isString -> JsonObject(mapOf("state" to element))
            element is JsonObject -> element.also { checkKeys(it, at, setOf("on", "state", "args")) }
            else -> return null.also { addError(at, "a given state is its name, or {\"on\", \"state\", \"args\"}") }
        }
        val stateName = requiredString(entry, "state", at, what = "the state's name ('state')")
        val actors = context.actors.orEmpty()
        if (actors.size > 1 && "on" !in entry) addError(at, "with several actors, a given state names the actor it is reached on ('on')")
        val on = string(entry, "on", at) ?: context.defaultActor
        if (on !in actors) addError(pointer(at, "on"), "actor '$on' is not declared; add it under 'actors' in the scenario")
        val declaredParamNames = vocabulary.states[stateName] ?: BuiltIns.states[stateName]
        if (declaredParamNames == null) addError(pointer(at, "state"), undefinedNameMessage(kind = "state", name = stateName, definedNames = vocabulary.states.keys, section = "states"))
        return StateRef(on = on, state = stateName, args = syntax.readArgs(entry, at, context, declaredParamNames))
    }

    private fun JsonDocumentReader.readSkip(skip: JsonObject, at: String): SkipDeclaration? {
        checkKeys(skip, at, setOf("reason", "needs"))
        val reasonWireName = requiredString(skip, "reason", at, what = "a skip reason")
        val reason = SkipReason.ofWireName(reasonWireName)
        if (reason == null && reasonWireName.isNotEmpty()) {
            addError(pointer(at, "reason"), "unknown skip reason '$reasonWireName'; one of ${SkipReason.entries.joinToString(transform = SkipReason::wireName)}")
        }
        val needs = requiredString(skip, "needs", at, what = "what it would take to verify the item ('needs')")
        return reason?.let { SkipDeclaration(reason = it, needs = needs) }
    }

    private fun JsonDocumentReader.readSource(element: JsonElement, at: String): ScenarioSource? {
        val source = objectAt(element, at, "a source") ?: return null
        checkKeys(source, at, setOf("diff", "code", "spec", "pr"))
        if (source.size != 1) {
            addError(at, "a source has exactly one of 'diff', 'code', 'spec' or 'pr'")
            return null
        }
        string(source, "diff", at)?.let { return readDiffHunk(it, pointer(at, "diff")) }
        string(source, "code", at)?.let { return readCodeLocation(it, pointer(at, "code")) }
        string(source, "spec", at)?.let { return ScenarioSource.SpecSection(it) }
        return string(source, "pr", at)?.let(ScenarioSource::PullRequestText)
    }

    private fun JsonDocumentReader.readDiffHunk(text: String, at: String): ScenarioSource.DiffHunk? {
        val match = DIFF_HUNK_PATTERN.matchEntire(text)
        if (match == null) {
            addError(at, "a diff source is 'path:first-last' (or 'path:line') on the new side of the diff, or the old side for a file the change deletes, e.g. 'app/src/Order.kt:40-58'")
            return null
        }
        val first = match.groupValues[2].toInt()
        val last = match.groupValues[3].takeIf(String::isNotEmpty)?.toInt() ?: first
        if (last < first) addError(at, "the range ends before it starts")
        return ScenarioSource.DiffHunk(path = match.groupValues[1], lines = first..last)
    }

    private fun JsonDocumentReader.readCodeLocation(text: String, at: String): ScenarioSource.CodeLocation? {
        val match = CODE_LOCATION_PATTERN.matchEntire(text)
        if (match == null || match.groupValues[1].isBlank()) {
            addError(at, "a code source is 'path', 'path:line' or 'path:first-last', with lines counted from 1 in the file as the change leaves it, e.g. 'app/src/Order.kt:40-58'")
            return null
        }
        val first = match.groupValues[2].takeIf(String::isNotEmpty)?.toInt()
        val lines = first?.let { it..(match.groupValues[3].takeIf(String::isNotEmpty)?.toInt() ?: it) }
        if (lines?.isEmpty() == true) addError(at, "the range ends before it starts")
        return ScenarioSource.CodeLocation(path = match.groupValues[1], lines = lines)
    }

    private fun JsonDocumentReader.readTestCitation(element: JsonElement, at: String): TestCitation? {
        val citation = objectAt(element, at, "a test citation") ?: return null
        checkKeys(citation, at, setOf("diff", "test"))
        val hunk = readDiffHunk(requiredString(citation, "diff", at, what = "the diff lines the test covers"), pointer(at, "diff"))
        val test = requiredString(citation, "test", at, what = "the covering test, as 'path#name'")
        return hunk?.let { TestCitation(source = it, test = test) }
    }

    private fun JsonDocumentReader.readUnitTestCandidate(element: JsonElement, at: String): UnitTestCandidate? {
        val candidate = objectAt(element, at, "a unit-test candidate") ?: return null
        checkKeys(candidate, at, setOf("source", "expectation"))
        if (candidate["source"] == null) addError(pointer(at, "source"), "a candidate names its source")
        val source = candidate["source"]?.let { readSource(it, pointer(at, "source")) }
        val expectation = requiredString(candidate, "expectation", at, what = "the expectation a test should check")
        return source?.let { UnitTestCandidate(source = it, expectation = expectation) }
    }

    private fun JsonDocumentReader.checkIdFormat(id: String, at: String, what: String) {
        if (id.isNotEmpty() && !ID_PATTERN.matches(id)) addError(at, "a $what id is lowercase letters, digits, '-', '_' or '.', starting with a letter or digit")
    }

    companion object {
        /** The node actions of the app target: the Semantics plugin's `performNodeAction`. */
        val APP_NODE_ACTIONS: Set<String> = setOf(
            "Click", "LongClick", "SetText", "InsertText", "ImeAction", "ScrollBy", "ScrollToIndex",
            "BringIntoView", "RequestFocus", "Dismiss", "Expand", "Collapse",
        )
    }
}

/** Reads an actor's binding; the scenario and the config write them the same way. */
fun JsonDocumentReader.readActorBinding(actor: JsonObject, at: String): ActorBinding {
    checkKeys(actor, at, ScenarioFormatKeys.ACTOR)
    return ActorBinding(
        appName = string(actor, "appName", at),
        sessionName = string(actor, "sessionName", at),
        deviceName = string(actor, "deviceName", at),
        deviceId = string(actor, "deviceId", at),
        deviceSerial = string(actor, "deviceSerial", at),
        androidPackage = string(actor, "androidPackage", at),
        requires = stringList(actor, "requires", at).orEmpty(),
    )
}

val SCENARIO_NAMESPACES = setOf("env", "vars", "accounts")
private val ID_PATTERN = Regex("[a-z0-9][a-z0-9._-]*")
private val DIFF_HUNK_PATTERN = Regex("(.+):(\\d+)(?:-(\\d+))?")
private val CODE_LOCATION_PATTERN = Regex("([^:]+)(?::([1-9]\\d*)(?:-([1-9]\\d*))?)?")

/** The keys each part of a scenario may have; the JSON Schema shipped with the app-qa skill lists the same. */
object ScenarioFormatKeys {
    val SCENARIO = setOf("\$schema", "formatVersion", "id", "title", "actors", "items", "coveredByTests", "unitTestCandidates")
    val ITEM = setOf("id", "title", "intent", "hypothesis", "source", "given", "requires", "skip", "steps", "cleanup")
    val ACTOR = setOf("appName", "sessionName", "deviceName", "deviceId", "deviceSerial", "androidPackage", "requires")
    val STEP = setOf("on", "do", "until", "expect", "capture", "timeoutMillis", "note")
    val SELECTOR = setOf("testTag", "text", "textContains", "contentDescription", "role", "resourceId", "within", "nth")
}
