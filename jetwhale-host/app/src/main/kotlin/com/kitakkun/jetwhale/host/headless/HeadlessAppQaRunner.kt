package com.kitakkun.jetwhale.host.headless

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.AppQaRunService
import com.kitakkun.jetwhale.host.appqa.RunRequest
import com.kitakkun.jetwhale.host.appqa.RunStart
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.config.ProcessCommand
import com.kitakkun.jetwhale.host.appqa.matchesSession
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.report.OverallVerdict
import com.kitakkun.jetwhale.host.appqa.report.overallVerdict
import com.kitakkun.jetwhale.host.appqa.run.EvidenceMasker
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.run.ResolutionScope
import com.kitakkun.jetwhale.host.appqa.run.TemplateResolver
import com.kitakkun.jetwhale.host.appqa.run.UnresolvedReferenceException
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.appqa.scenario.actorBindingsOver
import com.kitakkun.jetwhale.host.cli.AppQaDiff
import com.kitakkun.jetwhale.host.cli.AppQaRunOptions
import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.McpToolPermission
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path

/** Exit codes of `--app-qa-run`, by the run's computed verdict. */
enum class AppQaExitCode(val code: Int) {
    Verified(0),
    Failed(1),
    Incomplete(2),

    /** The scenarios or the config did not pass validation, or no project contains the path. */
    Refused(3),
}

/**
 * `--app-qa-run`: brings the project's environment up with its setup commands, waits for the apps of
 * actors without a launch to connect, runs the scenarios (whose preflight launches each actor that
 * has one), writes the reports, tears the environment down, and answers with an exit code by the
 * verdict. What it prints is for a CI log.
 */
