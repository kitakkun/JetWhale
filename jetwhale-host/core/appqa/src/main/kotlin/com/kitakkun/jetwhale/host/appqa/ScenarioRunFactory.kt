package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.run.ActorBinder
import com.kitakkun.jetwhale.host.appqa.run.ActorBindingResult
import com.kitakkun.jetwhale.host.appqa.run.ActorRebinder
import com.kitakkun.jetwhale.host.appqa.run.BoundActors
import com.kitakkun.jetwhale.host.appqa.run.CommandActorLauncher
import com.kitakkun.jetwhale.host.appqa.run.EnvironmentGuard
import com.kitakkun.jetwhale.host.appqa.run.EvidenceMasker
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.ItemRunner
import com.kitakkun.jetwhale.host.appqa.run.OperationRunner
import com.kitakkun.jetwhale.host.appqa.run.Preflight
import com.kitakkun.jetwhale.host.appqa.run.PreflightFixes
import com.kitakkun.jetwhale.host.appqa.run.ResolutionScope
import com.kitakkun.jetwhale.host.appqa.run.SEMANTICS
import com.kitakkun.jetwhale.host.appqa.run.ScenarioRunner
import com.kitakkun.jetwhale.host.appqa.run.StateOutcome
import com.kitakkun.jetwhale.host.appqa.run.StateReacher
import com.kitakkun.jetwhale.host.appqa.run.StepBinding
import com.kitakkun.jetwhale.host.appqa.run.StepExecutor
import com.kitakkun.jetwhale.host.appqa.run.StepResult
import com.kitakkun.jetwhale.host.appqa.run.TemplateResolver
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import com.kitakkun.jetwhale.host.appqa.scenario.PLATFORM_PREFIX
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.scenario.isDeviceInput
import com.kitakkun.jetwhale.host.appqa.target.AppScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.EvidenceCollector
import com.kitakkun.jetwhale.host.appqa.target.PluginToolCaller
import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import java.nio.file.Files
import java.nio.file.Path

