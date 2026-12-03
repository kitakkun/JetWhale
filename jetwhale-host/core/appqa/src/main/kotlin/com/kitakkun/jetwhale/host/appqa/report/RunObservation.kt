package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.RunRecord

/**
 * A step whose action on an actor's UI changed nothing in its UI tree within the config's
 * `steps.feedbackMillis`: one for each step as a scenario writes it, however many items and attempts
 * it occurred in.
 *
 * @property id `obs-1`, `obs-2`, … in the order the run first met each, so one record always gives the
 *   same ids.
 * @property stepSentence The step as the plan renders it.
 * @property occurrenceCount How many times it occurred, across items and their attempts.
 * @property qualifiedItemIds The `scenario/item` ids of the items it occurred in, in run order.
 */
data class RunObservation(
    val id: String,
    val scenarioId: String,
    val actor: String,
    val stepSentence: String,
    val noVisibleResponseWithinMillis: Long,
    val occurrenceCount: Int,
    val qualifiedItemIds: List<String>,
) {
    val observedText: String get() = "no visible response; $actor's UI tree did not change within $noVisibleResponseWithinMillis ms"
}

/** The run's observations, each step that drew one grouped into a [RunObservation]. */
fun RunRecord.observations(): List<RunObservation> {
    val qualifiedItemIdsByObservedStep = items.flatMap { item ->
        item.attempts.flatMap { attempt ->
            attempt.steps.mapNotNull { step ->
                step.noVisibleResponseWithinMillis?.let { ObservedStep(scenarioId = item.scenarioId, actor = step.on, sentence = step.sentence, noVisibleResponseWithinMillis = it) to item.qualifiedId }
            }
        }
    }.groupBy(keySelector = { it.first }, valueTransform = { it.second })
    return qualifiedItemIdsByObservedStep.entries.mapIndexed { index, (observedStep, qualifiedItemIds) ->
        RunObservation(
            id = "obs-${index + 1}",
            scenarioId = observedStep.scenarioId,
            actor = observedStep.actor,
            stepSentence = observedStep.sentence,
            noVisibleResponseWithinMillis = observedStep.noVisibleResponseWithinMillis,
            occurrenceCount = qualifiedItemIds.size,
            qualifiedItemIds = qualifiedItemIds.distinct(),
        )
    }
}

private data class ObservedStep(val scenarioId: String, val actor: String, val sentence: String, val noVisibleResponseWithinMillis: Long)
