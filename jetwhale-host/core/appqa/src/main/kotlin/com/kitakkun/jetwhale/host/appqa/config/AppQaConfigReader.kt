package com.kitakkun.jetwhale.host.appqa.config

import com.kitakkun.jetwhale.host.appqa.json.FORMAT_VERSION
import com.kitakkun.jetwhale.host.appqa.json.JsonDocumentReader
import com.kitakkun.jetwhale.host.appqa.json.pointer
import com.kitakkun.jetwhale.host.appqa.scenario.BUILT_IN_PREFIX
import com.kitakkun.jetwhale.host.appqa.scenario.DocumentReading
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import com.kitakkun.jetwhale.host.appqa.scenario.StepContext
import com.kitakkun.jetwhale.host.appqa.scenario.StepSyntax
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.appqa.scenario.readActorBinding
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads `.jetwhale/app-qa/config.json`. A missing file is the all-defaults config; every section is
 * optional and every feature in it is on unless `enabled` is false. Unknown keys are reported with
 * JSON Pointers, like a scenario's.
 */
class AppQaConfigReader {

    /** @param document The config, or null when the project has none. */
    fun read(document: JsonElement?): DocumentReading<AppQaConfig> {
        val reader = JsonDocumentReader()
        val root = document ?: JsonObject(mapOf("formatVersion" to JsonPrimitive(FORMAT_VERSION)))
        val config = (root as? JsonObject)?.let { reader.readConfig(it) }
        if (root !is JsonObject) reader.addError("", "the config is a JSON object")
        return DocumentReading(value = config.takeIf { reader.collectedErrors.isEmpty() }, errors = reader.collectedErrors, warnings = reader.collectedWarnings)
    }

    private fun JsonDocumentReader.readConfig(root: JsonObject): AppQaConfig {
        checkKeys(root, "", TOP_LEVEL_KEYS)
        checkFormatVersion(root)
        val vocabulary = readVocabulary(root)
        val syntax = StepSyntax(this)
        val commandsContext = StepContext(actors = null, defaultActor = RECIPE_ACTOR, namespaces = setOf("env", "accounts"), vocabulary = vocabulary)
        return AppQaConfig(
            actors = objectAt(root["actors"], "/actors", "'actors'").orEmpty().mapNotNull { (name, element) ->
                objectAt(element, pointer("/actors", name), "an actor")?.let { name to readActorBinding(it, pointer("/actors", name)) }
            }.toMap(),
            sessionWaitMillis = long(section(root, "session", setOf("waitMillis")), "waitMillis", "/session") ?: DEFAULT_SESSION_WAIT_MILLIS,
            stepTimeoutMillis = long(section(root, "steps", setOf("timeoutMillis")), "timeoutMillis", "/steps") ?: DEFAULT_STEP_TIMEOUT_MILLIS,
            capabilities = stringList(root, "capabilities", "").orEmpty(),
            accounts = readAccounts(root),
            states = objectAt(root["states"], "/states", "'states'").orEmpty().mapNotNull { (name, element) ->
                readState(element, pointer("/states", name), syntax, vocabulary)?.let { name to it }
            }.toMap(),
            ops = objectAt(root["ops"], "/ops", "'ops'").orEmpty().mapNotNull { (name, element) ->
                readOp(element, pointer("/ops", name), syntax, vocabulary)?.let { name to it }
            }.toMap(),
            preflight = readPreflight(root, syntax, commandsContext),
            setup = readProcesses(root["setup"], "/setup", commandsContext, syntax),
            launch = readProcesses(root["launch"], "/launch", commandsContext, syntax),
            teardown = readProcesses(root["teardown"], "/teardown", commandsContext, syntax),
            features = readFeatures(root),
            evidence = readEvidenceSettings(root),
            masking = readMasking(root),
            coverageExclusions = stringList(section(root, "coverage", COVERAGE_KEYS), "exclude", "/coverage") ?: DEFAULT_COVERAGE_EXCLUSIONS,
            platformRules = readPlatformRules(section(root, "coverage", COVERAGE_KEYS)),
            allowedHosts = stringList(section(root, "environmentGuard", setOf("enabled", "allowedHosts")), "allowedHosts", "/environmentGuard"),
            budgets = readBudgets(root),
            runsToKeep = int(section(root, "runs", setOf("keep")), "keep", "/runs") ?: DEFAULT_RUNS_TO_KEEP,
            report = readReport(root),
            labels = readLabels(root),
        )
    }

