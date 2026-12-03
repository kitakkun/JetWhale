package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.ProcessCommand
import com.kitakkun.jetwhale.host.appqa.record.PreflightCheckRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.BuiltIns
import com.kitakkun.jetwhale.host.appqa.scenario.PLATFORM_PREFIX
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.actorBindingsOver
import com.kitakkun.jetwhale.host.appqa.scenario.isDeviceInput
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.model.HostSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path

/** Binds a scenario's actors to sessions. */
fun interface ActorBinder {
    suspend fun bind(actors: Map<String, ActorBinding>): ActorBindingResult
}

sealed interface ActorBindingResult {
    data class Bound(val actors: BoundActors) : ActorBindingResult

    /** Several sessions match an actor, or two actors match the same one; the scenario cannot run. */
    data class Ambiguous(val message: String) : ActorBindingResult
}

/** A failed check, and which items it blocks. */
class PreflightBlocker(val checkName: String, val blocks: (scenarioId: String, item: ScenarioItem) -> Boolean)

/**
 * @property actorEnvironments What each bound actor's target reports about itself, asked once the
 *   plugin fixes are in: Mirror describes a device, and fills the list its gestures look devices up
 *   in, only once it is on.
 */
class PreflightResult(
    val records: List<PreflightCheckRecord>,
    val bindingResults: Map<String, ActorBindingResult>,
    val actorEnvironments: Map<String, JsonObject>,
    val blockers: List<PreflightBlocker>,
)

/**
 * Finds what would stop items before any runs, quickly: checks have short timeouts, and a failed
 * check gets one fix attempt, never a loop. The fixes for actors no session matches, and the waits
 * for their apps after them, share the config's preflight budget. A check that still fails blocks
 * only the items that depend on it; the rest run.
 *
 * @param configText The config as written, to find the environment variables it refers to.
 * @param actorLauncher Starts an actor's app, once per run, for an actor no session matches.
 * @param resolver Fills in the references in the setup commands preflight runs again.
 * @param masker Masks the logs of the setup processes preflight starts as they are written.
 * @param runId The run this preflight is for, which [PreflightFixes] counts among the active runs.
 */
