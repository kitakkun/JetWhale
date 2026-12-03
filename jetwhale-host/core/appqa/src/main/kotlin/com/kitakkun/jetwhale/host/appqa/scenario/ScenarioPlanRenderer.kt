package com.kitakkun.jetwhale.host.appqa.scenario

/**
 * Renders a scenario as plain sentences, one per step, derived from the steps themselves so the
 * plan cannot drift from what runs. The progress screen, the report, the PR comment and the plan
 * tool all show this rendering.
 */
class ScenarioPlanRenderer(private val includesActorNames: Boolean) {

    fun renderScenario(scenario: Scenario): String = buildString {
        appendLine("### ${scenario.title}")
        scenario.items.forEach { item ->
            appendLine()
            appendLine("**${item.id}** — ${item.title}")
            appendLine()
            appendLine("_${item.intent}_")
            appendLine()
            renderItem(item).forEach { appendLine("- $it") }
        }
    }

    fun renderItem(item: ScenarioItem): List<String> = buildList {
        item.skip?.let { add("skipped (${it.reason.wireName}): needs ${it.needs}") }
        if (item.requires.isNotEmpty()) add("requires ${item.requires.joinToString()}")
        item.given.forEach { add("given ${actorPrefix(it.on, possessive = false)}${it.state}${argumentsText(it.args)}") }
        item.steps.forEach { addAll(renderStep(it)) }
        item.cleanup.forEach { add("cleanup: op ${it.op}${argumentsText(it.args)}") }
    }

    fun renderStep(step: ScenarioStep): List<String> = buildList {
        val timeoutText = step.timeoutMillis?.let { " (up to ${formatDuration(it)})" }.orEmpty()
        actionSentence(step)?.let(::add)
        step.until?.let { add("wait$timeoutText until ${conditionText(it)}") }
        step.expectations.forEach { expectation -> add("expect ${conditionText(expectation.condition)}" + expectation.holdMillis?.let { ", held for ${formatDuration(it)}" }.orEmpty()) }
        step.captures.forEach { capture ->
            add(
                when (capture) {
                    is Capture.FromNode -> "capture ${capture.name} from ${actorPrefix(capture.on, possessive = false)}${selectorText(capture.selector)}" + (capture.regex?.let { " by /${it.pattern}/" }.orEmpty())
                    is Capture.FromOutput -> "capture ${capture.name} from the output at ${capture.path}"
                },
            )
        }
    }

    fun stepSentence(step: ScenarioStep): String = renderStep(step).joinToString("; ")

    /** The step's action, with its actor and how many times it runs; null for a step that takes none. */
    fun actionSentence(step: ScenarioStep): String? = step.action?.let { actorPrefix(step.on, possessive = false) + actionText(it) + (" ${step.actionRunCount} times".takeIf { step.actionRunCount > 1 }.orEmpty()) }

    private fun actionText(action: StepAction): String = when (action) {
        is StepAction.NodeAction -> when (action.actionName) {
            "Click" -> "clicks ${selectorText(action.selector)}"
            "SetText" -> "sets ${selectorText(action.selector)} to \"${action.text?.template}\""
            "InsertText" -> "types \"${action.text?.template}\" into ${selectorText(action.selector)}"
            "ScrollToIndex" -> "scrolls ${selectorText(action.selector)} to item ${action.index}"
            else -> "${action.actionName} on ${selectorText(action.selector)}"
        }

        is StepAction.TapNode -> "taps the device at ${selectorText(action.selector)}"

        is StepAction.TapPoint -> "taps the device at (${action.x}, ${action.y})"

        is StepAction.Swipe -> "swipes from (${action.fromX}, ${action.fromY}) to (${action.toX}, ${action.toY})"

        is StepAction.TypeText -> "types \"${action.text.template}\" on the device"

        is StepAction.PressButton -> "presses ${action.button}"

        is StepAction.CallTool -> "calls ${action.tool}${if (action.arguments.isEmpty()) "" else " ${action.arguments}"}"

        is StepAction.RunOp -> "op ${action.call.op}${argumentsText(action.call.args)}"

        is StepAction.Http -> "${action.request.method} ${action.request.url.template}"
    }

    fun conditionText(condition: Condition): String = when (condition) {
        is Condition.Node -> {
            val subject = actorPrefix(condition.on, possessive = true) + selectorText(condition.selector)
            when {
                condition.absent -> "$subject is gone"
                condition.has != null -> "$subject shows ${nodeStateText(condition.has)}"
                else -> "$subject is shown"
            }
        }

        is Condition.Request -> {
            val requestText = listOfNotNull(condition.method, condition.urlContains?.let { "…$it…" }).joinToString(" ")
            val prefix = actorPrefix(condition.on, possessive = true)
            when {
                condition.absent -> "${prefix}app sends no $requestText"
                else -> "${prefix}app sends $requestText" + (condition.status?.let { " answered $it" }.orEmpty()) + (condition.count?.let { " exactly $it time(s)" }.orEmpty())
            }
        }

        is Condition.Op -> "op ${condition.call.op}${argumentsText(condition.call.args)} has ${outputCheckText(condition.check)}"

        is Condition.Tool -> "${condition.tool} has ${outputCheckText(condition.check)}"

        is Condition.Evidence -> "evidence from ${condition.providerId}${condition.kind?.let { " ($it)" }.orEmpty()} has ${outputCheckText(condition.check)}"
    }

    private fun outputCheckText(check: OutputCheck): String {
        val at = check.path.ifEmpty { "/" }
        return when {
            check.equalTo != null -> "$at = ${check.equalTo}"
            check.contains != null -> "$at containing \"${check.contains.template}\""
            check.exists == false -> "nothing at $at"
            else -> "a value at $at"
        }
    }

    private fun nodeStateText(state: NodeState): String = listOfNotNull(
        state.text?.let { "\"$it\"" },
        state.textContains?.let { "text containing \"$it\"" },
        state.editableText?.let { "input \"$it\"" },
        state.contentDescription?.let { "description \"$it\"" },
        state.enabled?.let { if (it) "enabled" else "disabled" },
        state.selected?.let { if (it) "selected" else "not selected" },
        state.focused?.let { if (it) "focused" else "not focused" },
        state.toggleableState?.let { "toggle $it" },
    ).joinToString(", ")

    fun selectorText(selector: NodeSelector): String {
        val parts = listOfNotNull(
            selector.testTag?.let { "tag=$it" },
            selector.role,
            selector.text?.let { "\"$it\"" },
            selector.textContains?.let { "text~\"$it\"" },
            selector.contentDescription?.let { "description \"$it\"" },
            selector.resourceId?.let { "id=$it" },
            selector.nth?.let { "#$it" },
        )
        return "[${parts.joinToString(" ")}]" + (selector.within?.let { " in ${selectorText(it)}" }.orEmpty())
    }

    private fun argumentsText(args: Map<String, TemplatedText>): String = if (args.isEmpty()) "" else args.entries.joinToString(prefix = "(", postfix = ")") { (name, value) -> "$name = ${value.template}" }

    private fun actorPrefix(actor: String, possessive: Boolean): String = when {
        !includesActorNames -> ""
        possessive -> "$actor's "
        else -> "$actor "
    }

    private fun formatDuration(millis: Long): String = if (millis % 1000 == 0L) "${millis / 1000} s" else "$millis ms"
}