    /** The names the config defines, read first so every reference in it can be checked. */
    private fun JsonDocumentReader.readVocabulary(root: JsonObject): ProjectVocabulary = ProjectVocabulary(
        states = definedParams(root, "states"),
        ops = definedParams(root, "ops"),
        accounts = objectAt(root["accounts"], "/accounts", "'accounts'").orEmpty().mapValues { (_, fields) -> (fields as? JsonObject)?.keys.orEmpty() },
        nodeActions = ScenarioReader.APP_NODE_ACTIONS,
    )

    private fun JsonDocumentReader.definedParams(root: JsonObject, section: String): Map<String, Set<String>> = objectAt(root[section], "/$section", "'$section'").orEmpty().mapValues { (name, element) ->
        checkProjectName(name, pointer("/$section", name))
        readParams(element, pointer("/$section", name)).keys
    }

    private fun JsonDocumentReader.readAccounts(root: JsonObject): Map<String, Map<String, TemplatedText>> = objectAt(root["accounts"], "/accounts", "'accounts'").orEmpty().mapNotNull { (name, element) ->
        val at = pointer("/accounts", name)
        checkProjectName(name, at)
        objectAt(element, at, "an account")?.let { fields ->
            name to fields.mapNotNull { (field, value) ->
                if (value is JsonPrimitive && value.isString) field to TemplatedText(value.content) else null.also { addError(pointer(at, field), "an account field is a string") }
            }.toMap()
        }
    }.toMap()

    private fun JsonDocumentReader.readFeatures(root: JsonObject): FeatureSwitches = FeatureSwitches(
        progressScreen = isEnabled(root, "progress", setOf("enabled")),
        video = isEnabled(root, "video", setOf("enabled")),
        supervisor = isEnabled(root, "supervisor", setOf("enabled", "maxAttemptsPerItem")),
        evaluator = isEnabled(root, "evaluator", setOf("enabled")),
        judge = isEnabled(root, "judge", setOf("enabled")),
        coverage = isEnabled(root, "coverage", COVERAGE_KEYS),
        flakyRetry = isEnabled(root, "flakyRetry", setOf("enabled")),
        environmentGuard = isEnabled(root, "environmentGuard", setOf("enabled", "allowedHosts")),
        pullRequestComment = isEnabled(root, "prComment", setOf("enabled", "evidence")),
        unitTestCandidates = isEnabled(root, "unitTestCandidates", setOf("enabled")),
        scenarioPromotion = isEnabled(root, "scenarioPromotion", setOf("enabled")),
        probes = isEnabled(root, "probes", PROBES_KEYS),
    )

    private fun JsonDocumentReader.isEnabled(root: JsonObject, key: String, known: Set<String>): Boolean = boolean(section(root, key, known), "enabled", "/$key") ?: true

    private fun JsonDocumentReader.readEvidenceSettings(root: JsonObject): EvidenceSettings {
        val evidence = section(root, "evidence", setOf("enabled", "providers", "kinds"))
        return EvidenceSettings(
            enabled = boolean(evidence, "enabled", "/evidence") ?: true,
            disabledProviderIds = disabledNames(evidence["providers"], "/evidence/providers"),
            disabledKinds = disabledNames(evidence["kinds"], "/evidence/kinds"),
        )
    }

    private fun JsonDocumentReader.readMasking(root: JsonObject): MaskingRules {
        val defaultHeaders = listOf("Authorization", "Proxy-Authorization", "Cookie", "Set-Cookie", "X-Api-Key")
        val defaultJsonFields = listOf("password", "token", "accessToken", "refreshToken", "secret", "apiKey")
        val masking = section(root, "masking", setOf("headers", "jsonFields", "jsonPointers", "patterns"))
        return MaskingRules(
            headers = (defaultHeaders + stringList(masking, "headers", "/masking").orEmpty()).map(String::lowercase).toSet(),
            jsonFields = (defaultJsonFields + stringList(masking, "jsonFields", "/masking").orEmpty()).toSet(),
            jsonPointers = stringList(masking, "jsonPointers", "/masking").orEmpty(),
            patterns = stringList(masking, "patterns", "/masking").orEmpty().mapIndexedNotNull { index, pattern ->
                runCatching { Regex(pattern) }.getOrElse { failure -> null.also { addError("/masking/patterns/$index", "not a regular expression: ${failure.message}") } }
            },
        )
    }

