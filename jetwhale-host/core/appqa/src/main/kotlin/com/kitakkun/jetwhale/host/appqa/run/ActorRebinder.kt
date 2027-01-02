package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.StateDefinition
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.model.HostSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** How binding an actor to a new session went. */
sealed interface ActorRebindingResult {
    /** @property launchSummary What the actor's launch did; null when none ran. */
    val launchSummary: String?

    /** @property actors The scenario's actors, with this one on its new session. */
    data class Rebound(val actors: BoundActors, val sessionId: String, override val launchSummary: String?) : ActorRebindingResult

    /** @property reason Why the actor has no session to go on with. */
    data class Failed(val reason: String, override val launchSummary: String?) : ActorRebindingResult
}

/**
 * Binds an actor to a new session during a run, after the session it drove ended. A session that
 * matches the actor already, such as its app started again by hand, is taken as it is; otherwise the
 * actor's launch starts its app again. Either way the actor has [rebindMillis] to get a session that
 * offers the plugins the scenario drives it through.
 */
class ActorRebinder(
    private val binder: ActorBinder,
    private val actorLauncher: ActorLauncher,
    private val preflightFixes: PreflightFixes,
    private val states: Map<String, StateDefinition>,
    private val rebindMillis: Long,
) {
    /** @param actors The scenario's actors as bound so far, [actor] on the session that ended. */
    suspend fun bindToNewSession(scenario: Scenario, actor: String, actors: BoundActors): ActorRebindingResult {
        val deadlineEpochMillis = System.currentTimeMillis() + rebindMillis
        val rebindingResult = bindAloneToNewSession(actor, actors)?.let { actorOnNewSession -> ActorRebindingResult.Rebound(actors.withActorTakenFrom(actor, actorOnNewSession), actorOnNewSession.sessionIds.getValue(actor), launchSummary = null) }
            ?: launchAndAwaitNewSession(actor, actors, deadlineEpochMillis)
        return if (rebindingResult is ActorRebindingResult.Rebound) awaitPluginsOffered(scenario, actor, rebindingResult, deadlineEpochMillis) else rebindingResult
    }

    private suspend fun launchAndAwaitNewSession(actor: String, actors: BoundActors, deadlineEpochMillis: Long): ActorRebindingResult {
        if (!actorLauncher.hasLaunch(actor)) return ActorRebindingResult.Failed("no other session matches $actor, and the config gives $actor no launch to start its app again", launchSummary = null)
        val launchOutcome = withTimeoutOrNull(millisUntil(deadlineEpochMillis)) { actorLauncher.launch(actor) }
            ?: return ActorRebindingResult.Failed("$actor's launch was not ready within ${rebindMillis / 1000} s", launchSummary = null)
        if (!launchOutcome.succeeded) return ActorRebindingResult.Failed("$actor's launch did not start its app: ${launchOutcome.summary}", launchOutcome.summary)
        val actorOnNewSession = withTimeoutOrNull(millisUntil(deadlineEpochMillis)) { bindAloneToNewSessionOnceOneMatches(actor, actors) }
            ?: return ActorRebindingResult.Failed("no session matched $actor within ${rebindMillis / 1000} s of its launch", launchOutcome.summary)
        return ActorRebindingResult.Rebound(actors.withActorTakenFrom(actor, actorOnNewSession), actorOnNewSession.sessionIds.getValue(actor), launchOutcome.summary)
    }

    private suspend fun bindAloneToNewSessionOnceOneMatches(actor: String, actors: BoundActors): BoundActors {
        while (true) {
            bindAloneToNewSession(actor, actors)?.let { return it }
            delay(SESSION_POLL_MILLIS)
        }
    }

    /**
     * Returns [rebound] once its new session offers every plugin the scenario drives [actor] through,
     * as a new session of an app turns its plugins on a moment after it connects; a failure when one
     * is still missing at [deadlineEpochMillis].
     */
    private suspend fun awaitPluginsOffered(scenario: Scenario, actor: String, rebound: ActorRebindingResult.Rebound, deadlineEpochMillis: Long): ActorRebindingResult {
        val pluginNeeds = PluginNeeds(scenario, states).byActor(rebound.actors)[actor].orEmpty()
        val pluginsOffered = pluginNeeds.all { isPluginOffered(it, rebound.sessionId) } || withTimeoutOrNull(millisUntil(deadlineEpochMillis)) {
            while (pluginNeeds.any { !isPluginOffered(it, rebound.sessionId) }) delay(PLUGIN_POLL_MILLIS)
        } != null
        if (pluginsOffered) return rebound
        val missingPluginIds = pluginNeeds.filterNot { isPluginOffered(it, rebound.sessionId) }.map(PluginNeed::pluginId)
        return ActorRebindingResult.Failed("$actor's new session ${rebound.sessionId} did not offer ${missingPluginIds.joinToString()} within ${rebindMillis / 1000} s", rebound.launchSummary)
    }

    /**
     * Binds [actor] alone; returns the binding when one session matches it and no other actor of
     * the scenario drives that session.
     */
    private suspend fun bindAloneToNewSession(actor: String, actors: BoundActors): BoundActors? {
        val bound = (binder.bind(mapOf(actor to actors.bindings.getValue(actor))) as? ActorBindingResult.Bound)?.actors ?: return null
        val sessionId = bound.sessionIds[actor] ?: return null
        return bound.takeIf { sessionId !in (actors.sessionIds - actor).values }
    }

    private fun isPluginOffered(pluginNeed: PluginNeed, sessionId: String): Boolean = preflightFixes.isToolOffered(if (pluginNeed.hostScoped) HostSession.ID else sessionId, pluginNeed.probeTool)

    private fun millisUntil(epochMillis: Long): Long = (epochMillis - System.currentTimeMillis()).coerceAtLeast(0)
}

private const val SESSION_POLL_MILLIS = 1_000L
private const val PLUGIN_POLL_MILLIS = 200L