@Inject
class HeadlessAppQaRunner(
    private val runService: AppQaRunService,
    private val debugSessionRepository: DebugSessionRepository,
    private val permissionsRepository: McpPermissionsRepository,
) {
    suspend fun run(options: AppQaRunOptions, diff: AppQaDiff?): AppQaExitCode {
        val scenarioPaths = options.scenarioPaths.map { Path.of(it).toAbsolutePath().normalize() }
        val firstPath = scenarioPaths.firstOrNull() ?: return refuse("--app-qa-run needs a scenario file or directory")
        scenarioPaths.firstOrNull { !Files.exists(it) }?.let { return refuse("$it does not exist; relative paths resolve against ${Path.of("").toAbsolutePath()}") }
        val project = AppQaProject.containing(firstPath) ?: return refuse("no .jetwhale/app-qa directory contains $firstPath")
        scenarioPaths.firstOrNull { AppQaProject.containing(it)?.projectDirectory != project.projectDirectory }?.let { return refuse("$it is not in the same project as $firstPath") }
        val config = project.readConfig().config ?: return refuse("the config has problems; run jetwhale.validateScenario for the list")
        val scenarioReadings = project.readScenarios(scenarioPaths, config, previousRunDirectory = null)
        if (scenarioReadings.problems.isNotEmpty()) {
            scenarioReadings.problems.forEach { log("${it.file}${it.problem.at}: ${it.problem.message}") }
            return AppQaExitCode.Refused
        }
        val commandsAllowed = permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.RUN_PROJECT_COMMANDS), pluginId = null)
        val environment = ProjectEnvironment(
            services = ExternalServices(project.projectDirectory.toFile()),
            resolver = TemplateResolver(environmentVariables = System.getenv(), accounts = config.accounts),
            maskingRules = config.masking,
            logDirectory = Files.createDirectories(project.runsDirectory.resolve("environment")),
        )
        try {
            if (commandsAllowed) environment.runCommands(config.setup) else log("project commands are not permitted; setup and the actors' launches are skipped")
            awaitActors(scenarioReadings.scenarios, config)
            return runScenarios(scenarioPaths, options, diff, commandsAllowed)
        } finally {
            if (commandsAllowed) {
                try {
                    environment.runCommandsInForeground(config.teardown)
                } finally {
                    environment.stopBackgroundProcesses()
                }
            }
        }
    }

    private suspend fun runScenarios(scenarioPaths: List<Path>, options: AppQaRunOptions, diff: AppQaDiff?, commandsAllowed: Boolean): AppQaExitCode {
        val request = RunRequest(scenarioPaths = scenarioPaths, itemIds = options.itemIds?.toSet(), previousRunDirectory = null, declaredCapabilities = options.capabilities.toSet(), commandsAllowed = commandsAllowed)
        val start = runService.startRun(request)
        if (start is RunStart.Refused) {
            start.problems.forEach { log("${it.file}${it.problem.at}: ${it.problem.message}") }
            return AppQaExitCode.Refused
        }
        start as RunStart.Started
        log("run ${start.runId} in ${start.runDirectory}")
        start.recordFlow.first { it.phase == RunPhase.Evaluating || it.phase == RunPhase.Done }
        val writtenReport = runService.renderReport(start.runDirectory, diff?.diffFile?.let(Path::of), diff?.diffBase)
        writtenReport.agentFileProblems.forEach { log("${it.file}${it.problem.at}: ${it.problem.message}") }
        val verdict = writtenReport.record.overallVerdict()
        log("verdict: ${verdict.label}; report: ${writtenReport.markdownFile}")
        return when (verdict) {
            OverallVerdict.Verified, OverallVerdict.VerifiedCoverageNotChecked -> AppQaExitCode.Verified
            OverallVerdict.Failed -> AppQaExitCode.Failed
            OverallVerdict.Incomplete, OverallVerdict.Running -> AppQaExitCode.Incomplete
        }
    }

    /**
     * Waits until every actor of every scenario has a session it could bind to, or the config's session
     * wait is up. An actor with a launch is left to the run's preflight, which starts its app. Actors
     * are told apart as `scenario/actor`, since actor names are each scenario's own.
     */
    private suspend fun awaitActors(scenarios: List<LoadedScenario>, config: AppQaConfig) {
        val actors = scenarios.flatMap { loaded ->
            loaded.scenario.actorBindingsOver(config.actors).filterKeys { it !in config.launchCommandsByActor }.map { (actor, binding) -> "${loaded.scenario.id}/$actor" to binding }
        }.toMap()
        if (actors.isEmpty()) return
        val waitMillis = config.sessionWaitMillis
        fun missingIn(sessions: List<DebugSession>): List<String> = actors.filter { (_, binding) -> sessions.filter(DebugSession::isActive).none(binding::matchesSession) }.keys.sorted()
        val connected = withTimeoutOrNull(waitMillis) { debugSessionRepository.debugSessionsFlow.first { missingIn(it).isEmpty() } }
        val missing = if (connected == null) missingIn(debugSessionRepository.debugSessionsFlow.first()) else emptyList()
        log(if (missing.isEmpty()) "every actor has a session: ${actors.keys.sorted().joinToString()}" else "no session within ${waitMillis / 1000} s for ${missing.joinToString()}; their items are skipped")
    }

    private fun refuse(reason: String): AppQaExitCode {
        log(reason)
        return AppQaExitCode.Refused
    }

    /**
     * The processes `setup` starts, kept until `teardown`. Their logs are masked by [maskingRules] and
     * by every secret [resolver] resolves.
     */
    private class ProjectEnvironment(private val services: ExternalServices, private val resolver: TemplateResolver, maskingRules: MaskingRules, private val logDirectory: Path) {
        private val masker = EvidenceMasker(maskingRules, resolver::resolvedSecrets)
        private val backgroundProcesses = mutableListOf<Process>()

        suspend fun runCommands(commands: List<ProcessCommand>) {
            commands.forEachIndexed { index, command ->
                val arguments = resolvedArgumentsOf(command) ?: return@forEachIndexed
                if (command.background) {
                    services.startBackground(command, arguments, logDirectory.resolve("process-$index.log").toFile(), masker)
                        .onSuccess { backgroundProcesses += it }
                        .onFailure { log("${command.arguments.first().template} did not start: ${it.message}") }
                } else {
                    val result = services.runCommand(arguments = arguments, displayArguments = command.arguments.map(TemplatedText::template), workingDirectory = command.workingDirectory, timeoutMillis = command.timeoutMillis)
                    log("${command.arguments.first().template} ${if (result.succeeded) "ran" else "failed"}")
                }
            }
        }

        suspend fun runCommandsInForeground(commands: List<ProcessCommand>) {
            commands.forEach { command ->
                val arguments = resolvedArgumentsOf(command) ?: return@forEach
                services.runCommand(arguments = arguments, displayArguments = command.arguments.map(TemplatedText::template), workingDirectory = command.workingDirectory, timeoutMillis = command.timeoutMillis)
            }
        }

        fun stopBackgroundProcesses() {
            backgroundProcesses.forEach(services::stopBackground)
        }

        private fun resolvedArgumentsOf(command: ProcessCommand): List<String>? = try {
            command.arguments.map { resolver.resolve(it, ResolutionScope.Scenario) }
        } catch (e: UnresolvedReferenceException) {
            log("${command.arguments.first().template} was not run: ${e.message}")
            null
        }
    }
}

/** Prefix of every line `--app-qa-run` prints, so a CI script can pick them out of the host's log. */
private const val APP_QA_PREFIX = "JetWhale app QA:"

private fun log(message: String) {
    println("$APP_QA_PREFIX $message")
}