    private fun JsonDocumentReader.readPlatformRules(coverage: JsonObject): List<PlatformRule> {
        val kotlinMultiplatformRules = listOf(
            PlatformRule("**/src/commonMain/**", setOf("*")),
            PlatformRule("**/src/androidMain/**", setOf("android")),
            PlatformRule("**/src/iosMain/**", setOf("ios")),
            PlatformRule("**/src/appleMain/**", setOf("ios")),
            PlatformRule("**/src/jvmMain/**", setOf("desktop")),
            PlatformRule("**/src/desktopMain/**", setOf("desktop")),
            PlatformRule("**/src/jsMain/**", setOf("web")),
            PlatformRule("**/src/wasmJsMain/**", setOf("web")),
            PlatformRule("**", setOf("*")),
        )
        val platforms = objectAt(coverage["platforms"], "/coverage/platforms", "'platforms'") ?: return kotlinMultiplatformRules
        return platforms.mapNotNull { (glob, element) ->
            val names = when {
                element is JsonPrimitive && element.isString -> setOf(element.content)
                else -> arrayAt(element, pointer("/coverage/platforms", glob), "the platforms")?.mapNotNull { (it as? JsonPrimitive)?.content }?.toSet()
            }
            names?.let { PlatformRule(glob = glob, platforms = it) }
        } + kotlinMultiplatformRules
    }

    private fun JsonDocumentReader.readBudgets(root: JsonObject): Budgets {
        val budgets = section(root, "budgets", setOf("itemWallMillis", "runWallMillis"))
        return Budgets(
            supervisorAttemptsPerItem = int(section(root, "supervisor", setOf("enabled", "maxAttemptsPerItem")), "maxAttemptsPerItem", "/supervisor") ?: DEFAULT_SUPERVISOR_ATTEMPTS,
            maxProbeItems = int(section(root, "probes", PROBES_KEYS), "maxItems", "/probes")
                ?.also { if (it < 0) addError("/probes/maxItems", "'maxItems' is 0 or more") }
                ?: DEFAULT_MAX_PROBE_ITEMS,
            itemWallMillis = long(budgets, "itemWallMillis", "/budgets") ?: DEFAULT_ITEM_WALL_MILLIS,
            runWallMillis = long(budgets, "runWallMillis", "/budgets") ?: DEFAULT_RUN_WALL_MILLIS,
        )
    }

    private fun JsonDocumentReader.readReport(root: JsonObject): ReportSettings {
        val knownReportOutputs = listOf("html", "markdown", "zip", "artifact")
        val report = section(root, "report", setOf("outputs"))
        val comment = section(root, "prComment", setOf("enabled", "evidence"))
        val commentEvidence = string(comment, "evidence", "/prComment")?.let { name ->
            CommentEvidence.entries.firstOrNull { it.wireName == name }
                ?: null.also { addError("/prComment/evidence", "one of ${CommentEvidence.entries.joinToString(transform = CommentEvidence::wireName)}") }
        }
        val outputs = stringList(report, "outputs", "/report")?.onEachIndexed { index, output ->
            if (output !in knownReportOutputs) addError("/report/outputs/$index", "one of ${knownReportOutputs.joinToString()}")
        }
        return ReportSettings(outputs = outputs ?: listOf("html", "markdown"), pullRequestCommentEvidence = commentEvidence ?: CommentEvidence.Auto)
    }

    private fun JsonDocumentReader.readLabels(root: JsonObject): Map<String, String> = objectAt(root["labels"], "/labels", "'labels'").orEmpty().mapNotNull { (category, label) ->
        if (category !in FINDING_CATEGORIES) addError(pointer("/labels", category), "unknown category '$category'; one of ${FINDING_CATEGORIES.joinToString()}")
        (label as? JsonPrimitive)?.content?.let { category to it }
    }.toMap()

    private fun JsonDocumentReader.readPreflight(root: JsonObject, syntax: StepSyntax, context: StepContext): PreflightSettings {
        val preflight = section(root, "preflight", setOf("timeoutMillis", "ops", "checks"))
        return PreflightSettings(
            timeoutMillis = long(preflight, "timeoutMillis", "/preflight") ?: DEFAULT_PREFLIGHT_TIMEOUT_MILLIS,
            ops = arrayAt(preflight["ops"], "/preflight/ops", "'ops'").orEmpty().mapIndexedNotNull { index, entry ->
                objectAt(entry, "/preflight/ops/$index", "an op call")?.let { syntax.readOpCall(it, "/preflight/ops/$index", context, extraKeys = emptySet()) }
            },
            disabledChecks = disabledNames(preflight["checks"], "/preflight/checks"),
        )
    }

    private fun JsonDocumentReader.section(root: JsonObject, key: String, known: Set<String>): JsonObject {
        val section = objectAt(root[key], "/$key", "'$key'") ?: return JsonObject(emptyMap())
        checkKeys(section, "/$key", known)
        return section
    }

