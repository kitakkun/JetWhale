package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.ProcessCommand
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import java.nio.file.Path

/**
 * Starts an actor's app with the launch the config gives that actor, and stops what the launches
 * started when the run ends.
 */
interface ActorLauncher {
    fun hasLaunch(actor: String): Boolean

    /** Runs [actor]'s launch, waiting for each background process to get ready. */
    suspend fun launch(actor: String): ActorLaunchOutcome

    /** Stops every background process a launch started; says what it stopped. */
    fun stopStartedProcesses(): List<String>
}

/**
 * @property summary What the launch did, command by command.
 * @property succeeded Every command ran, or got ready in the background; only then can the app come.
 */
data class ActorLaunchOutcome(val summary: String, val succeeded: Boolean)

/**
 * Runs an actor's launch commands on the host: a background one is kept running until the run ends,
 * with its output masked into `launch-<actor>-<n>-<index>.log` in the run directory; any other runs
 * to its end.
 *
 * @param commandsAllowed Whether the "Run project commands" permission is granted; without it no
 *   launch runs.
 */
class CommandActorLauncher(
    private val launchCommandsByActor: Map<String, List<ProcessCommand>>,
    private val commandsAllowed: Boolean,
    private val services: ExternalServices,
    private val resolver: TemplateResolver,
    private val masker: EvidenceMasker,
    private val runDirectory: Path,
) : ActorLauncher {
    private val startedProcesses = mutableListOf<Pair<String, Process>>()
    private val launchCountByActor = mutableMapOf<String, Int>()

    override fun hasLaunch(actor: String): Boolean = !launchCommandsByActor[actor].isNullOrEmpty()

    override suspend fun launch(actor: String): ActorLaunchOutcome {
        if (!commandsAllowed) return ActorLaunchOutcome("not run, as it needs the \"Run project commands\" permission", succeeded = false)
        val launchNumber = (launchCountByActor[actor] ?: 0) + 1
        launchCountByActor[actor] = launchNumber
        val commandOutcomes = launchCommandsByActor[actor].orEmpty().mapIndexed { index, command ->
            val label = command.arguments.first().template
            val arguments = try {
                command.arguments.map { resolver.resolve(it, ResolutionScope.Scenario) }
            } catch (e: UnresolvedReferenceException) {
                return@mapIndexed "$label was not run: ${e.message}" to false
            }
            if (command.background) {
                services.startBackground(command, arguments, runDirectory.resolve("launch-$actor-$launchNumber-$index.log").toFile(), masker).fold(
                    onSuccess = { process ->
                        startedProcesses += actor to process
                        "started $label" to true
                    },
                    onFailure = { "$label failed: ${masker.maskText(it.message.orEmpty())}" to false },
                )
            } else {
                val result = services.runCommand(arguments = arguments, displayArguments = command.arguments.map(TemplatedText::template), workingDirectory = command.workingDirectory, timeoutMillis = command.timeoutMillis)
                (if (result.succeeded) "ran $label" else "$label failed") to result.succeeded
            }
        }
        return ActorLaunchOutcome(summary = commandOutcomes.joinToString("; ") { it.first }, succeeded = commandOutcomes.all { it.second })
    }

    override fun stopStartedProcesses(): List<String> = startedProcesses.map { (actor, process) ->
        services.stopBackground(process)
        "a process $actor's launch started (pid ${process.pid()}): stopped"
    }
}
