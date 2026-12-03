package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.record.StopRecord
import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.target.NodeActionRequest
import com.kitakkun.jetwhale.host.appqa.target.NodeSelection
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import com.kitakkun.jetwhale.host.appqa.target.selectNode
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/**
 * Performs a step's action on one target, [actionRunCount] times back to back; the first run that does not
 * succeed ends it. A node to act on is waited for until the deadline and found once for every run;
 * when it never appears the step stops as not found, and when several match it stops at once as
 * ambiguous. An action the target refuses, or an op or request that does not succeed, stops the
 * step. An op's or request's output is kept on the time window for captures, and so is the UI tree an
 * action on the UI found.
 */
class ActionPerformer(
    private val target: ScenarioTarget,
    private val operationRunner: OperationRunner,
    private val resolver: TemplateResolver,
    private val timeWindow: StepTimeWindow,
    private val actionRunCount: Int,
) {
    suspend fun runAction(action: StepAction, deadline: Long): PhaseProgress {
        if (action is StepAction.TapPoint || action is StepAction.Swipe || action is StepAction.TypeText || action is StepAction.PressButton) {
            timeWindow.nodeTreeRootsBeforeAction = (target.captureNodeTree() as? NodeTreeCapture.Captured)?.roots
        }
        return when (action) {
            is StepAction.NodeAction -> waitForNodeAndAct(action.selector, deadline) { node ->
                target.performNodeAction(
                    node,
                    NodeActionRequest(
                        actionName = action.actionName,
                        text = action.text?.let { resolver.resolve(it, timeWindow.scope) },
                        index = action.index,
                        scrollX = action.scrollX,
                        scrollY = action.scrollY,
                    ),
                ).toProgressKeepingOutput()
            }

            is StepAction.TapNode -> waitForNodeAndAct(action.selector, deadline) { node ->
                val bounds = node.bounds ?: return@waitForNodeAndAct refusedActionProgress("the node has no bounds to tap")
                target.tap(bounds.centerX, bounds.centerY).toProgressKeepingOutput()
            }

            is StepAction.TapPoint -> runUpToActionRunCount { target.tap(action.x, action.y).toProgressKeepingOutput() }

            is StepAction.Swipe -> runUpToActionRunCount { target.swipe(fromX = action.fromX, fromY = action.fromY, toX = action.toX, toY = action.toY, durationMillis = action.durationMillis).toProgressKeepingOutput() }

            is StepAction.TypeText -> runUpToActionRunCount { target.typeText(resolver.resolve(action.text, timeWindow.scope)).toProgressKeepingOutput() }

            is StepAction.PressButton -> runUpToActionRunCount { target.pressButton(action.button).toProgressKeepingOutput() }

            is StepAction.CallTool -> runUpToActionRunCount { target.callTool(action.tool, resolver.resolve(action.arguments, timeWindow.scope) as JsonObject).toProgressKeepingOutput() }

            is StepAction.RunOp -> runUpToActionRunCount { recordOperationOutcome(operationRunner.runOp(action.call, timeWindow.scope, target)) }

            is StepAction.Http -> runUpToActionRunCount {
                recordOperationOutcome(operationRunner.sendHttp(action.request, timeWindow.scope, label = "${action.request.method} ${action.request.url.template}", timeoutMillis = HTTP_TIMEOUT_MILLIS))
            }
        }
    }

    private suspend fun runUpToActionRunCount(runOnce: suspend () -> PhaseProgress): PhaseProgress {
        repeat(actionRunCount - 1) {
            val progress = runOnce()
            if (progress.outcome != StepOutcome.Passed) return progress
        }
        return runOnce()
    }

    private suspend fun waitForNodeAndAct(selector: NodeSelector, deadline: Long, act: suspend (TargetNode) -> PhaseProgress): PhaseProgress {
        while (true) {
            val roots = when (val capture = target.captureNodeTree()) {
                is NodeTreeCapture.Unavailable -> return PhaseProgress.blocked("the UI tree could not be read: ${capture.reason}")
                is NodeTreeCapture.Captured -> capture.roots
            }
            when (val selection = selectNode(roots, selector)) {
                is NodeSelection.Unique -> {
                    timeWindow.nodeTreeRootsBeforeAction = roots
                    return runUpToActionRunCount { act(selection.node) }
                }

                is NodeSelection.Ambiguous -> return PhaseProgress.stopped(
                    StopReason.Ambiguous,
                    message = "${selection.candidates.size} nodes match the node to act on",
                    candidates = selection.candidates.map { candidate -> (candidate.ancestors + candidate.node).joinToString(" › ", transform = TargetNode::label) },
                )

                is NodeSelection.NotFound -> if (System.currentTimeMillis() >= deadline) {
                    return PhaseProgress.stopped(StopReason.NotFound, message = "no node matched the node to act on before the step's timeout", candidates = emptyList())
                }
            }
            delay(NODE_POLL_INTERVAL_MILLIS)
        }
    }

    private fun recordOperationOutcome(outcome: OperationOutcome): PhaseProgress {
        timeWindow.recordOperation(outcome.record)
        timeWindow.actionOutput = outcome.output
        return when {
            outcome.blockedReason != null -> PhaseProgress.blocked(outcome.blockedReason)
            outcome.succeeded -> PhaseProgress.Passed
            else -> refusedActionProgress("${outcome.record.label} did not succeed; its request and output are in the step's operations")
        }
    }

    private fun TargetResult.toProgressKeepingOutput(): PhaseProgress = when (this) {
        is TargetResult.Done -> PhaseProgress.Passed.also { timeWindow.actionOutput = output }
        is TargetResult.Refused -> refusedActionProgress(message)
    }

    private fun refusedActionProgress(message: String) = PhaseProgress(
        outcome = StepOutcome.Stopped,
        failures = emptyList(),
        stop = StopRecord(reason = StopReason.ActionRefused, message = message, candidates = emptyList()),
        blockedReason = null,
    )
}

private const val NODE_POLL_INTERVAL_MILLIS = 250L
private const val HTTP_TIMEOUT_MILLIS = 30_000L
