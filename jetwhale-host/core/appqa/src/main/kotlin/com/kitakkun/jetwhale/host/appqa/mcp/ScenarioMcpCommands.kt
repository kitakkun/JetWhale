package com.kitakkun.jetwhale.host.appqa.mcp

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.AppQaRunService
import com.kitakkun.jetwhale.host.appqa.FileProblem
import com.kitakkun.jetwhale.host.appqa.OutsideRunAction
import com.kitakkun.jetwhale.host.appqa.OutsideRunResult
import com.kitakkun.jetwhale.host.appqa.RunRequest
import com.kitakkun.jetwhale.host.appqa.RunStart
import com.kitakkun.jetwhale.host.appqa.ScenarioItemKeeper
import com.kitakkun.jetwhale.host.appqa.ScenarioRevisionCheck
import com.kitakkun.jetwhale.host.appqa.ScenarioRunFactory
import com.kitakkun.jetwhale.host.appqa.json.JsonDocumentReader
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.PreflightCheckRecord
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.report.observations
import com.kitakkun.jetwhale.host.appqa.report.overallVerdict
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.run.StepResult
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.SCENARIO_NAMESPACES
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.scenario.StepContext
import com.kitakkun.jetwhale.host.appqa.scenario.StepSyntax
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.mcp.HostMcpCommand
import com.kitakkun.jetwhale.host.mcp.JetWhaleMcpTool
import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.McpToolPermission
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class ValidateScenarioCommand : HostMcpCommand() {
    override val name: String = "jetwhale.validateScenario"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: checks a scenario file (or a directory of them), or a scenario given inline, and the project's .jetwhale/app-qa/config.json without running anything. " +
            "Returns {valid, errors, warnings, plan}: every problem with its file and a JSON Pointer, and the scenario rendered as one sentence per step. " +
            "Pass revisionOf (a previous run directory) to also check that a revision changes only how items are reached, never what their expect checks, their source or given. " +
            "With revisionOf, a file outside scenarios/ that the run kept a copy of under the same name is a revision: it stands in for the project's scenario of the same id, whose items it repeats."

    private val path by stringOrNull("Absolute path to a scenario .json file, or a directory of them, inside a project's .jetwhale/app-qa. Give this or scenario.")
    private val scenario by jsonObjectOrNull("A scenario as JSON, checked on its own without a file: its ids are not checked against the project's scenarios. Give this with project, or give path.")
    private val project by stringOrNull("Absolute path to the project, or any path inside it; needed with an inline scenario.")
    private val revisionOf by stringOrNull("Absolute path to the run directory whose scenario this revises.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val inlineScenario = arguments[scenario]
        val pathText = arguments[path]
        if ((inlineScenario == null) == (pathText == null)) throw JetWhaleMcpArgumentException("give either 'path' or 'scenario'")
        if (inlineScenario != null && arguments[revisionOf] != null) throw JetWhaleMcpArgumentException("'revisionOf' checks a scenario file; give it with 'path'")
        val anchorPath = pathText ?: arguments[project] ?: throw JetWhaleMcpArgumentException("an inline 'scenario' needs 'project'")
        val appQaProject = AppQaProject.containing(Path.of(anchorPath)) ?: throw JetWhaleMcpArgumentException("no .jetwhale/app-qa directory contains $anchorPath")
        val configReading = appQaProject.readConfig()
        val config = configReading.config ?: return problemsJson(configReading.problems, emptyList(), plan = null)
        if (inlineScenario != null) {
            val reading = ScenarioReader(appQaProject.vocabularyOf(config)).read(inlineScenario)
            val plan = reading.value?.let { ScenarioPlanRenderer(includesActorNames = it.actors.size > 1).renderScenario(it) }
            return problemsJson(reading.errors.map { FileProblem(INLINE_SCENARIO_FILE_NAME, it) }, reading.warnings.map { FileProblem(INLINE_SCENARIO_FILE_NAME, it) }, plan)
        }
        val previousRunDirectory = arguments[revisionOf]?.let(Path::of)
        val readings = appQaProject.readScenarios(listOf(Path.of(anchorPath)), config, previousRunDirectory)
        val revisionProblems = previousRunDirectory?.let { revisionProblemsOf(readings.scenarios.map(LoadedScenario::path), it) }.orEmpty()
        val plan = readings.scenarios.joinToString("\n") { ScenarioPlanRenderer(includesActorNames = it.scenario.actors.size > 1).renderScenario(it.scenario) }
        return problemsJson(readings.problems + revisionProblems, readings.warnings, plan)
    }

    private fun revisionProblemsOf(paths: List<Path>, previousRunDirectory: Path): List<FileProblem> = paths.flatMap { path ->
        val original = previousRunDirectory.resolve("scenarios").resolve(path.fileName)
        if (!original.isRegularFile()) return@flatMap emptyList()
        ScenarioRevisionCheck().problemsOf(original = Json.parseToJsonElement(Files.readString(original)), revised = Json.parseToJsonElement(Files.readString(path)))
            .map { FileProblem(path.toString(), it) }
    }
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class ListScenarioVocabularyCommand : HostMcpCommand() {
    override val name: String = "jetwhale.listScenarioVocabulary"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: lists what a scenario may refer to in this project — states and ops with their parameters, account names (never their values), the built-ins and the node actions. Read it before writing a scenario."

    private val project by string("Absolute path to the project directory, or any path inside it.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val appQaProject = AppQaProject.containing(Path.of(arguments[project])) ?: throw JetWhaleMcpArgumentException("no .jetwhale/app-qa directory contains ${arguments[project]}")
        val configReading = appQaProject.readConfig()
        val config = configReading.config ?: return problemsJson(configReading.problems, emptyList(), plan = null)
        return appQaProject.describeVocabulary(config).toString()
    }
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class RunScenarioCommand(
    private val runService: AppQaRunService,
    private val permissionsRepository: McpPermissionsRepository,
) : HostMcpCommand() {
    override val name: String = "jetwhale.runScenario"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: runs a scenario (or a directory of them) against the connected apps and returns {runId, runDirectory} at once; " +
            "follow it with jetwhale.getScenarioRun. The run writes run.json and its evidence under the project's .jetwhale/app-qa/runs/<runId>/. " +
            "Commands in the project's config run only when the \"Run project commands\" permission is granted."

    private val paths by stringList("Absolute paths to scenario .json files or directories of them, all in one project; run together as one run.")
    private val items by stringListOrNull("Item ids to run, plain or 'scenario/item'. Runs every item if omitted.")
    private val revisionOf by stringOrNull("The run directory this is a revision of; the revision is checked first. A run of every item then closes that run as superseded; one limited with items only tries the revision and leaves that run as it is. A revised file outside scenarios/, named as the run's copy it revises, stands in for the project's scenario of the same id.")
    private val capabilities by stringListOrNull("Capabilities this environment offers beyond the detected ones, e.g. 'platform:android'. A declared platform stands only for actors whose app reports none.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val request = RunRequest(
            scenarioPaths = arguments[paths].map(Path::of),
            itemIds = arguments[items]?.toSet(),
            previousRunDirectory = arguments[revisionOf]?.let(Path::of),
            declaredCapabilities = arguments[capabilities].orEmpty().toSet(),
            commandsAllowed = permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.RUN_PROJECT_COMMANDS), pluginId = null),
        )
        return when (val start = runService.startRun(request)) {
            is RunStart.Refused -> problemsJson(start.problems, emptyList(), plan = null)

            is RunStart.Started -> buildJsonObject {
                put("runId", start.runId)
                put("runDirectory", start.runDirectory.toString())
            }.toString()
        }
    }
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class GetScenarioRunCommand(private val runService: AppQaRunService) : HostMcpCommand() {
    override val name: String = "jetwhale.getScenarioRun"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: where a run stands — phase (superseded once a revision run replaced it), the computed verdict, and each item's outcome with its failures, or why it stopped (with every candidate node when a selector was ambiguous) or was blocked; " +
            "actorRebinds, when an actor's session ended during the run, says whether the actor was bound to a new session before the next item that used it; " +
            "observations lists each action on the app's UI, in items that passed too, that changed nothing in its UI tree within the config's steps.feedbackMillis, once per scenario however often it occurred and whatever its steps waited for or checked: {id, scenario, action, observed, count, items}, where count is how many times and items the scenario/item ids it occurred in; evaluation.json's observations refer to it by id. " +
            "waitSeconds holds the call until the run finishes or the time is up. The full record is run.json in the run directory."

    private val runId by string("The id jetwhale.runScenario returned.")
    private val waitSeconds by intOrNull("Wait up to this many seconds (at most 120) for the run to finish. Returns at once if omitted.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val waitMillis = (arguments[waitSeconds] ?: 0).coerceIn(0, MAX_WAIT_SECONDS) * 1000L
        val record = runService.awaitRun(arguments[runId], waitMillis) ?: throw JetWhaleMcpArgumentException("no run '${arguments[runId]}' in this host")
        return summaryJson(record).toString()
    }

    /** The parts of a run record an agent acts on, without the evidence. */
    private fun summaryJson(record: RunRecord): JsonObject = buildJsonObject {
        put("runId", record.runId)
        put("phase", record.phase.name.lowercase())
        put("verdict", record.overallVerdict().label)
        record.aborted?.let { put("aborted", it) }
        put("preflightFailures", JsonArray(record.preflight.filterNot(PreflightCheckRecord::passed).map { JsonPrimitive("${it.name}: ${it.detail}") }))
        if (record.actorRebinds.isNotEmpty()) {
            put(
                "actorRebinds",
                JsonArray(
                    record.actorRebinds.map { rebind ->
                        JsonPrimitive("${rebind.actor} before ${rebind.scenarioId}/${rebind.itemId}: " + (rebind.sessionId?.let { "bound to session $it" } ?: "not bound again: ${rebind.failure}"))
                    },
                ),
            )
        }
        put(
            "observations",
            JsonArray(
                record.observations().map { observation ->
                    buildJsonObject {
                        put("id", observation.id)
                        put("scenario", observation.scenarioId)
                        put("action", observation.actionSentence)
                        put("observed", observation.observedText)
                        put("count", observation.occurrenceCount)
                        put("items", JsonArray(observation.qualifiedItemIds.map(::JsonPrimitive)))
                    }
                },
            ),
        )
        put("items", JsonArray(record.items.map { it.toSummaryJson() }))
    }

    private fun ItemRecord.toSummaryJson(): JsonObject = buildJsonObject {
        put("id", qualifiedId)
        put("outcome", outcome.name.lowercase())
        blockedReason?.let { put("blockedReason", it) }
        skipReason?.let { put("skipReason", it) }
        val lastSteps = attempts.lastOrNull()?.steps.orEmpty()
        lastSteps.flatMap(StepRecord::failures).takeIf { it.isNotEmpty() }?.let { failures -> put("failures", JsonArray(failures.map(::JsonPrimitive))) }
        lastSteps.firstNotNullOfOrNull { step -> step.stop?.let { step.index to it } }?.let { (index, stop) ->
            put(
                "stop",
                buildJsonObject {
                    put("step", index)
                    put("reason", stop.reason.wireName)
                    put("message", stop.message)
                    put("candidates", JsonArray(stop.candidates.map(::JsonPrimitive)))
                },
            )
        }
    }
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class CancelScenarioRunCommand(private val runService: AppQaRunService) : HostMcpCommand() {
    override val name: String = "jetwhale.cancelScenarioRun"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String = "App QA: stops a run. What it recorded so far stays in its run directory."

    private val runId by string("The id jetwhale.runScenario returned.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String = buildJsonObject { put("cancelled", runService.cancelRun(arguments[runId])) }.toString()
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class RenderScenarioReportCommand(private val runService: AppQaRunService) : HostMcpCommand() {
    override val name: String = "jetwhale.renderScenarioReport"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: finishes a run's report from its run directory — computes diff coverage when a diff is given, folds in evaluation.json, judgment.json and disputes.json when present, writes report.md, " +
            "and the HTML report under report/ when the config's report.outputs include html or zip, and marks a finished run done; a run still going keeps going and gets a progress report. " +
            "Returns {verdict, markdown, html, errors}, html only when written. The verdict is computed, never taken from the evaluator or judge. " +
            "An observation evaluation.json gives a category is a finding too, and stays among the observations. " +
            "errors lists each problem in those three files — an unknown or missing key, a value outside its list, an item or observation id the run does not have — with its file and a JSON Pointer, for the agent that wrote the file to fix; the report folds in what it could read regardless."

    private val runDirectory by string("Absolute path to the run directory.")
    private val diff by stringOrNull("Absolute path to a unified diff (git diff output) of the change under test, for coverage.")
    private val diffBase by stringOrNull("What the diff is against, e.g. 'origin/main', for the report.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val writtenReport = runService.renderReport(Path.of(arguments[runDirectory]), arguments[diff]?.let(Path::of), arguments[diffBase])
        return buildJsonObject {
            put("verdict", writtenReport.record.overallVerdict().label)
            put("markdown", writtenReport.markdownFile.toString())
            writtenReport.htmlFile?.let { put("html", it.toString()) }
            put("errors", JsonArray(writtenReport.agentFileProblems.map(FileProblem::toJson)))
        }.toString()
    }
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class KeepScenarioItemsCommand : HostMcpCommand() {
    override val name: String = "jetwhale.keepScenarioItems"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: keeps items of a run as regression checks in the project's .jetwhale/app-qa/scenarios/. " +
            "Each is copied as the run's copy of its scenario has it into the scenarios/ file of the same name: a missing file is created from that copy with only the kept items and the \$schema the other scenarios/ files use, and in an existing one, whose \$schema stays as it is, the item replaces one of the same id or is added at the end. " +
            "Only an item that passed is kept; any other is refused with the reason, and the rest are still kept. " +
            "With writeRevisions true, every item of a scenarios/ file that the run's revision changed (run.json's revision.changedItems) is written there too, when it passed or was skipped and changes no more than selectors against that file; a failed or stopped one is refused. " +
            "Returns {kept: [{id, file}], refused: [{id, reason}]}."

    private val runDirectory by string("Absolute path to the run directory, under the project's .jetwhale/app-qa/runs.")
    private val items by stringList("Item ids to keep, as 'scenario/item', or plain when one scenario of the run has that id; may be empty when writeRevisions is true.")
    private val writeRevisions by booleanOrNull("True to also write the run's revisions of items scenarios/ already holds. Defaults to false.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val runDirectoryPath = Path.of(arguments[runDirectory])
        val appQaProject = AppQaProject.containing(runDirectoryPath) ?: throw JetWhaleMcpArgumentException("no .jetwhale/app-qa directory contains ${arguments[runDirectory]}")
        if (!runDirectoryPath.resolve(RUN_JSON_FILE_NAME).isRegularFile()) throw JetWhaleMcpArgumentException("${arguments[runDirectory]} has no $RUN_JSON_FILE_NAME; give the directory jetwhale.runScenario returned")
        val outcome = ScenarioItemKeeper(appQaProject).keepItems(runDirectoryPath, arguments[items], writesRevisions = arguments[writeRevisions] == true)
        return buildJsonObject {
            put(
                "kept",
                JsonArray(
                    outcome.keptFiles.map { (id, file) ->
                        buildJsonObject {
                            put("id", id)
                            put("file", file.toString())
                        }
                    },
                ),
            )
            put(
                "refused",
                JsonArray(
                    outcome.refusals.map { (id, reason) ->
                        buildJsonObject {
                            put("id", id)
                            put("reason", reason)
                        }
                    },
                ),
            )
        }.toString()
    }
}

private const val MAX_WAIT_SECONDS = 120

/** The file name a problem in an inline scenario reports. */
private const val INLINE_SCENARIO_FILE_NAME = "<inline scenario>"

private fun problemsJson(errors: List<FileProblem>, warnings: List<FileProblem>, plan: String?): String = buildJsonObject {
    put("valid", errors.isEmpty())
    put("errors", JsonArray(errors.map(FileProblem::toJson)))
    put("warnings", JsonArray(warnings.map(FileProblem::toJson)))
    plan?.let { put("plan", it) }
}.toString()

private fun FileProblem.toJson(): JsonObject = buildJsonObject {
    put("file", file)
    put("at", problem.at)
    put("message", problem.message)
}

@Inject
@ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
class RunScenarioStepCommand(
    private val runFactory: ScenarioRunFactory,
    private val permissionsRepository: McpPermissionsRepository,
) : HostMcpCommand() {
    override val name: String = "jetwhale.runScenarioStep"
    override val group: McpHostToolGroup = McpHostToolGroup.APP_QA
    override val description: String =
        "App QA: runs one scenario step, or reaches one named state, on an app right now, outside any run — to explore, navigate or set the app up with the scenario format's selectors. " +
            "A step's `do` can be {\"tool\": …} to call any plugin tool of that app through the host, even one this connection does not offer. " +
            "Turns on, as a run's preflight would, the Semantics plugin and the called tool's plugin when they are off and \"Manage plugins\" is allowed; they stay on. " +
            "The config's one actor that matches the session, if any, gives the device and package that gestures and the built-in states need; before a gesture, typed text or a button press, Mirror is asked to list its devices, and the step is refused when that device is not among them. " +
            "A step returns {outcome, failures, stop, blockedReason, guardViolation, output}, where output is what the step's action answered; a state returns {reached, detail, unsupported, guardViolation}. " +
            "Either adds hostChanges when it turned a plugin on."

    private val project by string("Absolute path to the project, or any path inside it: its config gives the states, ops and accounts.")
    private val sessionId by string("The app's session, from jetwhale.listSessions.")
    private val step by jsonObjectOrNull("One scenario step, without 'on'. Give this or state.")
    private val state by stringOrNull("A state from the config, or a built-in, to reach. Give this or step.")
    private val args by stringMapOrNull("The state's arguments.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val appQaProject = AppQaProject.containing(Path.of(arguments[project])) ?: throw JetWhaleMcpArgumentException("no .jetwhale/app-qa directory contains ${arguments[project]}")
        val configReading = appQaProject.readConfig()
        val config = configReading.config ?: return problemsJson(configReading.problems, emptyList(), plan = null)
        val action = when (val actionReading = readOutsideRunAction(arguments, appQaProject.vocabularyOf(config))) {
            is OutsideRunActionReading.Problems -> return problemsJson(actionReading.problems, emptyList(), plan = null)
            is OutsideRunActionReading.Parsed -> actionReading.action
        }
        val commandsAllowed = permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.RUN_PROJECT_COMMANDS), pluginId = null)
        return when (val result = runFactory.runOutsideRunAction(appQaProject, config, arguments[sessionId], commandsAllowed, action)) {
            is OutsideRunResult.Refused -> throw JetWhaleMcpArgumentException(result.reason)

            is OutsideRunResult.StateDone -> buildJsonObject {
                put("reached", result.outcome.record.reached)
                put("detail", result.outcome.record.detail)
                result.outcome.unsupportedPlatformReason?.let { put("unsupported", it) }
                result.outcome.guardViolation?.let { put("guardViolation", it) }
                putHostChanges(result.hostChanges)
            }.toString()

            is OutsideRunResult.StepDone -> buildJsonObject {
                putStepResult(result.stepResult)
                putHostChanges(result.hostChanges)
            }.toString()
        }
    }

    private fun JsonObjectBuilder.putHostChanges(hostChanges: List<String>) {
        if (hostChanges.isNotEmpty()) put("hostChanges", JsonArray(hostChanges.map(::JsonPrimitive)))
    }

    private sealed interface OutsideRunActionReading {
        data class Parsed(val action: OutsideRunAction) : OutsideRunActionReading

        data class Problems(val problems: List<FileProblem>) : OutsideRunActionReading
    }

    private fun readOutsideRunAction(arguments: JetWhaleMcpArguments, vocabulary: ProjectVocabulary): OutsideRunActionReading {
        val stepJson = arguments[step]
        val stateName = arguments[state]
        if ((stepJson == null) == (stateName == null)) throw JetWhaleMcpArgumentException("give either 'step' or 'state'")
        if (stateName != null) {
            return OutsideRunActionReading.Parsed(OutsideRunAction.State(StateRef(on = DEFAULT_ACTOR, state = stateName, args = arguments[args].orEmpty().mapValues { TemplatedText(it.value) })))
        }
        val reader = JsonDocumentReader()
        val context = StepContext(actors = setOf(DEFAULT_ACTOR), defaultActor = DEFAULT_ACTOR, namespaces = SCENARIO_NAMESPACES, vocabulary = vocabulary)
        val parsedStep = StepSyntax(reader).readStep(requireNotNull(stepJson), "", context)
        val problems = reader.collectedErrors.map { FileProblem(INLINE_SCENARIO_FILE_NAME, it) }
        return if (parsedStep == null || problems.isNotEmpty()) OutsideRunActionReading.Problems(problems) else OutsideRunActionReading.Parsed(OutsideRunAction.Step(parsedStep))
    }

    private fun JsonObjectBuilder.putStepResult(result: StepResult) {
        put("outcome", result.record.outcome.name.lowercase())
        if (result.record.failures.isNotEmpty()) put("failures", JsonArray(result.record.failures.map(::JsonPrimitive)))
        result.record.stop?.let { stop ->
            put(
                "stop",
                buildJsonObject {
                    put("reason", stop.reason.wireName)
                    put("message", stop.message)
                    put("candidates", JsonArray(stop.candidates.map(::JsonPrimitive)))
                },
            )
        }
        result.blockedReason?.let { put("blockedReason", it) }
        result.guardViolation?.let { put("guardViolation", it) }
        result.actionOutput?.let { put("output", it) }
    }
}