    private fun JsonDocumentReader.disabledNames(element: JsonElement?, at: String): Set<String> = objectAt(element, at, "a map of names to {\"enabled\": false}").orEmpty().mapNotNull { (name, setting) ->
        val settingAt = pointer(at, name)
        val settingObject = objectAt(setting, settingAt, "a setting") ?: return@mapNotNull null
        checkKeys(settingObject, settingAt, setOf("enabled"))
        name.takeIf { boolean(settingObject, "enabled", settingAt) == false }
    }.toSet()

    private fun JsonDocumentReader.readParams(element: JsonElement, at: String): Map<String, ParamKind> {
        val definition = element as? JsonObject ?: return emptyMap()
        return objectAt(definition["params"], pointer(at, "params"), "'params'").orEmpty().mapNotNull { (name, kind) ->
            val kindName = (kind as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            val paramKind = ParamKind.entries.firstOrNull { it.wireName == kindName }
            if (paramKind == null) addError(pointer(pointer(at, "params"), name), "a parameter's kind is one of ${ParamKind.entries.joinToString { "\"${it.wireName}\"" }}")
            paramKind?.let { name to it }
        }.toMap()
    }

    private fun JsonDocumentReader.readState(element: JsonElement, at: String, syntax: StepSyntax, vocabulary: ProjectVocabulary): StateDefinition? {
        val definition = objectAt(element, at, "a state") ?: return null
        checkKeys(definition, at, setOf("description", "params", "recipe", "check"))
        val context = StepContext(actors = null, defaultActor = RECIPE_ACTOR, namespaces = DEFINITION_NAMESPACES, vocabulary = vocabulary)
        val recipeArray = arrayAt(definition["recipe"], pointer(at, "recipe"), "'recipe'")
        if (recipeArray.isNullOrEmpty()) addError(pointer(at, "recipe"), "a state needs a recipe: commands, ops, steps or tool calls that reach it")
        return StateDefinition(
            description = string(definition, "description", at),
            params = readParams(definition, at),
            recipe = recipeArray.orEmpty().mapIndexedNotNull { index, step -> readRecipeStep(step, "${pointer(at, "recipe")}/$index", context, syntax) },
            check = definition["check"]?.let { syntax.readCondition(it, pointer(at, "check"), context, RECIPE_ACTOR) },
        )
    }

    private fun JsonDocumentReader.readRecipeStep(element: JsonElement, at: String, context: StepContext, syntax: StepSyntax): RecipeStep? {
        val step = objectAt(element, at, "a recipe step") ?: return null
        return when {
            "command" in step -> readProcess(step, at, context, syntax)?.let(RecipeStep::Command)

            "op" in step -> syntax.readOpCall(step, at, context, extraKeys = emptySet())?.let(RecipeStep::RunOp)

            "steps" in step -> {
                checkKeys(step, at, setOf("steps"))
                RecipeStep.Steps(
                    arrayAt(step["steps"], pointer(at, "steps"), "'steps'").orEmpty()
                        .mapIndexedNotNull { index, entry -> syntax.readStep(entry, "${pointer(at, "steps")}/$index", context) },
                )
            }

            "tool" in step -> {
                checkKeys(step, at, setOf("tool", "arguments"))
                RecipeStep.CallTool(tool = requiredString(step, "tool", at, what = "the tool's name"), arguments = objectAt(step["arguments"], pointer(at, "arguments"), "'arguments'") ?: JsonObject(emptyMap()))
            }

            else -> null.also { addError(at, "a recipe step is a 'command', an 'op', 'steps' or a 'tool'") }
        }
    }

    private fun JsonDocumentReader.readOp(element: JsonElement, at: String, syntax: StepSyntax, vocabulary: ProjectVocabulary): OpDefinition? {
        val definition = objectAt(element, at, "an op") ?: return null
        checkKeys(definition, at, setOf("description", "params", "http", "command", "tool", "arguments", "timeoutMillis", "workingDirectory"))
        val context = StepContext(actors = null, defaultActor = RECIPE_ACTOR, namespaces = DEFINITION_NAMESPACES, vocabulary = vocabulary)
        val kinds = listOf("http", "command", "tool").filter { it in definition }
        if (kinds.size != 1) addError(at, "an op is exactly one of 'http', 'command' or 'tool'")
        val implementation = when (kinds.singleOrNull()) {
            "http" -> objectAt(definition["http"], pointer(at, "http"), "'http'")?.let { syntax.readHttpRequest(it, pointer(at, "http"), context) }?.let(OpImplementation::Http)
            "command" -> readProcess(JsonObject(definition.filterKeys { it in setOf("command", "workingDirectory", "timeoutMillis") }), at, context, syntax)?.let(OpImplementation::Command)
            "tool" -> OpImplementation.Tool(requiredString(definition, "tool", at, what = "the tool's name"), objectAt(definition["arguments"], pointer(at, "arguments"), "'arguments'") ?: JsonObject(emptyMap()))
            else -> null
        } ?: return null
        return OpDefinition(
            description = string(definition, "description", at),
            params = readParams(definition, at),
            implementation = implementation,
            timeoutMillis = if (implementation is OpImplementation.Command) implementation.command.timeoutMillis else positiveTimeoutMillis(definition, at),
        )
    }

