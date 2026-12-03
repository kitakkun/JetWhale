package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.RECIPE_ACTOR
import com.kitakkun.jetwhale.host.appqa.config.RecipeStep
import com.kitakkun.jetwhale.host.appqa.config.StateDefinition
import com.kitakkun.jetwhale.host.appqa.scenario.Capture
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction

/**
 * A plugin the app target drives an actor through, and the tool whose presence shows it is on.
 *
 * @property hostScoped The plugin runs in the host session rather than the app's.
 */
data class PluginNeed(val pluginId: String, val probeTool: String, val hostScoped: Boolean)

/**
 * Works out which plugins each actor of a scenario needs, from the steps that run on it: the items'
 * own steps, and the recipe steps and check of each state an item reaches on it.
 */
class PluginNeeds(private val scenario: Scenario, private val states: Map<String, StateDefinition>) {
    fun byActor(actors: BoundActors): Map<String, List<PluginNeed>> {
        val itemSteps = scenario.items.flatMap { item ->
            item.steps.map { ItemStep(it, stateActor = null) } + item.given.flatMap { ref -> stepsOfState(ref.state).map { ItemStep(it, stateActor = ref.on) } }
        }
        return actors.targets.keys.associateWith { actor ->
            listOfNotNull(
                SEMANTICS.takeIf { itemSteps.any { it.usesNodesOn(actor) } },
                NETWORK.takeIf { itemSteps.any { it.checksRequestsOn(actor) } },
                MIRROR.takeIf { actors.bindings[actor]?.deviceSerial != null },
            )
        }
    }

    /** The steps a state's recipe runs, and its check as one more step. */
    private fun stepsOfState(stateName: String): List<ScenarioStep> {
        val definition = states[stateName] ?: return emptyList()
        val checkStep = definition.check?.let { check ->
            ScenarioStep(on = RECIPE_ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(check, holdMillis = null)), captures = emptyList(), timeoutMillis = null, note = null)
        }
        return definition.recipe.filterIsInstance<RecipeStep.Steps>().flatMap(RecipeStep.Steps::steps) + listOfNotNull(checkStep)
    }

    /**
     * A step an item runs: one of its own, or one of a state it reaches.
     *
     * @property stateActor The actor the state is reached on, which the state's steps name as
     *   [RECIPE_ACTOR]; null for the item's own steps.
     */
    private class ItemStep(private val step: ScenarioStep, private val stateActor: String?) {
        private val conditions: List<Condition> get() = listOfNotNull(step.until) + step.expectations.map(Expectation::condition)

        fun usesNodesOn(actor: String): Boolean {
            val acts = actorOf(step.on) == actor && (step.action is StepAction.NodeAction || step.action is StepAction.TapNode)
            val checks = conditions.any { it is Condition.Node && actorOf(it.on) == actor }
            val capturesNode = step.captures.any { it is Capture.FromNode && actorOf(it.on) == actor }
            return acts || checks || capturesNode
        }

        fun checksRequestsOn(actor: String): Boolean = conditions.any { it is Condition.Request && actorOf(it.on) == actor }

        private fun actorOf(name: String): String = if (name == RECIPE_ACTOR && stateActor != null) stateActor else name
    }
}

internal val SEMANTICS = PluginNeed("com.kitakkun.jetwhale.semantics", "com.kitakkun.jetwhale.semantics.getNodeTree", hostScoped = false)
private val NETWORK = PluginNeed("com.kitakkun.jetwhale.network", "com.kitakkun.jetwhale.network.listTransactions", hostScoped = false)
private val MIRROR = PluginNeed("com.kitakkun.jetwhale.mirror", "com.kitakkun.jetwhale.mirror.listDevices", hostScoped = true)
