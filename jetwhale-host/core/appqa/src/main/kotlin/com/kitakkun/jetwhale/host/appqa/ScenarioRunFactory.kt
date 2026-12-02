package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.run.ActorBinder
import com.kitakkun.jetwhale.host.appqa.run.ActorBindingResult
import com.kitakkun.jetwhale.host.appqa.run.BoundActors
import com.kitakkun.jetwhale.host.appqa.run.EnvironmentGuard
import com.kitakkun.jetwhale.host.appqa.run.EvidenceMasker
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.ItemRunner
import com.kitakkun.jetwhale.host.appqa.run.OperationRunner
import com.kitakkun.jetwhale.host.appqa.run.Preflight
import com.kitakkun.jetwhale.host.appqa.run.PreflightFixes
import com.kitakkun.jetwhale.host.appqa.run.ScenarioRunner
import com.kitakkun.jetwhale.host.appqa.run.StateReacher
import com.kitakkun.jetwhale.host.appqa.run.StepExecutor
import com.kitakkun.jetwhale.host.appqa.run.TemplateResolver
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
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
        return ScenarioRunner(
            config = config,
            store = store,
            preflight = Preflight(
                config = config,
                configText = project.configFile.takeIf(Files::isRegularFile)?.let(Files::readString).orEmpty(),
                binder = SessionActorBinder(runId = runDirectory.fileName.toString()),
                operationRunner = parts.operations,
                fixes = preflightFixes,
                services = parts.services,
                commandsAllowed = request.commandsAllowed,
                runDirectory = runDirectory,
                runId = runDirectory.fileName.toString(),
            ),
            itemRunner = itemRunnerFor(config, parts, runDirectory),
            runDirectory = runDirectory,
            itemIds = request.itemIds,
            declaredCapabilities = (config.capabilities + request.declaredCapabilities).toSet(),
        )
    }

    /** What one run's steps, states and preflight share: its secrets, its processes and its ops. */
    private class RunParts(config: AppQaConfig, project: AppQaProject, val commandsAllowed: Boolean) {
        val resolver = TemplateResolver(environmentVariables = System.getenv(), accounts = config.accounts)
        val services = ExternalServices(project.projectDirectory.toFile())
        val operations = OperationRunner(
            ops = config.ops,
            services = services,
            resolver = resolver,
            masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
            guard = EnvironmentGuard(config.allowedHosts, config.features.environmentGuard),
            commandsAllowed = commandsAllowed,
            defaultTimeoutMillis = config.stepTimeoutMillis * OP_TIMEOUT_FACTOR,
        )
    }

    private fun itemRunnerFor(config: AppQaConfig, parts: RunParts, runDirectory: Path): ItemRunner {
        val steps = StepExecutor(
            operationRunner = parts.operations,
            resolver = parts.resolver,
            masker = EvidenceMasker(config.masking, parts.resolver::resolvedSecrets),
            plan = ScenarioPlanRenderer(includesActorNames = true),
            guard = EnvironmentGuard(config.allowedHosts, config.features.environmentGuard),
            evidenceSettings = config.evidence,
            defaultTimeoutMillis = config.stepTimeoutMillis,
            runDirectory = runDirectory,
        )
        return ItemRunner(
            stepExecutor = steps,
            stateReacher = StateReacher(config.states, parts.operations, steps, parts.resolver, parts.services, parts.commandsAllowed),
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
            val targets = boundSessions.mapValues { (actor, session) -> AppScenarioTarget(session, actors.getValue(actor).deviceSerial, toolCaller, evidenceCollector) }
            return ActorBindingResult.Bound(
                actors = BoundActors(
                    targets = targets,
                    sessionIds = boundSessions.mapValues { it.value.id },
                    bindings = actors,
                    unboundActors = actors.keys - boundSessions.keys,
                    capabilities = targets.mapValues { it.value.capabilities() },
                ),
                environment = targets.mapValues { it.value.describeEnvironment() },
            )
        }
    }
}

private const val OP_TIMEOUT_FACTOR = 6

/** Whether [session] is one this actor could drive: every attribute the binding names matches. */
fun ActorBinding.matchesSession(session: DebugSession): Boolean = (appName == null || session.appName == appName) &&
    (sessionName == null || session.name == sessionName) &&
    (deviceName == null || session.deviceName == deviceName) &&
    (deviceId == null || session.deviceId == deviceId) &&
    requires.filter { it.startsWith("plugin:") }.all { required -> session.installedPlugins.any { "plugin:${it.pluginId}" == required } }