    private fun JsonDocumentReader.positiveTimeoutMillis(parent: JsonObject, at: String): Long? = long(parent, "timeoutMillis", at)?.also {
        if (it < 1) addError(pointer(at, "timeoutMillis"), "a timeout is at least 1 ms")
    }

    private fun JsonDocumentReader.readProcesses(element: JsonElement?, at: String, context: StepContext, syntax: StepSyntax): List<ProcessCommand> = arrayAt(element, at, "a list of processes").orEmpty().mapIndexedNotNull { index, entry ->
        objectAt(entry, "$at/$index", "a process")?.let { readProcess(it, "$at/$index", context, syntax) }
    }

    private fun JsonDocumentReader.readProcess(process: JsonObject, at: String, context: StepContext, syntax: StepSyntax): ProcessCommand? {
        checkKeys(process, at, setOf("command", "workingDirectory", "background", "readyLine", "timeoutMillis"))
        val arguments = stringList(process, "command", at)
        if (arguments.isNullOrEmpty()) {
            addError(pointer(at, "command"), "a command is a non-empty list of arguments, e.g. [\"./gradlew\", \":server:run\"]; for a shell, [\"sh\", \"-c\", \"…\"]")
            return null
        }
        return ProcessCommand(
            arguments = arguments.mapIndexed { index, argument -> syntax.readTemplatedText(argument, "${pointer(at, "command")}/$index", context) },
            workingDirectory = string(process, "workingDirectory", at),
            background = boolean(process, "background", at) ?: false,
            readyLine = string(process, "readyLine", at),
            timeoutMillis = positiveTimeoutMillis(process, at) ?: DEFAULT_PROCESS_TIMEOUT_MILLIS,
        )
    }

    private fun JsonDocumentReader.checkProjectName(name: String, at: String) {
        if (name.startsWith(BUILT_IN_PREFIX)) addError(at, "names starting with '$BUILT_IN_PREFIX' are reserved for built-ins")
        if (!PROJECT_NAME_PATTERN.matches(name)) addError(at, "a name is letters, digits and '_', starting with a letter")
    }
}

/** The actor a state's or op's own steps and checks run on: the one the state is reached on. */
const val RECIPE_ACTOR = "\u0000actor"

val FINDING_CATEGORIES = listOf("bug", "spec-outdated", "spec-mismatch", "unspecified-behavior", "ux-concern")

private val DEFINITION_NAMESPACES = setOf("env", "args", "accounts")
private val PROJECT_NAME_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*")
private val COVERAGE_KEYS = setOf("enabled", "exclude", "platforms")
private val PROBES_KEYS = setOf("enabled", "maxItems")
private val TOP_LEVEL_KEYS = setOf(
    "\$schema", "formatVersion", "actors", "session", "steps", "capabilities", "accounts", "states", "ops", "preflight",
    "setup", "launch", "teardown", "progress", "video", "supervisor", "evaluator", "judge", "coverage", "flakyRetry",
    "environmentGuard", "prComment", "unitTestCandidates", "scenarioPromotion", "probes", "evidence", "masking", "budgets", "runs",
    "report", "labels",
)
private const val DEFAULT_SESSION_WAIT_MILLIS = 120_000L
private const val DEFAULT_STEP_TIMEOUT_MILLIS = 5_000L
private const val DEFAULT_PROCESS_TIMEOUT_MILLIS = 120_000L
private const val DEFAULT_PREFLIGHT_TIMEOUT_MILLIS = 60_000L
private const val DEFAULT_SUPERVISOR_ATTEMPTS = 3
private const val DEFAULT_MAX_PROBE_ITEMS = 5
private const val DEFAULT_ITEM_WALL_MILLIS = 300_000L
private const val DEFAULT_RUN_WALL_MILLIS = 3_600_000L
private const val DEFAULT_RUNS_TO_KEEP = 20
private val DEFAULT_COVERAGE_EXCLUSIONS = listOf(
    "**/*.md", "docs/**", "**/src/test/**", "**/src/*Test/**", "**/*.gradle.kts", "gradle/**", ".github/**", "**/*.api", ".jetwhale/**",
)