/** Builds the parts of one run from the project's config and the host's sessions and plugins. */
@Inject
class ScenarioRunFactory(
    private val debugSessionRepository: DebugSessionRepository,
    private val toolCaller: PluginToolCaller,
    private val evidenceCollector: EvidenceCollector,
    private val preflightFixes: PreflightFixes,
    private val sessionLocks: RunSessionLocks,
) {
    fun create(config: AppQaConfig, project: AppQaProject, store: RunRecordStore, runDirectory: Path, request: RunRequest): ScenarioRunner {
        val parts = RunParts(config, project, request.commandsAllowed)
        val actorLauncher = CommandActorLauncher(
            launchCommandsByActor = config.launchCommandsByActor,
            commandsAllowed = request.commandsAllowed,
            services = parts.services,
            resolver = parts.resolver,
            masker = parts.masker,
            runDirectory = runDirectory,
        )
        return ScenarioRunner(
            config = config,
            store = store,
            preflight = Preflight(
                config = config,
                configText = project.configFile.takeIf(Files::isRegularFile)?.let(Files::readString).orEmpty(),
                binder = SessionActorBinder(runId = runDirectory.fileName.toString()),
                operationRunner = parts.operations,
                fixes = preflightFixes,
                actorLauncher = actorLauncher,
                services = parts.services,
                resolver = parts.resolver,
                masker = parts.masker,
                commandsAllowed = request.commandsAllowed,
                runDirectory = runDirectory,
                runId = runDirectory.fileName.toString(),
            ),
            itemRunner = itemRunnerFor(config, parts, runDirectory),
            actorRebinder = ActorRebinder(
                binder = SessionActorBinder(runId = runDirectory.fileName.toString()),
                actorLauncher = actorLauncher,
                preflightFixes = preflightFixes,
                states = config.states,
                rebindMillis = config.budgets.rebindMillis,
            ),
            runDirectory = runDirectory,
            itemIds = request.itemIds,
            declaredCapabilities = (config.capabilities + request.declaredCapabilities).toSet(),
        )
    }

    /**
     * Runs one step, or reaches one state, on the app in [sessionId], outside any run: for exploring,
     * navigating and setting an app up, and for calling a plugin's tool through the host when the
     * caller's own connection does not offer it. It turns on, as a run's preflight would, the Semantics
     * plugin and the plugin of a tool the step calls, and leaves them on: no run turns them off. The config's one actor that matches the session,
     * if there is one, gives the device and package that gestures and the built-in states need; a
     * step that acts on that device first has Mirror list its devices, as a run's preflight does, and
     * is refused when that device is not among them. Its evidence goes under the project's `runs/steps/`.
     */
    suspend fun runOutsideRunAction(project: AppQaProject, config: AppQaConfig, sessionId: String, commandsAllowed: Boolean, action: OutsideRunAction): OutsideRunResult {
        val session = debugSessionRepository.debugSessionsFlow.first().firstOrNull { it.id == sessionId && it.isActive }
            ?: return OutsideRunResult.Refused("no connected session '$sessionId'; jetwhale.listSessions lists them")
        if (sessionLocks.isHeldByAnotherRun(sessionId, runId = OUTSIDE_RUN_ID)) return OutsideRunResult.Refused("session '$sessionId' is in a run; wait for it to finish")
        val hostChanges = enablePluginsFor(action, sessionId)
        val outsideRunActionRunner = OutsideRunActionRunner(session, config, project, commandsAllowed)
        return when (action) {
            is OutsideRunAction.Step -> {
                if (action.step.action?.isDeviceInput == true && outsideRunActionRunner.isDeviceListed() == false) {
                    return OutsideRunResult.Refused("Mirror lists no device '${outsideRunActionRunner.deviceSerial}'; 'deviceSerial' of the config's actor that matches this session names the device for Mirror and adb, so attach that device or correct the serial")
                }
                OutsideRunResult.StepDone(hostChanges, outsideRunActionRunner.runStep(action.step))
            }

            is OutsideRunAction.State -> OutsideRunResult.StateDone(hostChanges, outsideRunActionRunner.reachState(action.ref))
        }
    }

    /** Turns on the Semantics plugin and the plugin a `tool` step names when they are off; returns what it turned on. */
    private suspend fun enablePluginsFor(action: OutsideRunAction, sessionId: String): List<String> {
        val calledTool = ((action as? OutsideRunAction.Step)?.step?.action as? StepAction.CallTool)?.tool
        val pluginIdsAndProbeTools = listOfNotNull(SEMANTICS.pluginId to SEMANTICS.probeTool, calledTool?.let { it.substringBeforeLast('.') to it })
        return pluginIdsAndProbeTools.filterNot { (_, probeTool) -> preflightFixes.isToolOffered(sessionId, probeTool) }
            .mapNotNull { (pluginId, probeTool) -> preflightFixes.enablePlugin(pluginId = pluginId, sessionId = sessionId, probeTool = probeTool) }
    }

    /** What a step or state outside any run works with: the app's session, the config's actor that matches it, and its evidence directory. */
    private inner class OutsideRunActionRunner(session: DebugSession, private val config: AppQaConfig, project: AppQaProject, commandsAllowed: Boolean) {
        private val parts = RunParts(config, project, commandsAllowed)
        private val evidenceDirectory: Path = Files.createDirectories(project.runsDirectory.resolve("steps").resolve(System.currentTimeMillis().toString()))
        private val actorBinding = config.actors.values.singleOrNull { it.matchesSession(session) }
        private val targets = mapOf(DEFAULT_ACTOR to AppScenarioTarget(session, actorBinding?.deviceSerial, toolCaller, evidenceCollector, debugSessionRepository))
        private val stepExecutor = stepExecutorFor(config, parts, evidenceDirectory)

        val deviceSerial: String? get() = actorBinding?.deviceSerial

        /** Asks Mirror for its devices, which a freshly enabled Mirror needs before a gesture can find the device. */
        suspend fun isDeviceListed(): Boolean? = targets.getValue(DEFAULT_ACTOR).isDeviceListed()

        suspend fun runStep(step: ScenarioStep): StepResult = stepExecutor.runStep(step, index = 0, binding = StepBinding(targets) { DEFAULT_ACTOR }, scope = ResolutionScope.Scenario, evidenceDirectory = evidenceDirectory)

        suspend fun reachState(ref: StateRef): StateOutcome = StateReacher(config.states, parts.operations, stepExecutor, parts.resolver, parts.masker, parts.services, parts.commandsAllowed)
            .reach(ref, targets, actorBinding?.let { mapOf(DEFAULT_ACTOR to it) }.orEmpty(), evidenceDirectory)
    }

    /** What one run's steps, states and preflight share: its secrets, its processes and its ops. */
    private class RunParts(config: AppQaConfig, project: AppQaProject, val commandsAllowed: Boolean) {
        val resolver = TemplateResolver(environmentVariables = System.getenv(), accounts = config.accounts)
        val masker = EvidenceMasker(config.masking, resolver::resolvedSecrets)
        val services = ExternalServices(project.projectDirectory.toFile())
        val operations = OperationRunner(
            ops = config.ops,
            services = services,
            resolver = resolver,
            masker = masker,
            guard = EnvironmentGuard(config.allowedHosts, config.features.environmentGuard),
            commandsAllowed = commandsAllowed,
            defaultTimeoutMillis = config.stepTimeoutMillis * OP_TIMEOUT_FACTOR,
        )
    }

    private fun stepExecutorFor(config: AppQaConfig, parts: RunParts, runDirectory: Path) = StepExecutor(
        operationRunner = parts.operations,
        resolver = parts.resolver,
        masker = parts.masker,
        plan = ScenarioPlanRenderer(includesActorNames = true),
        guard = EnvironmentGuard(config.allowedHosts, config.features.environmentGuard),
        evidenceSettings = config.evidence,
        defaultTimeoutMillis = config.stepTimeoutMillis,
        uiQuietMillis = config.uiQuietMillis,
        feedbackMillis = config.feedbackMillis,
        runDirectory = runDirectory,
    )

    private fun itemRunnerFor(config: AppQaConfig, parts: RunParts, runDirectory: Path): ItemRunner {
        val steps = stepExecutorFor(config, parts, runDirectory)
        return ItemRunner(
            stepExecutor = steps,
            stateReacher = StateReacher(config.states, parts.operations, steps, parts.resolver, parts.masker, parts.services, parts.commandsAllowed),
            operationRunner = parts.operations,
            flakyRetry = config.features.flakyRetry,
            supervisorEnabled = config.features.supervisor,
            itemWallMillis = config.budgets.itemWallMillis,
        )
    }

    /**
     * Binds each actor to the one connected session that matches it. An actor no session matches is
     * left unbound (its items are skipped); one that several match, or two actors that would share a
     * session, make the binding ambiguous.
     */
    private inner class SessionActorBinder(private val runId: String) : ActorBinder {
        override suspend fun bind(actors: Map<String, ActorBinding>): ActorBindingResult {
            val sessions = debugSessionRepository.debugSessionsFlow.first().filter { it.isActive && !sessionLocks.isHeldByAnotherRun(it.id, runId) }
            val matches = actors.mapValues { (_, binding) -> sessions.filter(binding::matchesSession) }
            matches.filterValues { it.size > 1 }.entries.firstOrNull()?.let { (actor, candidates) ->
                return ActorBindingResult.Ambiguous("${candidates.size} sessions match actor '$actor' (${candidates.joinToString(transform = DebugSession::deviceAndAppDisplayName)}); give it a sessionName, deviceId or appName that only one has")
            }
            val boundSessions = matches.filterValues { it.size == 1 }.mapValues { it.value.single() }
            boundSessions.entries.groupBy({ it.value.id }, { it.key }).filterValues { it.size > 1 }.entries.firstOrNull()?.let { (_, sharing) ->
                return ActorBindingResult.Ambiguous("actors ${sharing.joinToString()} match the same session; bind each to its own")
            }
            if (!sessionLocks.tryHold(boundSessions.values.map(DebugSession::id), runId)) return bind(actors)
            val targets = boundSessions.mapValues { (actor, session) -> AppScenarioTarget(session, actors.getValue(actor).deviceSerial, toolCaller, evidenceCollector, debugSessionRepository) }
            return ActorBindingResult.Bound(
                actors = BoundActors(
                    targets = targets,
                    sessionIds = boundSessions.mapValues { it.value.id },
                    bindings = actors,
                    unboundActors = actors.keys - boundSessions.keys,
                    capabilities = targets.mapValues { it.value.capabilities() },
                ),
            )
        }
    }
}

