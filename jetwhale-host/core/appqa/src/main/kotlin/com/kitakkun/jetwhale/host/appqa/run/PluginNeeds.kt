package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.scenario.Capture
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction

/**
 * A plugin the app target drives an actor through, and the tool whose presence shows it is on.
 *
 * @property hostScoped The plugin runs in the host session rather than the app's.
 */
data class PluginNeed(val pluginId: String, val probeTool: String, val hostScoped: Boolean)

/** Works out which plugins each actor of a scenario needs, from the steps that run on it. */
class PluginNeeds(private val scenario: Scenario) {
    fun byActor(actors: BoundActors): Map<String, List<PluginNeed>> = actors.targets.keys.associateWith { actor ->
        val steps = scenario.items.flatMap(ScenarioItem::steps)
        listOfNotNull(
            SEMANTICS.takeIf { steps.any { step -> step.usesNodesOn(actor) } },
            NETWORK.takeIf { steps.any { step -> step.conditions().any { it is Condition.Request && it.on == actor } } },
            MIRROR.takeIf { actors.bindings[actor]?.deviceSerial != null },
        )
    }

    private fun ScenarioStep.conditions(): List<Condition> = listOfNotNull(until) + expectations.map(Expectation::condition)

    private fun ScenarioStep.usesNodesOn(actor: String): Boolean {
        val acts = on == actor && (action is StepAction.NodeAction || action is StepAction.TapNode)
        val checks = conditions().any { it is Condition.Node && it.on == actor }
        val capturesNode = captures.any { it is Capture.FromNode && it.on == actor }
        return acts || checks || capturesNode
    }
}

internal val SEMANTICS = PluginNeed("com.kitakkun.jetwhale.semantics", "com.kitakkun.jetwhale.semantics.getNodeTree", hostScoped = false)
private val NETWORK = PluginNeed("com.kitakkun.jetwhale.network", "com.kitakkun.jetwhale.network.listTransactions", hostScoped = false)
private val MIRROR = PluginNeed("com.kitakkun.jetwhale.mirror", "com.kitakkun.jetwhale.mirror.listDevices", hostScoped = true)
