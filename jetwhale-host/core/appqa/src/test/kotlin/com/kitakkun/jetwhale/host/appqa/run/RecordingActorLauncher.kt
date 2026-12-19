package com.kitakkun.jetwhale.host.appqa.run

/**
 * Starts nothing, and records each actor it was asked to launch; only [actorsWithLaunch] have a
 * launch, and each launch reports [launchSucceeds].
 */
class RecordingActorLauncher(private val actorsWithLaunch: Set<String>, private val launchSucceeds: Boolean) : ActorLauncher {
    val launchedActors: List<String>
        field = mutableListOf()

    override fun hasLaunch(actor: String): Boolean = actor in actorsWithLaunch

    override suspend fun launch(actor: String): ActorLaunchOutcome {
        launchedActors += actor
        return ActorLaunchOutcome(if (launchSucceeds) "started $actor-app" else "$actor-app failed", succeeded = launchSucceeds)
    }

    override fun stopStartedProcesses(): List<String> = emptyList()
}