private const val OP_TIMEOUT_FACTOR = 6

/**
 * Whether [session] is one this actor could drive: every attribute the binding names matches, and a
 * `platform:` it requires is the one the session's app reports. A session whose app reports no
 * platform passes that check. `deviceSerial` is not matched: it names the device for Mirror and adb.
 */
fun ActorBinding.matchesSession(session: DebugSession): Boolean = (appName == null || session.appName == appName) &&
    (sessionName == null || session.name == sessionName) &&
    (deviceName == null || session.deviceName == deviceName) &&
    (deviceId == null || session.deviceId == deviceId) &&
    requires.filter { it.startsWith("plugin:") }.all { required -> session.installedPlugins.any { "plugin:${it.pluginId}" == required } } &&
    requires.filter { it.startsWith(PLATFORM_PREFIX) }.all { required -> session.appPlatform == null || required == "$PLATFORM_PREFIX${session.appPlatform}" }

/** What a caller outside a run asks for: one step, or one state. */
sealed interface OutsideRunAction {
    data class Step(val step: ScenarioStep) : OutsideRunAction

    data class State(val ref: StateRef) : OutsideRunAction
}

/** @property hostChanges What it changed on the host: the plugins it turned on, as `enabled <id>` lines. */
sealed interface OutsideRunResult {
    data class StepDone(val hostChanges: List<String>, val stepResult: StepResult) : OutsideRunResult

    data class StateDone(val hostChanges: List<String>, val outcome: StateOutcome) : OutsideRunResult

    data class Refused(val reason: String) : OutsideRunResult
}

/** The lock holder a step outside any run uses: it waits for a run, but no run waits for it. */
private const val OUTSIDE_RUN_ID = "outside-run"
