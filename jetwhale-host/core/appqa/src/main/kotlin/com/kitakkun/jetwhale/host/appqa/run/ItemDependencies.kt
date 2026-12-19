package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.OpImplementation
import com.kitakkun.jetwhale.host.appqa.config.RecipeStep
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.OpCall
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction

/**
 * What an item relies on, so a failed preflight check blocks only the items that need it.
 *
 * @property needsCommands Some state or op the item uses runs a command.
 */
data class ItemDependencies(val ops: Set<String>, val needsCommands: Boolean)

/** Works out [ItemDependencies] from an item and the config's states and ops. */
class ItemDependencyResolver(private val config: AppQaConfig) {
    fun dependenciesOf(item: ScenarioItem): ItemDependencies {
        val states = item.given.map(StateRef::state).toSet()
        val recipeSteps = states.flatMap { config.states[it]?.recipe.orEmpty() }
        val ops = (item.steps.flatMap(::opsOf) + item.cleanup.map(OpCall::op) + recipeSteps.flatMap(::opsOf)).toSet()
        val needsCommands = recipeSteps.any { it is RecipeStep.Command } || ops.any { config.ops[it]?.implementation is OpImplementation.Command }
        return ItemDependencies(ops = ops, needsCommands = needsCommands)
    }

    private fun opsOf(step: RecipeStep): List<String> = when (step) {
        is RecipeStep.RunOp -> listOf(step.call.op)
        is RecipeStep.Steps -> step.steps.flatMap(::opsOf)
        is RecipeStep.Command, is RecipeStep.CallTool -> emptyList()
    }

    private fun opsOf(step: ScenarioStep): List<String> = listOfNotNull((step.action as? StepAction.RunOp)?.call?.op) + (listOfNotNull(step.until) + step.expectations.map(Expectation::condition)).mapNotNull { (it as? Condition.Op)?.call?.op }
}