class Preflight(
    private val config: AppQaConfig,
    private val configText: String,
    private val binder: ActorBinder,
    private val operationRunner: OperationRunner,
    private val fixes: PreflightFixes,
    private val actorLauncher: ActorLauncher,
    private val services: ExternalServices,
    private val resolver: TemplateResolver,
    private val masker: EvidenceMasker,
    private val commandsAllowed: Boolean,
    private val runDirectory: Path,
    private val runId: String,
) {
    private val records = mutableListOf<PreflightCheckRecord>()
    private val blockers = mutableListOf<PreflightBlocker>()
    private val startedProcesses = mutableListOf<Process>()
    private val addedAdbReverses = mutableListOf<AdbReverse>()
    private val launchedActors = mutableSetOf<String>()
    private val actorEnvironments = mutableMapOf<String, JsonObject>()

    /**
     * @param declaredCapabilities What the config and the caller declare the environment offers, which
     *   tells, before any app is up, which items will be skipped whatever binds.
     */
    suspend fun runChecks(scenarios: List<LoadedScenario>, declaredCapabilities: Set<String>): PreflightResult {
        fixes.addActiveRun(runId)
        val fixesDeadlineEpochMillis = System.currentTimeMillis() + config.preflight.timeoutMillis
        val bindingResults = scenarios.associate { it.scenario.id to checkScenarioActors(it, fixesDeadlineEpochMillis, declaredCapabilities) }
        checkProjectOps()
        checkEnvironmentVariables(scenarios)
        checkAllowedHosts()
        recordCheck(name = "runDirectory", problem = runDirectoryProblem(), fix = null)
        val enabledRecords = records.filter { it.name.substringBefore(':') !in config.preflight.disabledChecks && it.name !in config.preflight.disabledChecks }
        return PreflightResult(
            records = enabledRecords,
            bindingResults = bindingResults,
            actorEnvironments = actorEnvironments.toMap(),
            blockers = blockers.filter { blocker -> enabledRecords.any { it.name == blocker.checkName && !it.passed } },
        )
    }

    /**
     * Stops what the fixes and the actors' launches started, removes the `adb reverse` mappings the
     * fixes added and turns off the plugins they turned on, including those of checks a cancellation
     * cut short; says what it undid.
     */
    suspend fun undoFixes(): List<String> {
        startedProcesses.forEach(services::stopBackground)
        val launchStopSummaries = actorLauncher.stopStartedProcesses()
        val adbReverseRemovalSummaries = addedAdbReverses.map { reverse ->
            "adb reverse tcp:${reverse.port} on ${reverse.deviceSerial}, added by preflight: " + if (fixes.removeAdbReverse(reverse, services)) "removed" else "removing it failed"
        }
        return startedProcesses.map { "a process preflight started (pid ${it.pid()}): stopped" } + launchStopSummaries + adbReverseRemovalSummaries + fixes.restorePlugins(runId)
    }

    private suspend fun checkScenarioActors(loaded: LoadedScenario, fixesDeadlineEpochMillis: Long, declaredCapabilities: Set<String>): ActorBindingResult {
        val scenario = loaded.scenario
        val wanted = scenario.actorBindingsOver(config.actors)
        var bindingResult = withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { binder.bind(wanted) }
        val unbound = (bindingResult as? ActorBindingResult.Bound)?.actors?.unboundActors.orEmpty() intersect actorsOfItemsThatCanRun(scenario, wanted, declaredCapabilities)
        val fixesBudgetSpent = commandsAllowed && unbound.isNotEmpty() && millisUntil(fixesDeadlineEpochMillis) == 0L
        val actorFixes = if (commandsAllowed && !fixesBudgetSpent) unbound.sorted().mapNotNull { fixUnboundActor(it, wanted.getValue(it), fixesDeadlineEpochMillis) } else emptyList()
        val sessionWaitDeadlines = actorFixes.mapNotNull { fix -> fix.sessionWaitDeadlineEpochMillis?.let { fix.actor to it } }.toMap()
        if (sessionWaitDeadlines.isNotEmpty()) bindingResult = awaitActorSessions(wanted, sessionWaitDeadlines) ?: bindingResult
        val fixSummary = if (fixesBudgetSpent) "nothing, as preflight's ${config.preflight.timeoutMillis / 1000} s were spent before this scenario's turn" else actorFixes.takeIf { it.isNotEmpty() }?.joinToString("; ", transform = ActorFix::summary)
        val name = "actors:${scenario.id}"
        recordCheck(name = name, problem = bindingProblem(bindingResult), fix = fixSummary, passedDetail = bindingSummary(bindingResult))
        blockers += PreflightBlocker(name) { scenarioId, _ -> scenarioId == scenario.id }
        (bindingResult as? ActorBindingResult.Bound)?.let { bound ->
            checkPlugins(scenario.id, PluginNeeds(scenario, config.states).byActor(bound.actors), bound.actors, sessionWaitDeadlines)
            bound.actors.targets.forEach { (actor, target) ->
                actorEnvironments[actor] = target.describeEnvironment()
                bound.actors.bindings[actor]?.deviceSerial?.let { serial -> checkDevice(scenarioId = scenario.id, actor = actor, serial = serial, target = target) }
            }
        }
        return bindingResult ?: ActorBindingResult.Ambiguous("no answer while binding actors")
    }

    /**
     * The actors that an item which can run uses: one that declares no skip, and needs nothing that
     * only a declaration could offer while none does. A plugin, a platform or a device comes from the
     * session the actor binds to, so it cannot rule an item out before the actor's app is up.
     */
    private fun actorsOfItemsThatCanRun(scenario: Scenario, bindings: Map<String, ActorBinding>, declaredCapabilities: Set<String>): Set<String> = scenario.items.filter { item ->
        val required = item.requires + item.actorsUsed.flatMap { bindings[it]?.requires.orEmpty() }
        val offersDevice = item.actorsUsed.any { bindings[it]?.deviceSerial != null }
        item.skip == null && required.all { it in declaredCapabilities || it.startsWith("plugin:") || it.startsWith(PLATFORM_PREFIX) || (it == "device" && offersDevice) }
    }.flatMap(ScenarioItem::actorsUsed).toSet()

    /**
     * What preflight did for one actor no session matched.
     *
     * @property sessionWaitDeadlineEpochMillis Until when preflight waits for the actor's app to
     *   connect; null when nothing it did can bring the app.
     */
    private class ActorFix(val actor: String, val summary: String, val sessionWaitDeadlineEpochMillis: Long?)

    /**
     * Tries a fix for an actor no session matches: launches its app, once per run, when the config
     * gives it a launch, and maps the host's port with `adb reverse` on its Android device. An actor
     * with no launch whose device lacks its package gets neither, since its app cannot come. A launch
     * still getting ready at [fixesDeadlineEpochMillis] is stopped. Returns what it did, or null for
     * nothing.
     */
    private suspend fun fixUnboundActor(actor: String, binding: ActorBinding, fixesDeadlineEpochMillis: Long): ActorFix? {
        val launchesApp = actorLauncher.hasLaunch(actor) && actor !in launchedActors
        val deviceSerial = binding.deviceSerial
        val androidPackage = binding.androidPackage
        val appMissingFromDevice = !launchesApp && deviceSerial != null && androidPackage != null && fixes.isAndroidPackageInstalled(deviceSerial, androidPackage, services) == false
        if (appMissingFromDevice) {
            return ActorFix(actor, "$actor: nothing, as $deviceSerial does not have $androidPackage installed", sessionWaitDeadlineEpochMillis = null)
        }
        val reverse = deviceSerial?.let { fixes.addAdbReverse(it, services) }?.also { addedAdbReverses += it }
        val launchOutcome = if (launchesApp) {
            launchedActors += actor
            withTimeoutOrNull(millisUntil(fixesDeadlineEpochMillis)) { actorLauncher.launch(actor) }
                ?: ActorLaunchOutcome("its launch was not ready within preflight's ${config.preflight.timeoutMillis / 1000} s, so it was stopped", succeeded = false)
        } else {
            null
        }
        val fixesDone = listOfNotNull(reverse?.let { "adb reverse tcp:${it.port} on ${it.deviceSerial}" }, launchOutcome?.let { "launch: ${it.summary}" })
        if (fixesDone.isEmpty()) return null
        val sessionWaitDeadline = when {
            launchOutcome?.succeeded == true -> fixesDeadlineEpochMillis
            reverse != null -> minOf(System.currentTimeMillis() + RECONNECT_WAIT_MILLIS, fixesDeadlineEpochMillis)
            else -> null
        }
        val waitText = sessionWaitDeadline?.let { ", then waited up to ${millisUntil(it) / 1000} s for its session" }.orEmpty()
        return ActorFix(actor, "$actor: ${fixesDone.joinToString("; ")}$waitText", sessionWaitDeadline)
    }

    /**
     * Binds again until every actor in [sessionWaitDeadlines] is bound or its own deadline has passed;
     * returns the last binding, or null when none finished.
     */
    private suspend fun awaitActorSessions(bindings: Map<String, ActorBinding>, sessionWaitDeadlines: Map<String, Long>): ActorBindingResult? {
        var result: ActorBindingResult? = null
        withTimeoutOrNull(millisUntil(sessionWaitDeadlines.values.max())) {
            while (true) {
                result = binder.bind(bindings)
                val unbound = (result as? ActorBindingResult.Bound)?.actors?.unboundActors ?: break
                if (unbound.none { millisUntil(sessionWaitDeadlines[it] ?: 0) > 0 }) break
                delay(SESSION_POLL_MILLIS)
            }
        }
        return result
    }

    private fun millisUntil(epochMillis: Long): Long = (epochMillis - System.currentTimeMillis()).coerceAtLeast(0)

    /**
     * Checks that Mirror lists the device [serial] names, which gestures and the built-in states need.
     * When Mirror does not answer, its plugin check has already blocked the actor's items.
     */
    private suspend fun checkDevice(scenarioId: String, actor: String, serial: String, target: ScenarioTarget) {
        val listed = target.isDeviceListed() ?: return
        val name = "device:$serial@$actor"
        val problem = "Mirror lists no device '$serial'; 'deviceSerial' names $actor's device for Mirror and adb, not its session, so attach that device or correct the serial".takeUnless { listed }
        recordCheck(name = name, problem = problem, fix = null)
        blockers += PreflightBlocker(name) { blockedScenarioId, item -> blockedScenarioId == scenarioId && item.usesDeviceOf(actor) }
    }

    /**
     * Checks that every actor has the plugins the scenario drives it through, enabling one that is off.
     * The app of an actor in [sessionWaitDeadlines], which a fix brought, turns its plugins on a moment
     * after it connects, so its session's plugins are waited for until that actor's deadline, whether
     * or not they were on in the host already.
     */
    private suspend fun checkPlugins(scenarioId: String, needed: Map<String, List<PluginNeed>>, actors: BoundActors, sessionWaitDeadlines: Map<String, Long>) {
        needed.forEach { (actor, plugins) ->
            val sessionId = actors.sessionIds[actor] ?: return@forEach
            plugins.forEach { plugin ->
                val probeSessionId = if (plugin.hostScoped) HostSession.ID else sessionId
                val fix = if (fixes.isToolOffered(probeSessionId, plugin.probeTool)) null else fixes.enablePluginForRun(pluginId = plugin.pluginId, sessionId = probeSessionId, probeTool = plugin.probeTool, runId = runId)
                val sessionWaitDeadline = sessionWaitDeadlines[actor]
                if (sessionWaitDeadline != null && !plugin.hostScoped) {
                    withTimeoutOrNull(millisUntil(sessionWaitDeadline)) {
                        while (!fixes.isToolOffered(probeSessionId, plugin.probeTool)) delay(PLUGIN_POLL_MILLIS)
                    }
                }
                val name = "plugin:${plugin.pluginId}@$actor"
                val problem = if (fixes.isToolOffered(probeSessionId, plugin.probeTool)) null else "${plugin.pluginId} is not on in $actor's session; enable it in the host (a run turns a plugin on only with the \"Manage plugins\" permission)"
                recordCheck(name = name, problem = problem, fix = fix)
                blockers += PreflightBlocker(name) { blockedScenarioId, item -> blockedScenarioId == scenarioId && actor in item.actorsUsed }
            }
        }
    }

    private suspend fun checkProjectOps() {
        config.preflight.ops.forEach { call ->
            var outcome = withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { operationRunner.runOp(call, ResolutionScope.Scenario, target = null) }
            val fix = if (outcome?.succeeded != true && commandsAllowed && config.setup.isNotEmpty()) rerunSetup() else null
            if (fix != null) outcome = withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { operationRunner.runOp(call, ResolutionScope.Scenario, target = null) }
            val problem = when {
                outcome == null -> "no answer within ${CHECK_TIMEOUT_MILLIS / 1000} s"
                outcome.succeeded -> null
                else -> outcome.blockedReason ?: "failed: ${outcome.output}"
            }
            recordCheck("op:${call.op}", problem = problem, fix = fix)
            blockers += PreflightBlocker("op:${call.op}") { _, _ -> true }
        }
    }

    private suspend fun rerunSetup(): String {
        val foregroundSummaries = config.setup.filterNot(ProcessCommand::background).map { command ->
            val result = operationRunner.runCommand(command, ResolutionScope.Scenario, label = "setup ${command.arguments.first().template}")
            "${command.arguments.first().template} ${if (result.succeeded) "ran" else "failed"}"
        }
        val backgroundSummaries = config.setup.filter(ProcessCommand::background).mapIndexed { index, command ->
            val label = command.arguments.first().template
            val arguments = try {
                command.arguments.map { resolver.resolve(it, ResolutionScope.Scenario) }
            } catch (e: UnresolvedReferenceException) {
                return@mapIndexed "$label was not run: ${e.message}"
            }
            services.startBackground(command, arguments, runDirectory.resolve("setup-$index.log").toFile(), masker).fold(
                onSuccess = { process ->
                    startedProcesses += process
                    "started $label"
                },
                onFailure = { "$label failed: ${masker.maskText(it.message.orEmpty())}" },
            )
        }
        return (foregroundSummaries + backgroundSummaries).joinToString("; ", prefix = "reran setup: ")
    }

    private fun checkEnvironmentVariables(scenarios: List<LoadedScenario>) {
        val byItem = scenarios.flatMap { loaded -> loaded.itemJson.map { (id, json) -> "${loaded.scenario.id}/$id" to envReferencesIn(json.toString()) } }.toMap()
        val byConfig = envReferencesIn(configText)
        val referenced = byItem.values.flatten().toSet() + byConfig
        if (referenced.isEmpty()) return
        val missing = referenced.filter { System.getenv(it) == null }.toSet()
        recordCheck("env", problem = missing.takeIf { it.isNotEmpty() }?.let { "not set: ${it.sorted().joinToString()}" }, fix = null)
        val dependencyResolver = ItemDependencyResolver(config)
        blockers += PreflightBlocker("env") { scenarioId, item ->
            byItem["$scenarioId/${item.id}"].orEmpty().any(missing::contains) ||
                (byConfig.any(missing::contains) && (item.given.isNotEmpty() || dependencyResolver.dependenciesOf(item).ops.isNotEmpty()))
        }
    }

    private fun envReferencesIn(text: String): Set<String> = ENV_REFERENCE.findAll(text).map { it.groupValues[1] }.toSet()

    /** Resolves each allowed host name. One that does not resolve is reported but blocks nothing. */
    private suspend fun checkAllowedHosts() {
        val hosts = config.allowedHosts.orEmpty().filterNot { it.startsWith("*.") }
        val resolved = coroutineScope {
            hosts.map { host -> async { host to withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { runInterruptible(Dispatchers.IO) { runCatching { InetAddress.getByName(host) }.isSuccess } } } }.awaitAll()
        }
        resolved.forEach { (host, resolves) -> recordCheck("host:$host", problem = if (resolves == true) null else "$host does not resolve from this machine", fix = null) }
    }

    private fun runDirectoryProblem(): String? {
        val writable = runCatching { Files.isWritable(Files.createDirectories(runDirectory)) }.getOrDefault(false)
        val freeBytes = runCatching { Files.getFileStore(runDirectory).usableSpace }.getOrDefault(0L)
        return when {
            !writable -> "the run directory is not writable"
            freeBytes < MIN_FREE_BYTES -> "only ${freeBytes / (1024 * 1024)} MB free"
            else -> null
        }
    }

    /** Records a check; [problem] is why it failed, or null when it passed. */
    private fun recordCheck(name: String, problem: String?, fix: String?, passedDetail: String = "ok") {
        records += PreflightCheckRecord(name = name, passed = problem == null, detail = problem ?: passedDetail, fixAttempted = fix, durationMillis = 0)
    }

    private fun bindingProblem(bindingResult: ActorBindingResult?): String? = when (bindingResult) {
        null -> "no answer within ${CHECK_TIMEOUT_MILLIS / 1000} s"
        is ActorBindingResult.Ambiguous -> bindingResult.message
        is ActorBindingResult.Bound -> null
    }

    private fun bindingSummary(bindingResult: ActorBindingResult?): String {
        val actors = (bindingResult as? ActorBindingResult.Bound)?.actors ?: return "ok"
        val boundText = if (actors.targets.isEmpty()) "no actor bound" else actors.targets.keys.sorted().joinToString(prefix = "bound: ")
        val unboundText = if (actors.unboundActors.isEmpty()) "" else "; no session for ${actors.unboundActors.sorted().joinToString()} (their items are skipped)"
        return boundText + unboundText
    }
}

private val ENV_REFERENCE = Regex("\\$\\{env\\.([A-Za-z_][A-Za-z0-9_]*)}")
private const val CHECK_TIMEOUT_MILLIS = 5_000L
private const val SESSION_POLL_MILLIS = 1_000L
private const val PLUGIN_POLL_MILLIS = 200L

/** An app already running reconnects within its agent's longest backoff, 5 s, once its port is mapped. */
private const val RECONNECT_WAIT_MILLIS = 10_000L
private const val MIN_FREE_BYTES = 100L * 1024 * 1024

/** Whether the item acts on [actor]'s device: a gesture or typed text through Mirror, or a built-in state through adb. */
private fun ScenarioItem.usesDeviceOf(actor: String): Boolean = given.any { it.on == actor && it.state in BuiltIns.states } ||
    steps.any { step -> step.on == actor && step.action?.isDeviceInput == true }
