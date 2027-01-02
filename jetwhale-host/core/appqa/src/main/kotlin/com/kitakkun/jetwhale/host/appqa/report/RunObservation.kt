package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.RunRecord

/**
 * An action on an actor's UI that changed nothing in its UI tree within the config's
 * `steps.feedbackMillis`: one for each action as a scenario writes it, whatever its steps waited for
 * or checked after it, and however many items and attempts it occurred in.
 *
 * @property id `obs-1`, `obs-2`, … in the order the run first met each, so one record always gives the
 *   same ids.
 * @property actionSentence The action as the plan renders it.
 * @property occurrenceCount How many times it occurred, across items and their attempts.
 * @property qualifiedItemIds The `scenario/item` ids of the items it occurred in, in run order.
 */
data class RunObservation(
    val id: String,
    val scenarioId: String,
    val actor: String,
    val actionSentence: String,
    val noVisibleResponseWithinMillis: Long,
    val occurrenceCount: Int,
    val qualifiedItemIds: List<String>,
) {
    val observedText: String get() = "no visible response; $actor's UI tree did not change within $noVisibleResponseWithinMillis ms"
}

/** The run's observations, each action that drew one grouped into a [RunObservation]. */
fun RunRecord.observations(): List<RunObservation> {
    val qualifiedItemIdsByObservedAction = items.flatMap { item ->
        item.attempts.flatMap { attempt ->
            attempt.steps.mapNotNull { step ->
                val actionSentence = step.actionSentence ?: return@mapNotNull null
                step.noVisibleResponseWithinMillis?.let { ObservedAction(scenarioId = item.scenarioId, actor = step.on, actionSentence = actionSentence, noVisibleResponseWithinMillis = it) to item.qualifiedId }
            }
        }
    }.groupBy(keySelector = { it.first }, valueTransform = { it.second })
    return qualifiedItemIdsByObservedAction.entries.mapIndexed { index, (observedAction, qualifiedItemIds) ->
        RunObservation(
            id = "obs-${index + 1}",
            scenarioId = observedAction.scenarioId,
            actor = observedAction.actor,
            actionSentence = observedAction.actionSentence,
            noVisibleResponseWithinMillis = observedAction.noVisibleResponseWithinMillis,
            occurrenceCount = qualifiedItemIds.size,
            qualifiedItemIds = qualifiedItemIds.distinct(),
        )
    }
}

private data class ObservedAction(val scenarioId: String, val actor: String, val actionSentence: String, val noVisibleResponseWithinMillis: Long)
